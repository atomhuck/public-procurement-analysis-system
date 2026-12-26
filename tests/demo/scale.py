"""Синтетический стенд чтения. Никогда не подключается к пользовательской БД по сети."""
import json
from pathlib import Path
import subprocess

HOST = "procurement-qa21-db-1"


def verify(host, database, marker, empty, available):
    """Проверка имени контейнера, тестовой метки, состояния тома и блокировки."""
    if (host, database, marker, empty, available) != (
            HOST, "procurement_demo", "synthetic-only", True, True):
        raise ValueError("Нужен новый свободный том procurement-qa21 с учебной меткой")


def main():
    """Повторяем проверки в транзакции под блокировкой для защиты от гонки при заполнении."""
    labels = json.loads(subprocess.check_output(
        ["docker", "inspect", "--format", "{{json .Config.Labels}}", HOST]))
    if (labels.get("com.docker.compose.project"), labels.get("com.docker.compose.service")) != (
            "procurement-qa21", "db"):
        raise ValueError("Проверьте проект и службу")
    cmd = ["docker", "exec", "-i", HOST, "psql", "-XAt", "-v", "ON_ERROR_STOP=1",
           "-U", "postgres", "-d", "procurement_demo"]
    result = subprocess.check_output(cmd, input=b"""select current_database(),name,
        not exists(select from plan) and not exists(select from import_run),
        pg_try_advisory_lock(610044) from demo_guard.marker;""").decode().strip()
    db, marker, empty, free = result.split("|")
    verify(HOST, db, marker, empty == "t", free == "t")
    subprocess.run(cmd, input=Path(__file__).with_suffix(".sql").read_bytes(), check=True)


if __name__ == "__main__":
    main()
