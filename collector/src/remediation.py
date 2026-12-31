"""Повторная загрузка только повреждённых форм в свободное сетевое окно."""
from datetime import datetime, timezone
import os
import re
import time
from zoneinfo import ZoneInfo
from bs4 import BeautifulSoup
from .cli import snapshot
from .eis import browser, page_html, timeout_page, service_issue, SERVICE_ERRORS
from .pacing import Blocked, ServicePage, WindowClosed, window

DELAYS = (900, 3600, 21600, 86400)


def damaged(html):
    issue = service_issue(html)
    if issue:
        return issue
    if "превышен лимит времени ожидания" in html[:4096].casefold():
        title = BeautifulSoup(html, "lxml").title
        if title and timeout_page(title.get_text()):
            return "Тайм-аут ЕИС"
    if re.search(r"<html\b", html, re.I) and not re.search(r"</html\s*>", html, re.I):
        return "Обрыв HTML"
    if ("Идентификационный код закупки" in html and
            "Всего для осуществления закупок" not in html and "<table" in html.lower()):
        text = " ".join(BeautifulSoup(html, "lxml").stripped_strings)
        if "Всего для осуществления закупок" not in text:
            return "Обрыв HTML"
    return None


def classify(reason):
    if reason in (*SERVICE_ERRORS, "Тайм-аут ЕИС", "Обрыв HTML", "Нет файла формы"):
        return "Загрузка"
    if any(s in reason for s in ("заказчик", "ИНН", "реквизит", "Хеш", "каталог", "архив", "сумма файла")):
        return "Реквизиты"
    if any(s in reason for s in ("сумм", "итог", "платеж")):
        return "Финансы"
    if "ИКЗ" in reason:
        return "ИКЗ"
    return "Структура"


def save_case(db, key, run, strategy, reason):
    category = classify(reason) if reason else "Разбор"
    db.execute("""
        insert into quarantine_case(plan_number,version,last_run,category,strategy,detail,next_at)
        values (%s,%s,%s,%s,%s,%s,case when %s then now()+%s*interval '1 second' end)
        on conflict(plan_number,version) do update set
            category=excluded.category,strategy=excluded.strategy,detail=excluded.detail,
            last_run=excluded.last_run,next_at=case when excluded.next_at is not null
              and quarantine_case.attempts<4 then coalesce(quarantine_case.next_at,excluded.next_at) end
    """, (*key[:2], run, category, strategy, reason or "", category=="Загрузка", DELAYS[0]))


def near_schedule(now, at):
    """Резервируем последние десять минут до суточного слота и первые пять после."""
    hour, minute = map(int, at.split(":"))
    remaining = (hour*60 + minute - now.hour*60 - now.minute) % 1440
    return remaining <= 10 or remaining >= 1435


def refetch(db, candidates):
    """Сетевой слот общий с discover. Не ждём блокировку и не снимаем паузы."""
    if os.getenv("QUARANTINE_FETCH") != "1" or os.getenv("PILOT_OFFLINE") == "1":
        return 900
    rows = db.execute("""
        select q.plan_number,q.version,q.attempts,extract(epoch from q.next_at-now())
        from quarantine_case q join known_plans p on p.number=q.plan_number
        where q.next_at is not null and attempts<4 and q.version=p.highest_seen
          and (p.current_version is null or p.current_version<q.version)
        order by next_at
    """).fetchall()
    if not rows:
        return 900
    number, version, attempts, remaining = rows[0]
    if remaining > 0:
        return min(900, max(1, int(remaining)+1))
    now = datetime.now(ZoneInfo(os.getenv("MONITOR_ZONE","Europe/Moscow")))
    if near_schedule(now, os.getenv("MONITOR_TIME","02:00")):
        return 300
    if not db.execute("select pg_try_advisory_lock(610044)").fetchone()[0]:
        return 300
    if not db.execute("""select exists(select from source_state where name='eis'
        and not blocked and coalesce(next_allowed,now())<=now())
        and not exists(select from import_run where status='running' and mode<>'quarantine')
        and not exists(select from intake_state where status in ('pending','retry'))""").fetchone()[0]:
        return 300
    key = next((k for k in db.execute(candidates) if k[:2]==(number,version)), None)
    if not key:
        return 900
    _, _, year, url = key
    card = db.execute("""select metadata from registry_card where plan_number=%s and version=%s
        and plan_year=%s and metadata->>'url'=%s order by run_id desc,pass desc limit 1""", key).fetchone()
    if not card or not re.fullmatch(r"https://zakupki[.]gov[.]ru/epz/orderplan/os/printForm/view[.]html[?]printFormId=[0-9]+",url):
        db.execute("""update quarantine_case set next_at=null,detail='Нет подтверждённой карточки'
                      where plan_number=%s and version=%s""",key[:2])
        return 2
    meta = card[0]
    if (tuple(meta.get(x) for x in ("number","version","year","url")) != key
            or not re.fullmatch(r"[0-9]{18}", number) or version < 0 or meta.get("region") != "61"
            or not re.fullmatch(r"[0-9]+", str(meta.get("org", ""))) or not meta.get("customer")):
        db.execute("""update quarantine_case set next_at=null,detail='Реквизиты карточки изменились'
                      where plan_number=%s and version=%s""",key[:2])
        return 2
    # Резервируем попытку до обращения к источнику, включая случай падения процесса.
    delay = DELAYS[attempts+1] if attempts+1 < len(DELAYS) else None
    with db.transaction():
        run, = db.execute("""insert into import_run(mode,years,found,current_plan,note)
            values ('quarantine',%s,1,%s,'Повторная загрузка формы') returning id""",
            (str(year),number)).fetchone()
        db.execute("""update quarantine_case set attempts=attempts+1,last_run=%s,
            next_at=now()+%s*interval '1 second' where plan_number=%s and version=%s""",
            (run,delay,number,version))
    status, note = "error", "Не удалось получить форму"
    try:
        with window(time.time()+180), browser() as page:
            html = page_html(page,db,run,url,"Повтор формы из карантина")
        note = damaged(html)
        if not note and "Идентификационный код закупки" not in html:
            note = "Не подтверждена структура страницы ЕИС"
        if not note:
            meta["fetched"] = datetime.now(timezone.utc).isoformat()
            snapshot(meta, html)
            status, note = "ok", "Форма получена для повторной сверки"
    except ServicePage as error:
        note = str(error)
    except Blocked as error:
        db.execute("update source_state set blocked=true,blocked_at=now() where name='eis'")
        note = str(error)
    except (TimeoutError, ValueError, WindowClosed, OSError) as error:
        note = f"Повтор не завершён ({type(error).__name__})"
    finally:
        with db.transaction():
            db.execute("update import_run set status=%s,finished=now(),note=%s where id=%s",(status,note,run))
            db.execute("update quarantine_case set detail=%s where plan_number=%s and version=%s",
                       (note,number,version))
    return 2
