"""Нестандартные шапки и сетевые ограничения без реальных запросов."""
from datetime import datetime
import pytest
from src.alternate import alternate, HEADINGS
from src.remediation import damaged, near_schedule, classify, refetch, DELAYS


def sample():
    # ИКЗ и номер переставлены, последние три пустые ячейки объединены.
    order = [1,0,*range(2,14)]
    headings = "".join(f"<th>{HEADINGS[i]}</th>" for i in order)
    row = ["0001","1"*36,"71.12","Проект","Схема","2027","120","10","20","90","0"]
    data = "".join(f"<td>{row[i]}</td>" for i in order[:11])
    return f"""на 2026 финансовый год<table><tr>{headings}</tr>
        <tr>{data}<td colspan="3"></td></tr>
        <tr><td colspan="6">Всего для осуществления закупок</td>
        <td>120</td><td>10</td><td>20</td><td>90</td><td>0</td></tr></table>"""


def test_header_mapping():
    rows, totals = alternate(sample(),2026,None)
    assert rows[0]["ikz"] == "1"*36 and rows[0]["amounts"] == totals
    for bad in (sample().replace("Код","Наименование"), sample().replace("120","119",1),
                sample().replace('colspan="3">','colspan="3">значение')):
        with pytest.raises(ValueError):
            alternate(bad,2026,None)


def test_damage():
    assert damaged("<html>обрыв") == "Обрыв HTML"
    assert damaged("<title>Превышен лимит времени ожидания.</title>") == "Тайм-аут ЕИС"
    assert damaged(sample()) is None
    assert classify("Не сходятся платежи позиции") == "Финансы"
    assert classify("Повтор ИКЗ") == "ИКЗ"
    assert classify("Контрольная сумма файла не совпадает") == "Реквизиты"


def test_offline_and_slot(monkeypatch):
    assert DELAYS == (900,3600,21600,86400)
    assert near_schedule(datetime(2026,1,1,23,55),"00:02")
    assert near_schedule(datetime(2026,1,1,0,3),"00:02")
    assert not near_schedule(datetime(2026,1,1,10,0),"00:02")
    monkeypatch.setenv("QUARANTINE_FETCH","1")
    monkeypatch.setenv("PILOT_OFFLINE","1")
    assert refetch(None,None)==900

def test_busy_collector_does_not_consume_attempt(monkeypatch):
    from unittest.mock import MagicMock
    from src import remediation
    monkeypatch.setenv("QUARANTINE_FETCH", "1")
    monkeypatch.delenv("PILOT_OFFLINE", raising=False)
    monkeypatch.setattr(remediation, "near_schedule", lambda *args: False)
    db = MagicMock()
    db.execute.return_value.fetchall.return_value = [("1"*18, 5, 0, 0)]
    db.execute.return_value.fetchone.return_value = (False,)
    assert refetch(db, "unused") == 300
    assert db.execute.call_count == 2
    assert "pg_try_advisory_lock(610044)" in db.execute.call_args.args[0]
