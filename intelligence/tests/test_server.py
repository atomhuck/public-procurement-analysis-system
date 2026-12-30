"""Закрытый интерфейс E5 на случайном loopback-порту без рабочих адресов."""
from http.client import HTTPConnection
import json
from threading import Thread
from unittest.mock import Mock, patch

import pytest

from intelligence.server import ModelServer, Slots
from intelligence.encoder import MANIFEST, InvalidBatch, InvalidModel


@pytest.fixture
def service():
    model = Mock()
    model.encode.return_value = {"items": [], "fingerprint": MANIFEST["fingerprint"]}
    with ModelServer(("127.0.0.1", 0), model) as server:
        worker = Thread(target=server.serve_forever, kwargs={"poll_interval": .01}, daemon=True)
        worker.start()
        try:
            yield server
        finally:
            server.shutdown()
            worker.join(timeout=3)


def call(server, method="POST", path="/v1/encode", body=b"{}", **headers):
    client = HTTPConnection(*server.server_address, timeout=4)
    try:
        client.request(method, path, body=body, headers={"Content-Type": "application/json"} | headers)
        response = client.getresponse()
        assert response.getheader("Cache-Control") == "no-store"
        assert not response.getheader("Access-Control-Allow-Origin")
        return response.status, json.loads(response.read())
    finally:
        client.close()


def test_health_and_encode(service):
    assert call(service, "GET", "/health/ready") == (200, MANIFEST)
    body = {"kind": "query", "fingerprint": MANIFEST["fingerprint"],
            "items": [{"key": "1", "text": "Ремонт теплотрассы"}]}
    assert call(service, body=json.dumps(body).encode()) == (200, service.model.encode.return_value)
    service.model.encode.assert_called_once_with(body)


@pytest.mark.parametrize("kwargs,status", [
    ({"path": "/v1/encode?debug=1"}, 404), ({"method": "GET", "path": "/v1/encode"}, 404),
    ({"Origin": "http://localhost"}, 403), ({"Content-Type": "text/plain"}, 415),
    ({"Content-Length": "-1"}, 400), ({"Content-Length": "abc"}, 400),
    ({"Transfer-Encoding": "chunked"}, 400), ({"Content-Length": str(1024**2 + 1)}, 413),
    ({"body": b"{"}, 400), ({"body": b"\xff"}, 400), ({"body": b"null"}, 400),
    ({"body": b'{"a": 0, "a": 1}'}, 400),
])
def test_bad_http_never_reaches_model(service, kwargs, status):
    assert call(service, **kwargs)[0] == status
    service.model.encode.assert_not_called()


@pytest.mark.parametrize("exc,status", [
    (InvalidBatch, 400), (InvalidModel, 503), (TimeoutError, 503), (RuntimeError, 503),
])
def test_errors_have_no_original_text(service, exc, status, capsys):
    service.model.encode.side_effect = exc("private-data")
    code, response = call(service)
    assert code == status and "private-data" not in repr(response)
    assert "private-data" not in repr(capsys.readouterr())


def test_not_ready(service):
    service.model = None
    assert call(service, "GET", "/health/ready")[0] == 503
    assert call(service)[0] == 503


def test_queue_bounds_and_deadline():
    slots = Slots(capacity=1)
    with slots.acquire("passage", timeout=1):
        with pytest.raises(TimeoutError), slots.acquire("query", timeout=0):
            pytest.fail("Нельзя обойти занятый слот")
    with slots.acquire("query", timeout=1):
        pass
    with pytest.raises(TimeoutError), Slots(capacity=0).acquire("query", timeout=1):
        pytest.fail("Очередь должна отказать без ожидания")


def test_timeout_after_inference(service, monkeypatch):
    stamps = iter([1.0, 3.0])
    monkeypatch.setattr("intelligence.server.monotonic", lambda: next(stamps))
    assert call(service, body=b'{"kind":"query"}')[0] == 503


def test_refuse_thirteenth_pending_connection(service):
    for _ in range(12):
        assert service.connections.acquire(blocking=False)
    sock = Mock()
    service.process_request(sock, ("127.0.0.1", 1))
    sock.close.assert_called_once()
    service.model.encode.assert_not_called()


@pytest.mark.parametrize("failure", [False, True])
def test_main_keeps_unavailable_status_on_failure(monkeypatch, failure):
    from intelligence import server

    model = Mock()
    load = Mock(side_effect=InvalidModel if failure else None, return_value=model)
    monkeypatch.setattr(server.E5, "load", load)
    endpoint = Mock()
    with patch.object(server, "ModelServer") as make:
        make.return_value.__enter__.return_value = endpoint
        server.main()
        make.assert_called_once_with(("0.0.0.0", 8081), None if failure else model)
        endpoint.serve_forever.assert_called_once_with()
