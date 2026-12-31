"""Одноразовый сборщик. Сохранённый комплект можно проверить без сети."""
import argparse
import time
from copy import copy
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import sys
from uuid import UUID
import psycopg
from .eis import service_issue, timeout_page, browser, checked, discover, page_html
from .repository import publish, record, signal, Pending
from .pacing import Blocked, WindowClosed, window


def arguments():
    parser = argparse.ArgumentParser(description="Загрузка планов ЕИС")
    modes = parser.add_subparsers(dest="mode", required=True)
    plan = modes.add_parser("plan")
    plan.add_argument("--number", required=True)
    search = modes.add_parser("discover")
    search.add_argument("--region", choices=["61"], default="61")
    search.add_argument("--years", type=int, nargs="+", default=[2027])
    search.add_argument("--max-pages", type=int, default=None)
    search.add_argument("--max-plans", type=int, default=None)
    search.add_argument("--max-new", type=int)
    search.add_argument("--resume-run", type=int, help="После проверки оператором продолжить один год по сохранённой описи")
    modes.add_parser("schedule")
    modes.add_parser("resume")
    modes.add_parser("retry").add_argument("--delivery-id", type=UUID, required=True)
    modes.add_parser("file").add_argument("--manifest", type=Path, required=True)
    args = parser.parse_args()
    if args.mode == "discover" and any(n is not None and n < 1 for n in (args.max_pages, args.max_plans, args.max_new)):
        parser.error("Ограничение должно быть положительным")
    if args.mode == "discover" and (len(set(args.years)) != len(args.years)
            or not all(1000 <= year <= 9999 for year in args.years)):
        parser.error("Нужны разные четырёхзначные годы")
    if args.mode == "plan" and not re.fullmatch(r"[0-9]{18}", args.number):
        parser.error("Номер плана должен содержать 18 цифр")
    return args


