"""Одноразовый сборщик. Сохранённый комплект можно проверить без сети."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import psycopg
from .eis import browser, checked, discover, page_html
from .repository import publish, record, signal, Pending
from .pacing import Blocked


def arguments():
    parser = argparse.ArgumentParser(description="Загрузка планов ЕИС")
    modes = parser.add_subparsers(dest="mode", required=True)
    plan = modes.add_parser("plan")
    plan.add_argument("--number", required=True)
    search = modes.add_parser("discover")
    search.add_argument("--region", choices=["61"], default="61")
    search.add_argument("--years", type=int, nargs="+", default=[2027, 2026])
    search.add_argument("--max-pages", type=int, default=None)
    search.add_argument("--max-plans", type=int, default=None)
    modes.add_parser("file").add_argument("--manifest", type=Path, required=True)
    args = parser.parse_args()
    if args.mode == "discover" and any(n is not None and n < 1 for n in (args.max_pages, args.max_plans)):
        parser.error("Ограничение должно быть положительным")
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


def online(db, run, args):
    with browser() as page:
        cards = discover(page, db, run, args)
        if not cards:
            return "Планы не найдены"
        for m in cards:
            db.execute("update import_run set current_plan=%s where id=%s", (m["number"],run))
            print(m["number"], "версия", m["version"], flush=True)
            row = db.execute("""select current_version from known_plans where number=%s""",
                             (m["number"],)).fetchone()
            if row and row[0] is not None and row[0] >= m["version"]:
                record(db, run, m, "skipped", "Редакция уже загружена")
                continue
            if signal(db, run, m["year"], "revisionSeen", planNumber=m["number"], revision=m["version"]) != "observed":
                raise ValueError("Наблюдение не подтверждено")
            try:
                html = page_html(page, db, run, m["url"], "Печатная форма")
                m["fetched"] = datetime.now(timezone.utc).isoformat()
                snapshot(m, html)
                print(publish(db, run, m, html, args.mode), flush=True)
            except Pending:
                raise
            except (TimeoutError, ValueError) as err:
                record(db, run, m, "error", str(err))


def execute(db, args):
    if db.execute("select version from intake_protocol").fetchone() != (1,):
        raise ValueError("Приём редакций недоступен")
    # Сессионная блокировка снимается при закрытии соединения, в том числе при аварии.
    if not db.execute("select pg_try_advisory_lock(610044)").fetchone()[0]:
        print("Другой импорт ещё выполняется")
        return 2
    if db.execute("select exists(select from intake_state where status in ('pending','retry'))").fetchone()[0]:
        print("Ожидается обработка документов предыдущего запуска")
        return 2
    db.execute("""update import_run set status='error', finished=now(), note='Прервано до завершения'
                  where status='running' and mode<>'probe'""")
    limit = {"plan": 2, "file": 0}.get(args.mode)
    if args.mode == "discover" and args.max_pages and args.max_plans:
        limit = args.max_pages + args.max_plans
    years = ", ".join(map(str, getattr(args, "years", []))) or None
    run = db.execute("insert into import_run(mode,request_limit,years) values (%s,%s,%s) returning id",
                     (args.mode, limit, years)).fetchone()[0]
    note, status = None, "ok"
    try:
        if args.mode == "file":
            meta, html = local(args.manifest)
            snapshot(meta, html)
            publish(db, run, meta, html, "file")
        else:
            note = online(db, run, args)
    except (Blocked, ValueError, TimeoutError) as err:
        note, status = str(err), "error"
    except Exception as err:
        note, status = "Сбой импорта: " + type(err).__name__, "error"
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
        with psycopg.connect(autocommit=True) as conn:
            sys.exit(execute(conn, options))
    except psycopg.Error as error:
        print("Проверьте подключение и схему PostgreSQL:", type(error).__name__, file=sys.stderr)
        sys.exit(2)
