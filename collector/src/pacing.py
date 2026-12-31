"""Единая очередь целевых запросов. Соединение работает с autocommit=True."""
from contextlib import contextmanager
from contextvars import ContextVar
import os
from pathlib import Path
import time
from collections.abc import Callable


class WindowClosed(RuntimeError):
    """Следующий слот не помещается в суточное окно."""


deadline = ContextVar("deadline", default=None)


@contextmanager
def window(end):
    token = deadline.set(end)
    try:
        yield
    finally:
        deadline.reset(token)


def wait_for(seconds, sleep):
    if deadline.get() is not None and time.time() + seconds >= deadline.get():
        raise WindowClosed()
    if seconds:
        sleep(seconds)


class ServicePage(TimeoutError):
    """Служебная страница вместо данных. Учитываем задержку без повторной навигации."""


class Blocked(RuntimeError):
    """ЕИС ограничила доступ. Запрещены автоматические повторы."""


MIN_SECONDS = 60  # Crawl-delay для User-agent * в robots.txt ЕИС
MAX_SECONDS = 900


def interval():
    """Перечитываем локальную настройку на каждом слоте, в том числе после ожидания."""
    path = Path(os.environ.get("SNAPSHOTS", "/snapshots")) / ".eis-interval"
    try:
        value = int(path.read_text(encoding="utf-8-sig").strip())
        return min(MAX_SECONDS, max(MIN_SECONDS, value))
    except FileNotFoundError:
        return MIN_SECONDS
    except (OSError, ValueError):
        return MAX_SECONDS


class Feedback:
    """Замедление по ответам текущей сессии. Пауза следующего слота хранится в БД."""
    def __init__(self):
        self.penalty = 0

    def observe(self, status, seconds):
        if status >= 500 or seconds >= 30:
            self.penalty = min(MAX_SECONDS, max(self.penalty, interval()) * 2)
        elif status == 200:
            self.penalty = max(0, self.penalty - 30)
        return max(interval(), self.penalty)


feedback = Feedback()


def reserve(db, run: int, purpose: str, sleep=time.sleep) -> None:
    """Резервируем слот до навигации. Откат импорта не сбрасывает интервал."""
    while True:
        gap = max(interval(), feedback.penalty)
        with db.transaction():
            delay, = db.execute("""
                select greatest(0,extract(epoch from greatest(next_allowed,
                    (select max(started) from request_log) + %s * interval '1 second')
                    -clock_timestamp()))
                from source_state where name='eis' for update
            """, (gap,)).fetchone()
            if delay <= 0:
                wait_for(0, sleep)
                db.execute("""
                    with slot as (
                        update source_state set next_allowed=clock_timestamp()+%s * interval '1 second'
                        where name='eis' returning next_allowed-%s * interval '1 second' as ts
                    ) insert into request_log(run_id,started,purpose) select %s,ts,%s from slot
                """, (gap, gap, run, purpose))
                return
        wait_for(float(delay), sleep)


def fetch(gate: Callable, load: Callable, sleep=time.sleep, observe=None) -> str:
    for attempt in range(3):
        gate()
        start = time.monotonic()
        try:
            status, body, retry = load()
        except TimeoutError as error:
            if observe:
                observe(504, time.monotonic() - start)
            if isinstance(error, ServicePage) or attempt == 2:
                raise
            status, retry = 503, 0
        else:
            if observe:
                observe(status, time.monotonic() - start)
        if status == 200:
            return body
        if status in (403, 429):
            raise Blocked(f"ЕИС ограничила доступ ({status})")
        if status < 500 or attempt == 2:
            raise ValueError(f"Ошибка ЕИС HTTP {status}")
        wait_for(max(MIN_SECONDS * (attempt + 1), retry), sleep)
    raise RuntimeError("Попытки исчерпаны")
