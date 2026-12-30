"""Явный автономный прогон только из командной строки на S. Без изменения указателей."""
from pathlib import Path
import json
import subprocess
from uuid import uuid4


def pointers():
    return subprocess.check_output([
        "docker","exec","procurement-qa30-db-1","psql","-XAtq","-U","postgres","-d","procurement_qa30",
        "-c","select profile,revision,candidate_id from model_activation order by profile"
    ])


def verify():
    run = uuid4().hex
    root = Path("data/qa30/runs")/run

    def qa(action, *args):
        return subprocess.check_output(["pwsh","-NoProfile","-File","ops/qa30.ps1","-Action",action,
                                        "-RunId",run,*args])

    before = pointers()
    qa("export")
    qa("train")
    models = json.loads((root/"trained/m4.json").read_text(encoding="utf8"))["package"]["models"]
    if len(models) != 5 or any(m["state"] != "draft" or m["counts"] != [120,480] for m in models.values()):
        raise ValueError("Ожидались пять учебных вариантов")
    for action in ("promote","rollback"):
        result = qa(action,"-Profile","schemes","-DryRun")
        if b"dry-run: denied" not in result:
            raise ValueError("Для технического опыта нет экспертного допуска")
    if pointers() != before:
        raise ValueError("Указатели изменились")
    print(run, {k: m["alpha"] for k,m in models.items()})


if __name__ == "__main__":
    verify()
