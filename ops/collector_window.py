"""Однократная замена только schedule в свободном окне 01:55–02:00 МСК."""
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from pathlib import Path
import argparse
import json
import subprocess
import time

MSK = timezone(timedelta(hours=3))
PROJECT = "procurement-live"
SCHEDULE = PROJECT + "-schedule-1"
DB = PROJECT + "-db-1"
TAG = PROJECT + "-collector"
COMPOSE = ["compose", "--env-file", "data/live.env", "-p", PROJECT, "-f", "compose.yaml",
           "-f", "data/live.yaml", "--profile", "schedule"]
DOCKER = "docker"

# Держим блокировку в отдельном сеансе БД на всё время переключения.
# Новый live-start.py ждёт её освобождения перед запуском расписания.
IDLE = """
select case when pg_try_advisory_lock(610044)
 and not exists(select from import_run where status='running')
 and not exists(select from schedule_run where status='running')
 and not exists(select from intake_state where status in ('pending','retry'))
 and exists(select from schedule_run where job='eis' and run_id={run}
     and local_day=(now() at time zone 'Europe/Moscow')::date-1
     and status in ('ok','error','partial'))
 and exists(select from import_run where id={run} and finished is not null)
 then 'idle' else 'busy' end;
"""


def now():
    return datetime.now(MSK)


def log(message):
    with Path("data/opt/update.log").open("a", encoding="utf-8") as out:
        print(now().isoformat(), message, file=out)
    print(message, flush=True)


def docker(*args):
    return subprocess.run([DOCKER, *args], capture_output=True, text=True, encoding="utf-8",
                          errors="replace", timeout=40, check=True).stdout.strip()


def container(name):
    info = json.loads(docker("inspect", name))[0]
    if not info["State"]["Running"] or info["Config"]["Labels"]["com.docker.compose.project"] != PROJECT:
        raise RuntimeError("Unexpected service state")
    return info


def verify(config):
    service = container(SCHEDULE)
    if service["Id"] != config["schedule"] or container(DB)["Id"] != config["db"]:
        raise RuntimeError("Project changed")
    if service["Image"] != config["previous"] or "MONITOR_TIME=02:00" not in service["Config"]["Env"]:
        raise RuntimeError("Unexpected version or schedule")
    if docker("image", "inspect", TAG, "--format", "{{.Id}}") != config["previous"]:
        raise RuntimeError("Tag changed")
    docker("image", "inspect", config["candidate"], "--format", "{{.Id}}")
    docker(*COMPOSE, "config", "--quiet")


@contextmanager
def idle(run):
    with subprocess.Popen([DOCKER, "exec", "-i", DB, "psql", "-XqAt", "-v", "ON_ERROR_STOP=1",
                           "-U", "postgres", "-d", "procurement"], stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE, text=True, encoding="utf-8") as guard:
        try:
            guard.stdin.write(IDLE.format(run=int(run)))
            guard.stdin.flush()
            yield guard.stdout.readline().strip() == "idle" and guard.poll() is None
        finally:
            guard.stdin.close()


def deploy(image):
    docker("tag", image, TAG)
    docker(*COMPOSE, "up", "-d", "--no-build", "--no-deps", "--pull", "never", "--wait", "schedule")
    time.sleep(3)
    current = container(SCHEDULE)
    if current["Image"] != image or current["RestartCount"]:
        raise RuntimeError("Deployment check failed")


def switch(config, start):
    # Резервируем последние 100 секунд под запуск контейнера и возможный возврат.
    cutoff = start + timedelta(seconds=200)
    if not start <= now() < cutoff:
        log("Skipped outside the requested window")
        return False
    verify(config)
    while now() < cutoff:
        with idle(config["run"]) as available:
            if available:
                verify(config)
                if not start <= now() < cutoff:
                    break
                log("Idle. Updating schedule only")
                try:
                    deploy(config["candidate"])
                except Exception:
                    log("Failed. Restoring previous image")
                    deploy(config["previous"])
                    raise
                log("Image verified. Releasing scheduler lock")
                return True
        time.sleep(5)
    log("Busy. No change")
    return False


def main():
    global DOCKER
    parser = argparse.ArgumentParser()
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    config = json.loads(Path("data/opt/update.json").read_text(encoding="utf-8-sig"))
    DOCKER = config["docker"]
    if not args.apply:
        verify(config)
        with idle(config["run"]) as available:
            log("Preflight only. Idle=" + str(available))
        return 0
    start = datetime.fromisoformat(config["start"])
    if (start.hour, start.minute, start.second) != (1, 55, 0) or start.utcoffset() != timedelta(hours=3):
        raise ValueError("Unexpected window")
    return 0 if switch(config, start) else 2


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        log("Stopped: " + type(exc).__name__)
        raise
