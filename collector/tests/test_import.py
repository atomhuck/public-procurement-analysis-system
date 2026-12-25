"""Приём проверяем без записи тестовых строк в подключённую БД."""
from unittest.mock import Mock, patch
from uuid import uuid4
import pytest
from src.repository import send, Pending


def test_transport_reuses_envelope():
    db = Mock(autocommit=True)
    db.execute.return_value.fetchone.return_value = ("duplicate", "Повтор")
    body = dict(deliveryId=str(uuid4()))
    assert send(db, body)[0] == "duplicate"
    assert "submit_intake" in db.execute.call_args_list[0].args[0]
    db.autocommit = False
    with pytest.raises(ValueError):
        send(db, body)


def test_late_receipt_is_not_success():
    db = Mock(autocommit=True)
    with patch("src.repository.time.monotonic", side_effect=[0, 31]), pytest.raises(Pending):
        send(db, dict(deliveryId=str(uuid4())))
    assert db.execute.call_count == 1
