"""Клиент очереди. Сборщик не меняет подтверждённые редакции."""
import time
from uuid import uuid4
from psycopg.types.json import Jsonb
from .snapshot_adapter import adapt


class Pending(TimeoutError):
    """Пакет уже принят. Повторный сетевой запрос не нужен."""


def record(db, run, m, outcome, note=""):
    db.execute("""insert into import_item(run_id,plan_number,version,plan_year,outcome,note,source)
                  values (%s,%s,%s,%s,%s,%s,%s)""",
               (run, m["number"], m["version"], m["year"], outcome, note, m["url"]))
    return outcome


def send(db, body):
    """Требуется autocommit, иначе обработчик не увидит принятую посылку."""
    if not db.autocommit:
        raise ValueError("Для передачи необходим autocommit")
    db.execute("select submit_intake(%s)", (Jsonb(body),))
    end = time.monotonic() + 30
    while time.monotonic() < end:
        receipt = db.execute("select outcome,reason from intake_state where delivery_id=%s",
                             (body["deliveryId"],)).fetchone()
        if receipt and receipt[0]:
            return receipt
        time.sleep(0.2)
    raise Pending("Ожидается подтверждение обработки")


def signal(db, run, year, kind, **details):
    return send(db, dict(schemaVersion=1, deliveryId=str(uuid4()), runId=run, type=kind,
                         source="eis", method="registry", purpose="live", law="44",
                         region="61", planYear=year, **details))[0]


def publish(db, run, m, html, method="discover"):
    try:
        body = adapt(m, html, run, "replay" if method == "file" else "live", method)
    except ValueError as err:
        return record(db, run, m, "quarantine", str(err))
    result, reason = send(db, body)
    if result == "applied":
        return reason
    if result in ("duplicate", "superseded"):
        return "skipped"
    return "error" if result == "failed" else "quarantine"
