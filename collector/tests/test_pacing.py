from unittest.mock import Mock, MagicMock
import pytest
from src.pacing import reserve, fetch, Blocked


def test_restart_and_shared_clock():
    db = MagicMock()
    db.execute.return_value.fetchone.side_effect = [(0,), (53,), (0,)]
    sleep = Mock()
    reserve(db, 1, "реестр", sleep)
    reserve(db, 2, "форма", sleep)
    sleep.assert_called_once_with(53)
    assert db.transaction.call_count == 3


def test_timeout_and_block():
    load = Mock(side_effect=[TimeoutError(), (503, "", 130), (200, "ok", 0)])
    gate = Mock()
    wait = Mock()
    assert fetch(gate, load, wait) == "ok"
    assert gate.call_count == 3
    wait.assert_called_with(130)
    for code in (403, 429):
        with pytest.raises(Blocked):
            fetch(gate, lambda: (code, "", 0), wait)
    with pytest.raises(TimeoutError):
        fetch(gate, Mock(side_effect=TimeoutError), wait)


def test_temporary_failures_reserve_every_slot():
    clock = [0]
    starts = []

    def advance(seconds):
        clock[0] += seconds

    def gate():
        if starts:
            clock[0] = max(clock[0], starts[-1]+60)
        starts.append(clock[0])

    assert fetch(gate, Mock(side_effect=[TimeoutError(), (503, "", 90), (200, "готово", 0)]), advance) == "готово"
    assert starts == [0, 60, 180]


def test_browser_and_tls_stop(monkeypatch):
    from src import eis
    page = MagicMock()
    monkeypatch.setattr(eis, "reserve", Mock())
    page.goto.side_effect = eis.Error("ERR_CERT_AUTHORITY_INVALID")
    with pytest.raises(Blocked):
        eis.page_html(page, None, 1, eis.REGISTRY, "Проверка")
    page.goto.side_effect = None
    page.goto.return_value.status = 200
    page.url = eis.REGISTRY
    page.locator.return_value.count.return_value = 0
    page.title.return_value = "Проверка браузера"
    page.wait_for_function.side_effect = eis.Error("timeout")
    with pytest.raises(Blocked):
        eis.page_html(page, None, 1, eis.REGISTRY, "Проверка")
    assert page.goto.call_count == 2
