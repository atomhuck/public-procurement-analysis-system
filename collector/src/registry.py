"""Обход реестра. Дата размещения и финансовый год — разные фильтры."""
from datetime import date, timedelta
import re
from bs4 import BeautifulSoup
from psycopg.types.json import Jsonb
from . import eis

SIZE = 50
DAY = timedelta(days=1)


def total(soup):
    """«Более 4 900» даёт нижнюю границу, но не точное число."""
    tag = soup.select_one(".search-results__total")
    text = "".join(tag.text.lower().split()) if tag else ""
    match = re.fullmatch(r"(более)?([0-9]+)(?:запис(?:ь|и|ей))?", text)
    if not match:
        return None, None
    n = int(match[2])
    return (None, n + 1) if match[1] else (n, n)


def split_at(lo, hi, year, rows):
    """Открытые края включают планы, размещённые до начала финансового года."""
    if lo and hi:
        return lo + (hi - lo) // 2 if lo < hi else None
    dates = sorted(date.fromisoformat(r["placed"]) for r in rows if r.get("placed"))
    pivot = dates[len(dates)//2] if dates else date(year-1, 12, 31)
    if hi:
        return min(pivot, hi - DAY)
    if lo:
        return max(pivot, lo)
    return pivot


def persist(db, run, year, phase, stats, rows, done=False):
    if db is None:
        return
    with db.transaction():
        if rows:
            with db.cursor() as cur:
                cur.executemany("""
                    insert into registry_card values (%s,%s,%s,%s,%s,%s)
                    on conflict(run_id,plan_year,pass,plan_number) do update
                    set version=excluded.version,metadata=excluded.metadata
                    where registry_card.version < excluded.version
                    """, [(run, year, phase, r["number"], r["version"], Jsonb(r)) for r in rows])
        db.execute("""
            insert into registry_progress values (%s,%s,%s,%s,%s,%s,%s,%s,%s)
            on conflict(run_id,plan_year,pass) do update set pages=excluded.pages,
            found=excluded.found,minimum=excluded.minimum,expected=excluded.expected,
            warning=excluded.warning,finished=excluded.finished
            """, (run, year, phase, stats["pages"], stats["found"], stats.get("minimum"),
                  stats.get("expected"), stats.get("warning"), done))
        db.execute("""
            update import_run set pages=p.pages,found=p.found from
            (select sum(pages) pages, sum(found) filter(where pass=1) found
             from registry_progress where run_id=%s) p where id=%s
            """, (run,run))


def scan(page, db, run, args, year, stats, phase=1):
    """Разбиваем переполненные интервалы. Полная страница без ссылки не означает конец."""
    found, sampled = {}, {}
    pending = [(None, None)]
    expected = 0
    exact = True
    stats.update(pages=0, found=0, exhausted=False, confirmedEmpty=False)
    limited = any(getattr(args, k, None) for k in ("max_pages", "max_plans", "max_new"))
    stats["limited"] = limited

    def warn(reason):
        stats.setdefault("warning", reason)

    while pending:
        lo, hi = pending.pop()
        index, seen, local = 1, set(), set()
        target = minimum = None
        while True:
            if args.max_pages and args.used_pages >= args.max_pages:
                warn("Ограничение числа страниц")
                pending.clear()
                break
            url = eis.search_url(year, index)
            for key, bound in (("From",lo),("To",hi)):
                if bound:
                    url += "&publishDate" + key + "=" + bound.strftime("%d.%m.%Y")
            html = eis.page_html(page, db, run, url, f"Реестр {year} · {phase} · {index}")
            soup = BeautifulSoup(html, "lxml")
            rows = eis.extract_cards(html)
            stats["pages"] += 1
            args.used_pages += 1
            count, lower = total(soup)
            if not rows and eis.empty_result(soup):
                count = lower = 0
            if soup.select_one(".search-results__total") and count is None and lower is None:
                warn("Неизвестный формат счётчика")
            if index == 1:
                target, minimum = count, lower
                if lo is None and hi is None:
                    stats.update(minimum=lower, expected=count)
            elif rows and (count,lower) != (target,minimum):
                warn("Счётчик изменился во время обхода")
            if len(rows) < len(soup.select(".search-registry-entry-block")):
                warn("Не все карточки распознаны")
            if any(r["year"] != year for r in rows):
                raise ValueError("Год карточки не совпадает с фильтром")
            if lo or hi:
                for r in rows:
                    d = date.fromisoformat(r["placed"]) if r.get("placed") else None
                    if not d or (lo and d < lo) or (hi and d > hi):
                        raise ValueError("ЕИС не подтвердила диапазон размещения")
            signature = tuple(sorted(r["number"] for r in rows))
            if signature in seen:
                warn("Повтор страницы")
                break
            seen.add(signature)
            if rows and lo != hi and not all(r.get("placed") for r in rows):
                raise ValueError("Нет даты размещения")
            if index == 1 and not limited and (target is not None and target >= 1000 or
                                                target is None and minimum is not None):
                pivot = split_at(lo,hi,year,rows)
                if pivot is not None:
                    # Родительская страница нужна для сверки, не прибавляем её к дочерним.
                    sampled.update({r["number"]:r["version"] for r in rows})
                    pending.extend([(lo,pivot),(pivot+DAY,hi)])
                    persist(db,run,year,phase,stats,[])
                    break
            for r in rows:
                key = r["number"]
                if key in found:
                    warn("Повтор плана в выдаче")
                if key not in found or found[key]["version"] < r["version"]:
                    found[key] = r
                local.add(key)
            stats["found"] = len(found)
            persist(db,run,year,phase,stats,rows)
            print(f"Год {year}, проход {phase}, страниц {stats['pages']}, планов {len(found)}", flush=True)
            more = soup.select_one(f'a[data-pagenumber="{index+1}"]')
            if rows and (more or (target is not None and len(local) < target and len(rows)==SIZE)
                         or (target is None and len(rows)>=SIZE)):
                index += 1
                continue
            if target is None:
                if minimum is None:
                    warn("Нет независимого счётчика ЕИС")
                exact = False
                if not rows and index == 1:
                    warn("Пустая выдача не подтверждена")
            else:
                expected += target
            if (target is not None and target != len(local)) or len(local) < (minimum or 0):
                warn("Не сходится количество планов в интервале")
            break
    if exact and not stats.get("warning"):
        if stats["expected"] is not None and expected != stats["expected"]:
            warn("Сумма интервалов не совпала со счётчиком")
        stats["expected"] = expected
    if len(found) < (stats.get("minimum") or 0) or any(
            k not in found or found[k]["version"] != v for k,v in sampled.items()):
        warn("Не все планы корневой выдачи подтверждены")
    if stats.get("expected") is not None and len(found) != stats["expected"]:
        warn("Не сходится число уникальных планов")
    stats["exhausted"] = not stats.get("warning")
    stats["confirmedEmpty"] = stats["exhausted"] and not found and stats["expected"] == 0
    persist(db,run,year,phase,stats,[],True)
    return found

def backlog(db, args, year):
    """Только для длительного наполнения. Старая опись никогда не подтверждает охват."""
    continuation = getattr(args, "resume_run", None) or getattr(args, "recovering", None)
    if not hasattr(args, "deadline") or (not hasattr(args, "day") and not continuation):
        return None
    import time
    from .pacing import MIN_SECONDS

    # Источником остаётся последний реальный обход, копии с нулём страниц не продлевают TTL.
    row = db.execute("""
        select g.run_id,g.expected,g.found,g.finished,g.warning,g.minimum
        from registry_progress g join import_run r on r.id=g.run_id
        join schedule_run s on s.run_id=r.id and s.job='eis'
        where g.plan_year=%s and g.pass=1 and g.pages>0 and r.mode='discover'
          and r.started>now()-interval '54 hours' and r.status<>'running'
        order by g.run_id desc limit 1
        """, (year,)).fetchone()
    if not row:
        return None
    source, expected, found, finished, warning, minimum = row
    if not finished or warning or not found or found != expected or (minimum or 0) > found:
        return None
    cards = db.execute("""
        select c.plan_number,c.version,c.metadata,k.current_version
        from registry_card c left join known_plans k on k.number=c.plan_number
        where c.run_id=%s and c.plan_year=%s and c.pass=1 order by c.plan_number
        """, (source, year)).fetchall()
    if len(cards) != found or any(not valid_card(m, key, version, year)
                                  for key, version, m, _ in cards):
        return None
    remaining = sum(current is None or current < version for _, version, _, current in cards)
    if remaining * MIN_SECONDS <= max(0, args.deadline - time.time()):
        return None
    return source, [m for _, _, m, _ in cards]


def valid_card(meta, number, version, year):
    """Сверяем ключи и адрес из сохранённой описи перед повторным использованием."""
    if not isinstance(meta, dict) or any(not isinstance(meta.get(k), str)
                                         for k in ("customer","org","url","card")):
        return False
    return (meta.get("region") == "61" and meta.get("year") == year
            and meta.get("number") == number and meta.get("version") == version
            and meta["url"].startswith(eis.BASE + "os/printForm/view.html?printFormId=")
            and meta["card"].startswith(eis.BASE))
