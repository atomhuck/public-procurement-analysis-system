"""Настройка и восстановление проверяются без доступа к ЕИС."""
from types import SimpleNamespace
from unittest.mock import MagicMock, Mock
import time
import pytest
from src import cli, eis, pacing, registry


def test_dynamic_interval(tmp_path, monkeypatch):
    monkeypatch.setenv("SNAPSHOTS", str(tmp_path))
    path = tmp_path / ".eis-interval"
    assert pacing.interval() == 60
    for value, expected in [("120", 120), ("30", 60), ("bad", 900), ("1500", 900)]:
        path.write_text(value)
        assert pacing.interval() == expected
    path.write_text("60")
    feedback = pacing.Feedback()
    assert feedback.observe(503, 1) == 120
    assert feedback.observe(200, 36) == 240
    assert feedback.observe(200, 1) == 210
    for _ in range(6):
        assert feedback.observe(200, 2) >= 60
    assert feedback.observe(200, 1) == 60


def test_window_includes_retries():
    with pacing.window(time.time()+15), pytest.raises(pacing.WindowClosed):
        pacing.fetch(Mock(), lambda: (503, "", 90), Mock())
    assert pacing.deadline.get() is None


def test_http_200_timeout_is_not_a_snapshot(monkeypatch):
    page = MagicMock()
    page.goto.return_value.status = 200
    page.title.return_value = " Превышен лимит времени ожидания. "
    page.locator.return_value.count.return_value = 0
    page.url = eis.REGISTRY
    monkeypatch.setattr(eis, "reserve", Mock())
    monkeypatch.setattr(eis, "fetch", lambda gate, visit, **kw: visit())
    with pytest.raises(TimeoutError):
        eis.page_html(page, None, 1, eis.REGISTRY, "Печатная форма")
    page.content.assert_not_called()


def test_timeout_not_reused(tmp_path, monkeypatch):
    monkeypatch.setenv("SNAPSHOTS", str(tmp_path))
    folder = tmp_path / "1/2/a"
    folder.mkdir(parents=True)
    (folder / "manifest.json").touch()
    m = dict(number="1", version=2, year=2026, org="2", url="u")
    monkeypatch.setattr(cli, "local", lambda path: (m, "<title>Превышен лимит времени ожидания.</title>"))
    assert cli.cached(m) is None
    monkeypatch.setattr(cli, "local", lambda path: (m, "<title>План</title>"))
    assert cli.cached(m) is not None


def test_backlog_never_closes_year(monkeypatch):
    args = SimpleNamespace(day=True, coverage={}, deadline=time.time()+30, years=[2026], mode="discover")
    db = MagicMock()
    m = dict(region="61", number="1", year=2026, version=1, org="2", customer="Учебный",
             url=eis.BASE+"os/printForm/view.html?printFormId=1", card=eis.BASE+"card")
    db.execute.return_value.fetchone.return_value = (2, 1, 1, True, None, 1)
    db.execute.return_value.fetchall.return_value = [("1", 1, m, None)]
    assert registry.backlog(db, args, 2026) == (2, [m])
    monkeypatch.setattr(cli, "browser", MagicMock())
    monkeypatch.setattr(cli, "discover", Mock(side_effect=AssertionError))
    monkeypatch.setattr(cli, "process_cards", Mock(return_value=True))
    monkeypatch.setattr(cli, "finish", Mock())
    monkeypatch.setattr(registry, "backlog", lambda *_: (2, [m]))
    db.execute.return_value.fetchall.return_value = []
    cli.online(db, 3, args)
    stats = cli.finish.call_args.args[-1]
    assert stats["limited"] and not stats["exhausted"] and not stats.get("verified")


def test_reject_incomplete_or_unnecessary_checkpoint():
    db = Mock()
    args = SimpleNamespace(day=True, deadline=time.time()+3600)
    db.execute.return_value.fetchone.return_value = (2, 1, 1, True, None, 1)
    db.execute.return_value.fetchall.return_value = []
    assert registry.backlog(db, args, 2026) is None
    db.execute.return_value.fetchall.return_value = [("1", 1, {"region":"77"}, None)]
    assert registry.backlog(db, args, 2026) is None
    db.execute.return_value.fetchone.return_value = (2, 1, 1, True, "ошибка", 1)
    assert registry.backlog(db, args, 2026) is None

@pytest.mark.parametrize("eligible,saved", [(False, None), (True, None), (True, (26, [{}]))])
def test_operator_checkpoint(monkeypatch, eligible, saved):
    """Проверка допуска ничего не пишет и не присваивает ручному запуску день расписания."""
    from datetime import datetime, timezone
    monkeypatch.setenv("MONITOR_YEARS", "2027,2026")
    monkeypatch.setenv("MONITOR_TIME", "02:00")
    monkeypatch.setenv("MONITOR_ZONE", "Europe/Moscow")
    db = Mock()
    db.execute.return_value.fetchone.return_value = (eligible,)
    args = SimpleNamespace(years=[2026], resume_run=27, max_pages=None, max_new=None, max_plans=None)
    monkeypatch.setattr(registry, "backlog", Mock(return_value=saved))
    now = datetime(2026, 12, 28, 10, tzinfo=timezone.utc)
    if saved:
        cli.prepare_resume(db, args, now)
        assert args.checkpoint == saved and not hasattr(args, "day")
        assert args.deadline == datetime(2026, 12, 28, 22, 55, tzinfo=timezone.utc).timestamp()
    else:
        with pytest.raises(ValueError):
            cli.prepare_resume(db, args, now)
    assert db.execute.call_count == 1
    assert registry.backlog.call_count == int(eligible)
    with pytest.raises(ValueError):
        cli.prepare_resume(db, args, now.replace(hour=22, minute=58))
