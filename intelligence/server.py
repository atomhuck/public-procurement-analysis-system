"""Закрытый интерфейс E5. Слушатель доступен только на внутренней сети приложения."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
from threading import BoundedSemaphore, Condition
from time import monotonic

from .encoder import E5, InvalidBatch, MANIFEST


class Slots:
    """Один вывод на CPU. Ожидающие запросы обходят новые пачки индексатора."""

    def __init__(self, capacity: int):
        self.capacity = capacity
        self.condition = Condition()
        self.pending = self.queries = 0
        self.busy = False

    @contextmanager
    def acquire(self, kind: str, timeout: float):
        """Срок ожидания в секундах. Снятие заявки будит оставшиеся пачки."""
        interactive = kind == "query"
        with self.condition:
            if self.pending >= self.capacity:
                raise TimeoutError
            self.pending += 1
            self.queries += interactive
            try:
                if not self.condition.wait_for(
                    lambda: not self.busy and (interactive or not self.queries), timeout
                ):
                    raise TimeoutError
                self.busy = True
            finally:
                self.pending -= 1
                self.queries -= interactive
                self.condition.notify_all()
        try:
            yield
        finally:
            with self.condition:
                self.busy = False
                self.condition.notify_all()


def _unique(pairs):
    """Два одноимённых поля в JSON сделали бы выбор версии неоднозначным."""
    result = dict(pairs)
    if len(result) != len(pairs):
        raise InvalidBatch
    return result


class _Handler(BaseHTTPRequestHandler):
    timeout = 4

    def log_message(self, *args):
        # Даже путь ошибочного запроса может содержать текст, переданный по ошибке.
        pass

    def _send(self, status: int, data):
        body = json.dumps(data, allow_nan=False, separators=(",", ":")).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _reject(self, status: int):
        self._send(status, {"code": "model_unavailable" if status == 503 else "invalid_request"})

    def do_GET(self):
        if self.path != "/health/ready":
            return self._reject(404)
        if self.server.model is None:
            return self._reject(503)
        self._send(200, MANIFEST)

    def do_POST(self):
        if self.path != "/v1/encode":
            return self._reject(404)
        if "Origin" in self.headers or "Sec-Fetch-Site" in self.headers:
            return self._reject(403)
        if self.headers.get_content_type() != "application/json":
            return self._reject(415)
        lengths = self.headers.get_all("Content-Length", [])
        if "Transfer-Encoding" in self.headers or len(lengths) != 1 or not lengths[0].isdecimal():
            return self._reject(400)
        if len(lengths[0]) > 7 or int(lengths[0]) > 1024**2:
            return self._reject(413)
        if self.server.model is None:
            return self._reject(503)
        try:
            body = self.rfile.read(int(lengths[0]))
            request = json.loads(body.decode("utf8"), object_pairs_hook=_unique)
            if not isinstance(request, dict) or len(body) != int(lengths[0]):
                raise InvalidBatch
        except (ValueError, RecursionError):
            return self._reject(400)

        kind = request.get("kind")
        timeout = 1.2 if kind == "query" else 30
        deadline = monotonic() + timeout
        try:
            with self.server.slots.acquire(kind, timeout):
                result = self.server.model.encode(request)
            if monotonic() > deadline:
                raise TimeoutError
        except InvalidBatch:
            return self._reject(400)
        except Exception:
            # ONNX Runtime может вернуть исключение с путём к модели. Клиенту и
            # журналу достаточно отказа всей пачки без деталей и входных данных.
            return self._reject(503)
        self._send(200, result)


class ModelServer(ThreadingHTTPServer):
    """Ограничиваем также число соединений до чтения тел запросов в память."""

    def __init__(self, address: tuple[str, int], model: E5 | None):
        self.model = model
        self.slots = Slots(capacity=8)
        self.connections = BoundedSemaphore(12)
        super().__init__(address, _Handler)

    def process_request(self, request, client_address):
        if not self.connections.acquire(blocking=False):
            self.shutdown_request(request)
            return
        super().process_request(request, client_address)

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.connections.release()


def main():
    """Проба готовности становится успешной только после реального вывода."""
    try:
        model = E5.load(Path(os.environ.get("E5_DIR", "/models")))
    except Exception:
        model = None
    with ModelServer(("0.0.0.0", 8081), model) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()
