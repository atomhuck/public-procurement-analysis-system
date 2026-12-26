"""Уже принятая форма пропускается даже после нового запуска процесса."""
from argparse import Namespace
from unittest.mock import MagicMock
from src import cli


def test_known_form(monkeypatch):
    db = MagicMock()
    db.execute.return_value.fetchone.return_value = (2,)
    cards = [dict(number="1", year=2027, version=2, url="local")]
    monkeypatch.setattr(cli, "browser", MagicMock())
    monkeypatch.setattr(cli, "discover", lambda *args: cards)
    fetch = MagicMock()
    monkeypatch.setattr(cli, "page_html", fetch)
    cli.online(db, 2, Namespace(mode="discover"))
    fetch.assert_not_called()
    assert all("subscription" not in str(call) for call in db.execute.call_args_list)


def test_limited_new_skips_known(monkeypatch):
    db = MagicMock()
    db.execute.return_value.fetchone.side_effect = [(1,), None, None]
    cards = [dict(number=str(i),year=2027,version=1,url="local") for i in range(3)]
    monkeypatch.setattr(cli, "browser", MagicMock())
    monkeypatch.setattr(cli, "discover", lambda *args: cards)
    monkeypatch.setattr(cli, "cached", lambda m: None)
    monkeypatch.setattr(cli, "snapshot", MagicMock())
    monkeypatch.setattr(cli, "publish", MagicMock())
    monkeypatch.setattr(cli, "signal", lambda *args,**kwargs:"observed")
    fetch = MagicMock()
    monkeypatch.setattr(cli, "page_html", fetch)
    cli.online(db, 3, Namespace(mode="discover",max_new=1))
    fetch.assert_called_once()

def test_partial_scope_records_typed_warning(monkeypatch):
    """PostgreSQL не выводит тип параметра из вариативной сигнатуры concat_ws."""
    monkeypatch.setattr(cli, "signal", lambda *args, **kwargs: "partial")
    db = MagicMock()
    cli.finish(db, 3, 2026, {"warning": "Разные итоги"})
    sql, params = db.execute.call_args.args
    assert "%s::text" in sql
    assert params == ("2026 · Разные итоги", 3)
