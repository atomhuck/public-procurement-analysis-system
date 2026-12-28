"""Ограниченное продолжение discover после тайм-аута штатной проверки ЕИС."""
import os
import time
from datetime import timedelta

import psycopg

from . import cli, schedule
from .pacing import window

TIMEOUT = "Штатная проверка не завершилась"
DELAYS = (15, 60, 180)

# Локальная сверка mode=file не обращается к ЕИС и не меняет причину сетевой паузы.
# Счётчик привязан к моменту последнего сбоя. Простое ожидание и перезапуск
# службы не дают новых попыток, если лимит уже исчерпан.
CANDIDATE = """
    select r.id,r.years,s.blocked_at,r.finished,clock_timestamp(),
           (select count(*) from import_run f
            where f.id >= %s and f.mode='discover' and f.status='error' and f.note=r.note
              and f.finished between r.finished-interval '24 hours' and r.finished)
    from source_state s cross join import_run r
    where s.name='eis' and s.blocked and s.next_allowed<=now()
      and r.id=(select max(id) from import_run where mode not in ('file','quarantine')) and r.id >= %s
      and r.mode='discover' and r.status='error' and r.note=%s
      and s.blocked_at between r.started and r.finished
      -- Старые сборки записывали такой же текст при быстром падении браузера.
      and (select max(started) from request_log where run_id=r.id)
            <= s.blocked_at-interval '90 seconds'
      and not exists(select from import_run where status='running')
      and not exists(select from intake_state where status in ('pending','retry'))
"""


def options(env, row):
    """Отложить попытку приоритетнее, чем занять окно ежедневного сбора."""
    failed, years, _, finished, now, count = row
    if not 1 <= count <= len(DELAYS) or now < finished + timedelta(minutes=DELAYS[count-1]):
        return None
    args = schedule.config(env)
    selected = [s.strip() for s in (years or "").split(",")]
    if not selected or len(set(selected)) != len(selected) or not set(selected) <= set(map(str, args.years)):
        return None
    local = now.astimezone(args.zone)
    hour, minute = map(int, args.at.split(":"))
    slot = local.replace(hour=hour, minute=minute, second=0, microsecond=0)
    if local >= slot:
        if local < slot + timedelta(minutes=5):
            return None
        slot += timedelta(days=1)
    if slot - local <= timedelta(minutes=10):
        return None
    args.deadline = (slot - timedelta(minutes=5)).timestamp()
    args.years = list(map(int, selected))
    args.recovering = failed
    return args


def tick(db, env):
    """Вызов со своей сессией autocommit. Общий замок удерживается до её закрытия."""
    if env.get("PILOT_OFFLINE") == "1":
        return
    first = int(env["RECOVERY_FIRST_RUN"])
    if first < 1:
        raise ValueError("Нужен начальный номер запуска")
    if not db.execute("select pg_try_advisory_lock(610044)").fetchone()[0]:
        return
    row = db.execute(CANDIDATE, (first, first, TIMEOUT)).fetchone()
    if not row:
        return
    args = options(env, row)
    if args:
        args.blocked_at = row[2]
        print(f"Продолжение № {row[0]}, попытка {row[5]}", flush=True)
        with window(args.deadline):
            return cli.execute(db, args)


def main():
    while True:
        try:
            with psycopg.connect(autocommit=True, connect_timeout=5) as db:
                tick(db, os.environ)
        except psycopg.Error as error:
            print("Ошибка проверки состояния:", type(error).__name__, flush=True)
        time.sleep(60)


if __name__ == "__main__":
    main()
