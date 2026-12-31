"""Полный браузерный замер на размеченной копии L, без передачи права её владельца."""
import argparse
from hashlib import pbkdf2_hmac
import os
from pathlib import Path
import secrets
import subprocess
import sys
from uuid import UUID,uuid4

from intelligence.dataset import TOPICS
from tests.intelligence import load,trial
from tests.quality.assemble import assemble


def browser(folder, method, candidate, profile="schemes"):
    """M1 измеряет также журнал J. Устаревшие флаги сокращённого прогона исключаем."""
    env = dict(os.environ, PILOT_PORT="18303", QA_METHOD=method, QA_CANDIDATE=candidate, QA_PROFILE=profile)
    for key in ("QA_CATALOG", "QA_JOURNAL", "QA_BASE"):
        env.pop(key, None)
    title = "Измерения L и J" if method == "M1" else "Полная выдача"
    with (folder/(method+".log")).open("xb") as log:
        return subprocess.run(["node", "node_modules/@playwright/test/cli.js", "test",
                               "tests/performance30.spec.ts", "-g", title, "--workers=1",
                               "--output="+str(folder/method)], cwd=load.ROOT/"frontend",
                              stdout=log, stderr=subprocess.STDOUT, env=env).returncode


def timing(identifier,run,methods,*,profile="schemes"):
    if profile not in TOPICS:
        raise ValueError("Неизвестный профиль")
    db=load.database(identifier)
    if load.status(identifier)["indexed"]!=100000:
        raise ValueError("Нет готового индекса L")
    sys.path.insert(0,str(Path(__file__).parent.resolve()))
    folder=load.STORE/"load"/identifier/uuid4().hex
    folder.mkdir()
    secret=secrets.token_urlsafe(32)
    salt=secrets.token_bytes(16)
    (folder/"owner").mkdir()
    (folder/"owner/verifier").write_text(salt.hex()+":"+pbkdf2_hmac("sha256",secret.encode(),salt,600000).hex())
    assemble(load.ROOT,folder/"load.jar")
    name="procurement-qa30-load-"+identifier
    load.project(f"""$dir="$store/load/{identifier}/{folder.name}"; Invoke-QaCompose qa30 @(
        'run','--rm','--detach','--no-deps','--name','{name}','-p','127.0.0.1:18303:8080',
        '-e','DB_URL=jdbc:postgresql://db:5432/{db}','-e','MODEL_OWNER_FILE=/trial/verifier',
        '-e','MODEL_JOBS=','-v',"$dir/owner:/trial:ro",'-v',"$dir/load.jar:/app.jar:ro",'app')""")
    failed=[]
    try:
        base="http://127.0.0.1:18303"
        for method in methods:
            call=trial.session(secret,base)
            state=call(f"/models/profiles/{profile}")["profiles"][0]
            if state["profile"] != profile:
                raise ValueError("Ответ по другому направлению")
            if state["candidateId"] is not None:
                raise ValueError("Перед испытанием нужна M3")
            revision=state["revision"]
            candidate=""
            if method in ("M4","M5","M6"):
                candidate,report=trial.stage(run,method,revision,lambda sql:load.trial(identifier,sql),profile=profile)
                revision=trial.switch(call,revision,"activate",candidate,report,profile=profile)
            print(method,profile,folder,flush=True)
            try:
                if browser(folder, method, candidate, profile):
                    failed.append(method)
            finally:
                if candidate:
                    trial.switch(trial.session(secret,base),revision,"disable",profile=profile)
    finally:
        if load.run(["docker","inspect",name,"--format",'{{index .Config.Labels "com.docker.compose.project"}}'])=="procurement-qa30":
            load.run(["docker","stop",name])
    if failed:
        raise ValueError("Не пройдены замеры "+", ".join(failed))


if __name__=="__main__":
    available = ["M1", "M2", "M3", "M4", "M5", "M6"]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("identifier", type=UUID)
    parser.add_argument("run", type=UUID)
    parser.add_argument("methods", nargs="*")
    parser.add_argument("--profile", choices=sorted(TOPICS), default="schemes")
    args = parser.parse_args()
    methods = args.methods or available
    if not set(methods) <= set(available) or len(methods) != len(set(methods)):
        raise ValueError("Метод")
    timing(args.identifier.hex,args.run.hex,methods,profile=args.profile)
