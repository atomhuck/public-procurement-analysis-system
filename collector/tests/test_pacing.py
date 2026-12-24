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
