from pathlib import Path
import psycopg
import pytest
from src.repository import publish


def test_revisions_rollback_and_quarantine():
    html = (Path(__file__).parent / "fixtures/plan.html").read_text("utf8").replace(
        "<table>", "<table><tr><td>Полное наименование</td><td>Тест</td><td>ИНН</td><td></td></tr>")
    meta = dict(number="000000000000000001", version=1, year=2026, customer="Тест",
                org="fixture", region="61", published=None, card="test", url="test",
                fetched="2026-01-01T00:00:00Z")
    with psycopg.connect() as db, db.transaction(force_rollback=True):
        run = db.execute("insert into import_run(mode,request_limit) values ('test',0) returning id").fetchone()[0]
        assert publish(db, run, meta, html) == "added"
        assert publish(db, run, meta, html) == "skipped"
        assert publish(db, run, meta, html.replace("водовода", "сети")) == "quarantine"
        meta["version"] = 2
        assert publish(db, run, meta, "bad") == "quarantine"
        sql = "select current_version,stale from plan where number=%s"
        assert db.execute(sql, (meta["number"],)).fetchone() == (1, True)
        assert publish(db, run, meta, html) == "updated"
        assert db.execute(sql, (meta["number"],)).fetchone() == (2, False)
