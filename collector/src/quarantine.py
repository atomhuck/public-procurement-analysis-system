"""Локальная сверка и очередь повторного получения повреждённых форм."""
from contextlib import closing
import hashlib
from pathlib import Path
import re
import time

import psycopg
from psycopg.types.json import Jsonb

from .cli import local
from .alternate import alternate
from .remediation import damaged, save_case, refetch
from .repository import record
from .snapshot_adapter import adapt

ROOT = Path("/snapshots")
PREFIX = "Автоповтор карантина "
# Новый разбор имеет смысл после изменения алгоритма или набора исходных форм.
PARSER = hashlib.sha256(b"".join(Path(__file__).with_name(name).read_bytes() for name in
                                 ("print_form.py", "snapshot_adapter.py", "cli.py", "quarantine.py",
                                  "alternate.py", "remediation.py", "eis.py"))).digest()

# Повторяем только отказ локального разбора. Отказ обработчика имеет delivery_id
# и требует отдельного решения. Не откатываем план после обнаружения новой версии.
CANDIDATES = """
    select distinct on (i.plan_number, i.version)
           i.plan_number, i.version, i.plan_year, i.source
    from import_item i join import_run r on r.id=i.run_id
    join known_plans k on k.number=i.plan_number
    where r.mode in ('discover','plan') and i.outcome='quarantine'
      and i.delivery_id is null and i.version=k.highest_seen
      and (k.current_version is null or k.current_version<i.version)
    order by i.plan_number, i.version, i.id desc
"""


def manifests(key):
    number, version, _, _ = key
    if not re.fullmatch(r"[0-9]{18}", number):
        return []
    folder = ROOT / number / str(version)
    return sorted(p for p in folder.glob("*/manifest.json")
                  if re.fullmatch("[0-9a-f]{64}", p.parent.name))


def marker(key, paths):
    files = [(p.parent.name, p.with_name("form.html").exists()) for p in paths]
    fingerprint = hashlib.sha256(PARSER + repr((key, files)).encode())
    return f"{PREFIX}{key[0]} v{key[1]} · {fingerprint.hexdigest()[:20]}"


def prepare(key, paths, report=None):
    """Не выбираем произвольно одну из разных форм с теми же реквизитами."""
    if report is None:
        report = {}
    report["strategy"] = "Сверка сохранённой формы"
    matches, problem = [], None
    for path in paths:
        if not all(p.resolve().is_relative_to(ROOT) for p in (path, path.with_name("form.html"))):
            raise ValueError("Файл вне архива")
        if not path.with_name("form.html").exists():
            problem = "Нет файла формы"
            continue
        meta, html = local(path)
        if meta["sha256"] != path.parent.name:
            raise ValueError("Хеш не совпадает с каталогом формы")
        if tuple(meta[k] for k in ("number", "version", "year", "url")) == key:
            issue = damaged(html)
            if issue:
                problem = issue
                continue
            matches.append((meta, html))
    if not matches and (problem or not paths):
        raise ValueError(problem or "Нет файла формы")
    if len(matches) != 1:
        raise ValueError("Нужна единственная форма с реквизитами из карантина")
    meta, html = matches[0]
    try:
        body = adapt(meta, html, 0, "replay", "quarantine")
    except ValueError as primary:
        report["strategy"] = "Разбор по заголовкам"
        try:
            body = adapt(meta, html, 0, "replay", "quarantine", parser=alternate)
        except ValueError as second:
            raise ValueError(f"{primary}. Проверка по заголовкам: {second}") from second
    if not re.fullmatch(r"(?:[0-9]{10}|[0-9]{12})", body["snapshot"]["customer"]["inn"] or ""):
        raise ValueError("Не подтверждён ИНН заказчика")
    if any("две одинаковые" in (x["basis"] or "") for x in body["snapshot"]["positions"]):
        report["strategy"] += " · сверка дублей и пяти итогов"
    return body


