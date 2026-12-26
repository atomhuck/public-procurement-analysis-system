"""Управляемые часы. Никаких обращений к поставщику."""
from datetime import datetime, timedelta
from unittest.mock import Mock
import pytest
from src.schedule import config, tick


def test_three_days_and_restart():
    seen = set()
    db = Mock()

    def query(sql, params=()):
        if "pg_try_advisory_lock" in sql:
            return Mock(fetchone=lambda: (True,))
        if "insert into schedule_run" in sql:
            assert "on conflict(job,local_day)" in sql
            date = params[0]
            inserted = date not in seen
            seen.add(date)
            return Mock(rowcount=int(inserted))
        return Mock()

    db.execute.side_effect = query
    start = datetime(2026, 12, 1)
    run = Mock(return_value=0)
    for hour in range(72):
        for _ in range(2):
            tick(db, config({}), start+timedelta(hours=hour), run)
    assert run.call_count == len(seen) == 3


@pytest.mark.parametrize("env", [{"MONITOR_YEARS":"2027,2027"}, {"MONITOR_REGION":"77"},
                                 {"MONITOR_TIME":"26:99"}, {"MONITOR_YEARS":"20"}])
def test_bad_configuration(env):
    with pytest.raises(ValueError):
        config(env)
