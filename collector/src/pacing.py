"""Единая очередь целевых запросов. Соединение работает с autocommit=True."""
import time
from collections.abc import Callable


class Blocked(RuntimeError):
    """ЕИС ограничила доступ. Запрещены автоматические повторы."""


def reserve(db, run: int, purpose: str, sleep=time.sleep) -> None:
    """Резервируем слот до навигации. Откат импорта не сбрасывает интервал."""
    while True:
        with db.transaction():
            delay, = db.execute("""
                select greatest(0,extract(epoch from next_allowed-clock_timestamp()))
                from source_state where name='eis' for update
            """).fetchone()
            if delay <= 0:
                db.execute("""
                    with slot as (
                        update source_state set next_allowed=clock_timestamp()+interval '60 seconds'
                        where name='eis' returning next_allowed-interval '60 seconds' as ts
                    ) insert into request_log(run_id,started,purpose) select %s,ts,%s from slot
                """, (run, purpose))
                return
        sleep(float(delay))


def fetch(gate: Callable, load: Callable, sleep=time.sleep) -> str:
    for attempt in range(3):
        gate()
        try:
            status, body, retry = load()
        except TimeoutError:
            if attempt == 2:
                raise
            status, retry = 503, 0
        if status == 200:
            return body
        if status in (403, 429):
            raise Blocked(f"ЕИС ограничила доступ ({status})")
        if status < 500 or attempt == 2:
            raise ValueError(f"Ошибка ЕИС HTTP {status}")
        sleep(max(60 * (attempt + 1), retry))
    raise RuntimeError("Попытки исчерпаны")