def finish(db):
    """Квитанция сохраняется в БД даже при перезапуске службы."""
    for run, outcome in db.execute("""
        select r.id,s.outcome from import_run r join intake_state s on s.run_id=r.id
        where r.mode='file' and r.status='running' and starts_with(r.note,%s)
    """, (PREFIX,)).fetchall():
        if not outcome:
            return False
        status = "ok" if outcome in ("applied", "duplicate", "superseded") else "partial"
        db.execute("update import_run set status=%s,finished=now() where id=%s", (status, run))
        print(f"Автоповтор № {run} · {outcome}")

    return True


def tick(db):
    """Одна форма за цикл, одна служба на базу. Блокировка до закрытия соединения."""
    if not db.execute("select pg_try_advisory_lock(610048)").fetchone()[0] or not finish(db):
        return 30
    # Сетевой повтор тоже владеет 610048. После аварии запись могла остаться
    # открытой даже на последней попытке, когда следующего запроса уже не будет.
    db.execute("""update import_run set status='error',finished=now(),note='Оборван повтор загрузки'
                  where mode='quarantine' and status='running'""")
    tried = {row[0] for row in db.execute(
        "select note from import_run where mode='file' and starts_with(note,%s)", (PREFIX,))}
    for key in db.execute(CANDIDATES).fetchall():
        report = {}
        try:
            paths = manifests(key)
            note = marker(key, paths)
            if note in tried:
                continue
            body = prepare(key, paths, report)
            reason = None
        except (ValueError, KeyError, TypeError, IndexError, ArithmeticError, AttributeError) as error:
            # Не включаем в журнал содержимое повреждённого файла.
            reason = str(error)[:500] if isinstance(error, ValueError) else "Неверная структура архива"
            reason = reason or "Не удалось проверить форму"
        except OSError:
            print("Архив временно недоступен", key[0])
            continue

        # Вся работа с файлами завершена до транзакции. При занятой очереди уступаем.
        with db.transaction():
            db.execute("set local lock_timeout='500ms'")
            if db.execute("select exists(select from intake_state where status in ('pending','retry'))").fetchone()[0]:
                return 30
            if key not in db.execute(CANDIDATES).fetchall():
                return 2
            number, version, year, url = key
            run, = db.execute("""
                insert into import_run(mode,years,found,request_limit,note)
                values('file',%s,1,0,%s) returning id
            """, (str(year), note)).fetchone()
            save_case(db, key, run, report.get("strategy", "Проверка архива"), reason)
            if reason:
                record(db, run, dict(number=number, version=version, year=year, url=url),
                       "quarantine", reason)
                db.execute("update import_run set status='partial',finished=now() where id=%s", (run,))
            else:
                body["runId"] = run
                db.execute("select submit_intake(%s)", (Jsonb(body),))
        print(note, run, "остался в карантине" if reason else "передан в очередь")
        if not reason:
            for _ in range(20):
                time.sleep(0.5)
                if finish(db):
                    break
        return 2  # Один сигнал может соответствовать нескольким документам.
    return refetch(db, CANDIDATES)


def listen(events):
    # Сначала регистрируем LISTEN, затем проверяем накопившиеся записи.
    # Отдельное соединение не теряет сигналы во время работы с файлами.
    events.execute("listen eis_quarantine")
    print("Ожидание событий карантина")
    while True:
        with psycopg.connect(autocommit=True, connect_timeout=5) as db:
            delay = tick(db)
        with closing(events.notifies(timeout=delay, stop_after=1)) as signals:
            if next(signals, None) is not None:
                print("Получен сигнал карантина")


def main():
    while True:
        try:
            with psycopg.connect(autocommit=True, connect_timeout=5,
                                 application_name="quarantine_listener") as events:
                listen(events)
        except psycopg.Error as error:
            print("Ошибка проверки карантина", type(error).__name__)
            time.sleep(30)


if __name__ == "__main__":
    main()
