"""Демонстрация на выделенном томе. Учебные строки проходят штатный обработчик."""
from copy import deepcopy
from datetime import datetime, timezone
from hashlib import sha256
from pathlib import Path
import json
import sys
import psycopg
from src.repository import send
from uuid import uuid4


def submit(db, mode):
    if db.info.dbname != "procurement_demo" or db.info.host != "db":
        raise SystemExit("Требуется отдельная демонстрационная БД")
    if db.execute("select name from demo_guard.marker").fetchall() != [("synthetic-only",)]:
        raise SystemExit("Нет метки тестового тома")
    if not db.execute("select pg_try_advisory_lock(610044)").fetchone()[0]:
        raise SystemExit("Загрузка уже запущена")
    version = int(mode == "revision")
    doc = json.loads(Path(f"/fixtures/html-{version}.json").read_text("utf8"))
    known = db.execute("select number,current_version from known_plans").fetchall()
    if any(n != doc["planNumber"] for n, _ in known) or (version and not known):
        raise SystemExit("Проверьте исходный срез")
    if mode == "catalog":
        # Отдельный чистый проект для измерения каталога, без смешивания с демонстрацией.
        if known:
            raise SystemExit("Для измерения нужен пустой том")
        for i in range(101, 1001):
            row = deepcopy(doc["positions"][0])
            row.update(number=f"{i:04}", ikz=f"{i:036}", title=f"Работы {i}")
            doc["positions"].append(row)
        doc["totals"][:2] = ["595000.00"] * 2
    run = db.execute("insert into import_run(mode,years,pages,found,expected) values ('discover','2027',1,1,1) returning id").fetchone()[0]
    try:
        body = dict(schemaVersion=1, deliveryId=str(uuid4()), type="snapshot", purpose="live", source="demo",
                    method="fixture", runId=run, region="61", law="44", planYear=2027, planNumber=doc["planNumber"],
                    revision=version, sourceId="example", fetchedAt=datetime.now(timezone.utc).isoformat(),
                    cardUrl="https://zakupki.gov.ru/", sha256=sha256(json.dumps(doc).encode()).hexdigest(), snapshot=doc)
        result, reason = send(db, body)
        if result not in ("applied", "duplicate"):
            raise ValueError(reason)
        # Учебный набор не выдаём за два обхода реестра ЕИС.
        end, _ = send(db, dict(body, deliveryId=str(uuid4()), type="scopeClosed",
                                found=1, expected=1, pages=1, exhausted=True, limited=False))
        if end != "closed":
            raise ValueError("Охват не подтверждён")
        print(result, len(doc["positions"]), end)
    except Exception:
        db.execute("update import_run set status='error',finished=now() where id=%s", (run,))
        raise
    db.execute("update import_run set status='ok',finished=now() where id=%s", (run,))


if __name__ == "__main__":
    if sys.argv[1:] not in (["baseline"], ["revision"], ["catalog"]):
        raise SystemExit("Режимы baseline, revision или catalog")
    with psycopg.connect(autocommit=True) as conn:
        submit(conn, sys.argv[1])
