"""Без сетевых запросов проверяем паузы, отказ в доступе и конкуренцию с расписанием."""
from datetime import datetime, timedelta, timezone
from unittest.mock import MagicMock, Mock

import pytest

from src import recovery, eis, pacing

ENV = {"MONITOR_YEARS": "2027,2026", "RECOVERY_FIRST_RUN": "28"}
NOW = datetime(2026, 12, 28, 12, tzinfo=timezone.utc)


def failure(age, count=1, years="2026", now=NOW):
    at = now - timedelta(minutes=age)
    return 28, years, at, at, now, count


@pytest.mark.parametrize("attempt,minutes", [(1, 15), (2, 60), (3, 180)])
def test_retry_budget(attempt, minutes):
    assert recovery.options(ENV, failure(minutes-1, attempt)) is None
    args = recovery.options(ENV, failure(minutes, attempt))
    assert args.recovering == 28 and args.years == [2026] and not hasattr(args, "day")
    assert args.deadline == NOW.replace(hour=22, minute=55).timestamp()


def test_expired_budget_and_schedule():
    assert recovery.options(ENV, failure(5000, 4)) is None
    assert recovery.options(ENV, failure(30, years="2025")) is None
    for when in [NOW.replace(hour=22, minute=55), NOW.replace(hour=23)]:
        assert recovery.options(ENV, failure(60, now=when)) is None


def test_single_owner(monkeypatch):
    db = Mock()
    run = Mock()
    monkeypatch.setattr(recovery.cli, "execute", run)
    recovery.tick(db, dict(ENV, PILOT_OFFLINE="1"))
    db.execute.assert_not_called()
    db.execute.return_value.fetchone.side_effect = [(False,), (True,), None, (True,), failure(20)]
    recovery.tick(db, ENV)
    recovery.tick(db, ENV)
    run.assert_not_called()
    recovery.tick(db, ENV)
    run.assert_called_once()
    assert pacing.deadline.get() is None


@pytest.mark.parametrize("captcha,error,eligible", [
    (True, eis.BrowserTimeout("timeout"), False),
    (False, eis.Error("crash"), False),
    (False, eis.BrowserTimeout("timeout"), True),
])
def test_browser_timeout_only(monkeypatch, captcha, error, eligible):
    page = MagicMock()
    page.goto.return_value.status = 200
    page.url = eis.REGISTRY
    page.title.return_value = "Проверка браузера"
    page.locator.return_value.count.return_value = int(captcha)
    page.wait_for_function.side_effect = error
    monkeypatch.setattr(eis, "reserve", Mock())
    with pytest.raises(pacing.Blocked) as exc:
        eis.page_html(page, None, 1, eis.REGISTRY, "Проверка")
    assert (str(exc.value) == recovery.TIMEOUT) == eligible
    page.goto.assert_called_once()
