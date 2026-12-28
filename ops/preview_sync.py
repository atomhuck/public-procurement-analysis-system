"""Односторонняя доставка из работающего пилота в его отдельную копию MVP 2.1."""
import os
import time
from datetime import datetime, timezone

import psycopg


def connect(source):
    """Адреса фиксированы. При подмене сети проверяем также имя базы на сервере."""
    name = "procurement" if source else "procurement_preview"
    db = psycopg.connect(
        host="procurement-live-db-1" if source else "procurement-preview21-db-1",
        dbname=name, user="procurement_app" if source else "postgres",
        password=os.environ["SOURCE_PASSWORD" if source else "PREVIEW_PASSWORD"],
        connect_timeout=4, application_name="preview_sync",
        options="-c statement_timeout=8000 -c lock_timeout=1500" +
        (" -c default_transaction_read_only=on" if source else ""))
    db.isolation_level = psycopg.IsolationLevel.REPEATABLE_READ
    if db.execute("select current_database(),current_setting('transaction_read_only')").fetchone() != (
            name, "on" if source else "off"):
        db.close()
        raise RuntimeError("Неверное подключение")
    return db


def transfer(src, dst, table, keys, where="", args=(), omit=()):
    """Имена таблиц и полей задаются кодом. Значения передаются параметрами без потери точности JSON."""
    rows = src.execute(f"select row_to_json(t)::text from {table} t {where}", args).fetchall()
    if not rows:
        return
    columns = [c.name for c in dst.execute(f"select * from {table} limit 0").description
               if c.name not in omit]
    fields = ",".join(columns)
    action = ""
    if keys:
        changes = ",".join(c for c in columns if c not in keys.split(","))
        action = (f"on conflict ({keys}) do update set ({changes}) = row(" +
                  ",".join("excluded." + c for c in changes.split(",")) +
                  f") where {table}.* is distinct from excluded.*")
    dst.execute(f"""insert into {table} ({fields}) overriding system value
        select {fields} from json_populate_recordset(null::{table}, %s::json) {action}""",
                ("[" + ",".join(row[0] for row in rows) + "]",))


def sync():
    """Одна согласованная порция. Курсор продвигается только вместе с записью в копию."""
    with connect(True) as src, connect(False) as dst:
        if not dst.execute("select pg_try_advisory_xact_lock(610047)").fetchone()[0]:
            return
        seq, = dst.execute("select sequence from processing_guard").fetchone()
        # Не подмешиваем иной стенд или независимый поток. Проверяем последнюю квитанцию.
        if not seq:
            raise RuntimeError("Нужна исходная копия")
        checkpoint = """select delivery_id,status,outcome from intake left join intake_receipt
                        using(delivery_id) where sequence=%s"""
        last = dst.execute(checkpoint, (seq,)).fetchone()
        if not last or last[1] != "done" or last != src.execute(checkpoint, (seq,)).fetchone():
            raise RuntimeError("Ожидание совпадающих квитанций")
        dst.execute("""create table if not exists preview_cursor
                     (singleton boolean primary key check(singleton), item bigint not null)""")
        dst.execute("""insert into preview_cursor select true,coalesce(max(id),0) from import_item
                       on conflict do nothing""")
        item, = dst.execute("select item from preview_cursor").fetchone()
        transfer(src, dst, "import_run", "id")
        # Действия планирует только источник. В MVP передаём состояние для чтения.
        if all(db.execute("select to_regclass('quarantine_case')").fetchone()[0] for db in (src,dst)):
            transfer(src, dst, "quarantine_case", "plan_number,version")
        transfer(src, dst, "source_state", "name")
        transfer(src, dst, "schedule_run", "job,local_day")
        transfer(src, dst, "request_log", "id", "where id > %s",
                 dst.execute("select coalesce(max(id),0) from request_log").fetchone())
        # Карточки нужны для барьера полноты. Не перечитываем тысячи строк при каждой печатной форме.
        progress = "select * from registry_progress order by run_id,plan_year,pass"
        if src.execute(progress).fetchall() != dst.execute(progress).fetchall():
            transfer(src, dst, "registry_progress", "run_id,plan_year,pass")
            transfer(src, dst, "registry_card", "run_id,plan_year,pass,plan_number")
        # Пропуски и ошибки не проходят через очередь. Локальный id назначает копия.
        transfer(src, dst, "import_item", "", "where id>%s and delivery_id is null", (item,), ("id",))
        dst.execute("update preview_cursor set item=%s",
                    src.execute("select coalesce(max(id),0) from import_item").fetchone())

        batch = src.execute("""select sequence,status,run_id,payload::text from intake
                             where sequence>%s order by sequence limit 100""", (seq,)).fetchall()
        for number, status, run, body in batch:
            if status != "done":
                break
            if number != seq + 1:
                raise RuntimeError("Разрыв последовательности")
            # При догоняющем чтении барьер года должен увидеть незакрытый запуск.
            dst.execute("update import_run set status='running',finished=null where id=%s", (run,))
            seq, = dst.execute("select submit_intake(%s::jsonb)", (body,)).fetchone()
            if seq != number:
                raise RuntimeError("Неверный номер пакета")
        if not batch:
            transfer(src, dst, "import_scope", "run_id,law,region,plan_year")
        return seq, len(batch)


if __name__ == "__main__":
    while True:
        try:
            seq, count = sync()
            print(datetime.now(timezone.utc).isoformat(), "sequence", seq, "batch", count, flush=True)
            time.sleep(3 if count else 15)
        except Exception as exc:
            # Не выводим параметры подключения или содержимое пакета в журнал.
            print("sync paused", type(exc).__name__, getattr(exc, "sqlstate", None), flush=True)
            time.sleep(15)
