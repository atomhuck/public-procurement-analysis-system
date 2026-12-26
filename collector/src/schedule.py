"""Одна попытка в локальные сутки. Занятое окно не ставится в очередь."""
from argparse import Namespace
from datetime import datetime, timedelta
import os
import re
import time
from zoneinfo import ZoneInfo
import psycopg


def config(env):
    years = env.get("MONITOR_YEARS", "2027").split(",")
    at = env.get("MONITOR_TIME", "02:00")
    if (env.get("MONITOR_REGION", "61") != "61" or len(set(years)) != len(years)
            or not all(re.fullmatch("[1-9][0-9]{3}", y) for y in years)
            or not re.fullmatch("([01][0-9]|2[0-3]):[0-5][0-9]", at)):
        raise ValueError("Проверьте годы, время и регион расписания")
    return Namespace(mode="discover", years=list(map(int, years)), region="61", max_pages=None,
                     max_plans=None, max_new=None, at=at, zone=ZoneInfo(env.get("MONITOR_ZONE", "Europe/Moscow")))


def tick(db, args, now, run):
    if now.strftime("%H:%M") < args.at:
        return
    day = now.date()
    # После аварии владелец сессионной блокировки исчезает. Завершённый
    # суточный слот никогда не запускаем повторно. execute берёт ту же блокировку.
    if not db.execute("select pg_try_advisory_lock(610044)").fetchone()[0]:
        return
    if not db.execute("""insert into schedule_run(local_day,status) values (%s,'running')
                       on conflict(job,local_day) do update set started=now(),run_id=null
                         where schedule_run.status='running'""", (day,)).rowcount:
        return
    args.day = day
    # Оставляем время завершить текущую форму до следующего суточного окна.
    hour, minute = map(int, args.at.split(":"))
    args.deadline = (now.replace(hour=hour, minute=minute, second=0, microsecond=0)
                     + timedelta(days=1, minutes=-5)).timestamp()
    code = run(db, args)
    status = {0:"ok", 1:"partial", 2:"error", 3:"skipped"}[code]
    db.execute("update schedule_run set status=%s where job='eis' and local_day=%s", (status, day))


def loop(run):
    args = config(os.environ)
    while True:
        try:
            # Завершение сессии гарантированно снимает общую блокировку сборщика.
            with psycopg.connect(autocommit=True) as db:
                tick(db, args, datetime.now(args.zone), run)
        except psycopg.Error as error:
            print("Ошибка расписания", type(error).__name__)
        time.sleep(30)