def snapshot(meta, html):
    data = html.encode("utf8")
    meta["sha256"] = hashlib.sha256(data).hexdigest()
    folder = Path(os.environ["SNAPSHOTS"]) / meta["number"] / str(meta["version"]) / meta["sha256"]
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "form.html").write_bytes(data)
    (folder / "manifest.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), "utf8")


def local(path):
    path = path.resolve()
    if not any(path.is_relative_to(Path(p)) for p in ("/imports", "/snapshots")):
        raise ValueError("Недопустимый каталог")
    m = json.loads(path.read_text("utf8"))
    data = (path.parent / "form.html").read_bytes()
    if hashlib.sha256(data).hexdigest() != m["sha256"]:
        raise ValueError("Контрольная сумма файла не совпадает")
    if (m["region"] != "61" or not re.fullmatch("[0-9]{18}", m["number"])
            or not re.fullmatch("[0-9]+", m["org"]) or m["version"] < 0
            or not checked(m["card"]).endswith(f"general-info.html?plan-number={m['number']}&version={m['version']}")
            or not re.search(r"/os/printForm/view\.html\?printFormId=[0-9]+$", checked(m["url"]))):
        raise ValueError("Проверьте реквизиты и ссылки на ЕИС")
    return m, data.decode("utf8")


def cached(meta):
    """Повтор после сбоя использует только проверенный комплект той же версии."""
    root = Path(os.environ["SNAPSHOTS"]) / meta["number"] / str(meta["version"])
    for path in sorted(root.glob("*/manifest.json")):
        try:
            old, html = local(path)
            if service_issue(html):
                continue
            if "превышен лимит времени ожидания" in html[:4096].casefold():
                from bs4 import BeautifulSoup
                title = BeautifulSoup(html, "lxml").title
                if title and timeout_page(title.get_text()):
                    continue
            if all(old[k] == meta[k] for k in ("year", "org", "version", "number", "url")):
                return old, html
        except (ValueError, KeyError, OSError):
            continue
    return None


def online(db, run, args):
    with browser() as page:
        # Полный проход по приоритетному году завершается до начала большого архива.
        full = args.mode == "discover" and hasattr(args, "years") and not any(
            getattr(args, key, None) for key in ("max_new", "max_pages", "max_plans"))
        if not full:
            cards = discover(page, db, run, args)
            process_cards(page, db, run, args, cards)
            for year, stats in getattr(args, "coverage", {}).items():
                finish(db, run, year, stats)
            return None if cards else "Планы не найдены"

        from .registry import scan, backlog, persist
        for year in args.years:
            single = copy(args)
            single.years = [year]
            saved = getattr(args, "checkpoint", None) or backlog(db, args, year)
            if saved:
                source, cards = saved
                stats = args.coverage[year] = dict(
                    pages=0, found=len(cards), expected=len(cards), exhausted=False,
                    limited=True, confirmedEmpty=False,
                    warning=f"Продолжение по описи запуска № {source}. Нужна свежая сверка")
                persist(db, run, year, 1, stats, cards, done=False)
            else:
                cards = discover(page, db, run, single)
                stats = args.coverage[year] = single.coverage[year]
            # Повторно обрабатываем сначала обновления известных планов.
            known = dict(db.execute("select number,current_version from known_plans").fetchall())
            cards.sort(key=lambda r: r["number"] not in known)
            complete = process_cards(page, db, run, args, cards)
            if not complete and not saved:
                stats["limited"] = True
                stats["warning"] = "Окно сбора завершено. Продолжение в следующем запуске"
            elif not saved and not stats.get("warning"):
                check = {}
                again = scan(page, db, run, single, year, check, 2)
                stats["pages"] += check["pages"]
                if check.get("warning") or {r["number"]:r["version"] for r in cards} != {
                        k:r["version"] for k,r in again.items()}:
                    stats["warning"] = check.get("warning") or "При сверке изменился состав или редакции"
                else:
                    stats["verified"] = True
            finish(db, run, year, stats)
            if not complete:
                break
        if len(args.coverage) == len(args.years) and all(
                s.get("expected") is not None for s in args.coverage.values()):
            db.execute("update import_run set expected=%s where id=%s",
                       (sum(s["expected"] for s in args.coverage.values()), run))


def finish(db, run, year, stats):
    """Частичный обход не повышает готовность и сохраняет причину."""
    if signal(db, run, year, "scopeClosed", **stats) != "closed":
        message = f"{year} · " + stats.get("warning", "Охват не подтверждён")
        # concat_ws принимает variadic "any". Для параметра psycopg тип нужен уже при разборе SQL.
        db.execute("update import_run set discovery_warning=concat_ws(' / ',discovery_warning,%s::text) where id=%s",
                   (message, run))


def process_cards(page, db, run, args, cards):
    downloaded = 0
    for m in cards:
        if time.time() >= getattr(args, "deadline", float("inf")):
            return False
        db.execute("update import_run set current_plan=%s where id=%s", (m["number"],run))
        print(m["number"], "версия", m["version"], flush=True)
        row = db.execute("""select current_version from known_plans where number=%s""",
                         (m["number"],)).fetchone()
        if row and row[0] is not None and row[0] >= m["version"]:
            record(db, run, m, "skipped", "Редакция уже загружена")
            continue
        reuse = cached(m)
        if not reuse and getattr(args, "max_new", None) and downloaded >= args.max_new:
            break
        if signal(db, run, m["year"], "revisionSeen", planNumber=m["number"], revision=m["version"]) != "observed":
            raise ValueError("Наблюдение не подтверждено")
        try:
            if reuse:
                m, html = reuse
            else:
                downloaded += 1
                try:
                    with window(getattr(args, "deadline", None)):
                        html = page_html(page, db, run, m["url"], "Печатная форма")
                except TimeoutError as error:
                    # Есть проверенная карточка, но печатную форму ещё нужно получить.
                    # Не смешиваем сетевой тайм-аут с ожиданием квитанции submit_intake.
                    record(db, run, m, "quarantine", str(error))
                    continue
                except WindowClosed:
                    return False
                m["fetched"] = datetime.now(timezone.utc).isoformat()
                snapshot(m, html)
            print(publish(db, run, m, html, args.mode), flush=True)
        except Pending:
            raise
        except (TimeoutError, ValueError) as err:
            record(db, run, m, "error", str(err))
    return True


def prepare_resume(db, args, now):
    """Ручное подтверждение конкретной остановки. Суточная запись и время слота сохраняются."""
    from datetime import timedelta
    from .registry import backlog
    from .schedule import config

    settings = config(os.environ)
    if (len(args.years) != 1 or args.years[0] not in settings.years
            or any((args.max_new, args.max_pages, args.max_plans))):
        raise ValueError("Укажите один год расписания без лимитов")
    local = now.astimezone(settings.zone)
    hour, minute = map(int, settings.at.split(":"))
    slot = local.replace(hour=hour, minute=minute, second=0, microsecond=0)
    if local >= slot:
        slot += timedelta(days=1)
    args.deadline = (slot - timedelta(minutes=5)).timestamp()
    if args.deadline <= now.timestamp():
        raise ValueError("Слишком близко следующее суточное окно")
    # Не снимаем паузу после CAPTCHA, HTTP 403/429, ошибки TLS или другого запуска.
    eligible, = db.execute("""
        select exists(select from import_run r join registry_progress s on s.run_id=r.id
          where r.id=%s and r.id=(select max(id) from import_run where mode not in ('file','quarantine')) and r.mode='discover'
            and r.status='error' and r.note='Штатная проверка не завершилась'
            and s.plan_year=%s and s.pass=1 and not s.finished)
          and not exists(select from intake_state where status in ('pending','retry'))
          and exists(select from source_state where name='eis' and blocked and next_allowed<=now())
        """, (args.resume_run, args.years[0])).fetchone()
    if not eligible:
        raise ValueError("Проверьте причину, очередь, номер запуска и паузу ЕИС")
    args.checkpoint = backlog(db, args, args.years[0])
    if not args.checkpoint:
        raise ValueError("Нет подходящей описи для продолжения")
    print("Проверена опись", args.checkpoint[0], "планов", len(args.checkpoint[1]), flush=True)


def execute(db, args):
    if db.execute("select version from intake_protocol").fetchone() != (1,):
        raise ValueError("Приём редакций недоступен")
    # Сессионная блокировка снимается при закрытии соединения, в том числе при аварии.
    if not db.execute("select pg_try_advisory_lock(610044)").fetchone()[0]:
        print("Другой импорт ещё выполняется")
        return 3 if hasattr(args, "day") else 2
    if args.mode == "retry":
        # Только локальное восстановление пакета. Сетевой лимит и пауза сохраняются.
        accepted, = db.execute("select retry_intake(%s)", (args.delivery_id,)).fetchone()
        print("Пакет возвращён в очередь" if accepted else "Нет такой доставки в состоянии failed")
        return 0 if accepted else 2
    if args.mode == "resume":
        db.execute("update source_state set blocked=false,blocked_at=null where name='eis'")
        print("Пауза снята. Интервал сохранён. Запустите discover для продолжения.")
        return 0
    if getattr(args, "resume_run", None) is not None:
        if os.getenv("PILOT_OFFLINE") == "1":
            return 2
        try:
            prepare_resume(db, args, datetime.now(timezone.utc))
        except ValueError as err:
            print(err)
            return 2
        db.execute("update source_state set blocked=false,blocked_at=null where name='eis'")
    recovering = getattr(args, "recovering", None)
    if args.mode != "file" and (os.getenv("PILOT_OFFLINE") == "1" or
            (not recovering and db.execute("select blocked from source_state where name='eis'").fetchone()[0])):
        print("Сетевой сбор приостановлен")
        return 3 if hasattr(args, "day") else 2
    if db.execute("select exists(select from intake_state where status in ('pending','retry'))").fetchone()[0]:
        print("Ожидается обработка документов предыдущего запуска")
        return 2
    db.execute("""update import_run set status='error', finished=now(), note='Прервано до завершения'
                  where status='running' and mode<>'probe'
                    and not (mode='file' and starts_with(coalesce(note,''),'Автоповтор карантина '))""")
    db.execute("""update schedule_run set status='error' where status='running'
                  and local_day is distinct from %s""", (getattr(args, "day", None),))
    limit = {"plan": 2, "file": 0}.get(args.mode)
    if args.mode == "discover" and args.max_pages and args.max_plans:
        limit = args.max_pages + args.max_plans
    years = ", ".join(map(str, getattr(args, "years", []))) or None
    # При восстановлении пауза снимается атомарно с регистрацией новой попытки.
    with db.transaction():
        if recovering and not db.execute("""
            update source_state set blocked=false,blocked_at=null
            where name='eis' and blocked and blocked_at=%s and next_allowed<=now()
              and (select max(id) from import_run where mode not in ('file','quarantine'))=%s
            """, (args.blocked_at, recovering)).rowcount:
            return 2
        run = db.execute("insert into import_run(mode,request_limit,years) values (%s,%s,%s) returning id",
                         (args.mode, limit, years)).fetchone()[0]
    if hasattr(args, "day"):
        db.execute("update schedule_run set run_id=%s where local_day=%s", (run,args.day))
    args.coverage = {}
    note, status = None, "ok"
    try:
        if args.mode == "file":
            meta, html = local(args.manifest)
            snapshot(meta, html)
            publish(db, run, meta, html, "file")
        else:
            note = online(db, run, args)
    except WindowClosed:
        note, status = "Завершено окно продолжения. Нужна повторная сверка", "partial"
    except Blocked as err:
        db.execute("update source_state set blocked=true,blocked_at=now() where name='eis'")
        note, status = str(err), "error"
    except (ValueError, TimeoutError) as err:
        note, status = str(err), "error"
    except Exception as err:
        note, status = "Сбой импорта: " + type(err).__name__, "error"
    if status == "error" and args.mode == "discover":
        for year in args.years:
            stats = args.coverage.get(year, {})
            db.execute("""insert into import_scope(run_id,plan_year,pages,found,expected,errors,finished,reason)
                          values (%s,%s,%s,%s,%s,1,now(),%s) on conflict do nothing""",
                       (run, year, stats.get("pages",0), stats.get("found",0), stats.get("expected"), note))
    rows = db.execute("""select outcome,count(*),sum(ordinary+special+unknown+cancelled)
                         from import_item where run_id=%s group by outcome""", (run,)).fetchall()
    warning, = db.execute("select discovery_warning from import_run where id=%s", (run,)).fetchone()
    if status == "ok" and (warning or any(k in ("quarantine", "error") for k, _, _ in rows)):
        status = "partial"
    seconds, = db.execute("""update import_run set status=%s,finished=now(),current_plan=null,note=%s where id=%s
                             returning extract(epoch from finished-started)""", (status, note, run)).fetchone()
    print(f"Запуск {run} · {status} · {seconds:.1f} с", note or "")
    for outcome, count, total in rows:
        print(f"{outcome}: документов {count}, строк {total}")
    return {"ok": 0, "partial": 1, "error": 2}[status]


if __name__ == "__main__":
    options = arguments()
    try:
        if options.mode == "schedule":
            from .schedule import loop
            loop(execute)
        with psycopg.connect(autocommit=True) as conn:
            sys.exit(execute(conn, options))
    except psycopg.Error as error:
        print("Проверьте подключение и схему PostgreSQL:", type(error).__name__, file=sys.stderr)
        sys.exit(2)
