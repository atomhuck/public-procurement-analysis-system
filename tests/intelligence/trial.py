"""Испытание переходов на одноразовой копии S. Допуск и владелец здесь имитируются."""
from hashlib import pbkdf2_hmac,sha256
from http.cookiejar import CookieJar
import json
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import time
from urllib.request import build_opener,HTTPCookieProcessor,ProxyHandler,Request
from uuid import uuid4,UUID

from intelligence.dataset import TOPICS,read,write
from tests.quality.assemble import assemble

ROOT=Path("data/qa30")
BASE="http://127.0.0.1:18302"
TRIAL=uuid4().hex
FOLDER=ROOT/"trials"/TRIAL


def sha(value):
    return sha256(value.encode()).hexdigest()


def step(action):
    subprocess.run(["pwsh","-NoProfile","-File","tests/intelligence/trial.ps1","-Trial",TRIAL,"-Step",action],check=True)


def sql(command):
    query=f"""begin;
    do $check$ begin
        if current_database()<>'qa30_trial_{TRIAL}' or
           (select identifier from demo_guard.trial) is distinct from '{TRIAL}' or
           (select name from demo_guard.marker) is distinct from 'synthetic-only'
        then raise exception 'expected disposable trial'; end if;
    end $check$;
    set local role eis_owner;
    {command}
    commit;"""
    return subprocess.check_output(["docker","exec","-i","procurement-qa30-db-1","psql","-XAtq",
        "-v","ON_ERROR_STOP=1","-U","postgres","-d","qa30_trial_"+TRIAL],input=query.encode()).decode().strip()


def stage(run,method,revision,execute=sql,*,profile="schemes"):
    from tests.intelligence.lifecycle import reference
    item=reference(run,method,profile)
    candidate,report,run_id,dataset=map(str,[uuid4(),uuid4(),uuid4(),uuid4()])
    centers=read(ROOT/"runs"/run/"trained/m4.json")["package"]["models"][profile]
    manifest=item.manifest
    release=UUID(manifest["release"])
    fingerprint=item.artifact_hash
    alpha=centers["alpha"] if method=="M4" else "null"
    bundle=""
    if method!="M4":
        experiment=ROOT/"experiments"/run
        best=read(experiment/"selection.json")["protocol"]["results"][profile][method]["best"]
        folder=experiment/profile/method/best
        meta=read(folder/"manifest.json")|dict(candidateId=candidate)
        target=ROOT/"qa30-models/registry"/candidate
        target.mkdir()
        shutil.copyfile(folder/"model.cbm",target/"model.cbm")
        write(target/"manifest.json",meta)
        checksum=sha256((target/"manifest.json").read_bytes()).hexdigest()
        bundle=f"""insert into model_bundle(candidate_id,method,profile,release_id,runtime,artifact_hash,schema_hash,
          encoder,rules_hash,dictionary_hash,preferences_hash,manifest_hash) values
          ('{candidate}','{method}','{profile}','{release}','catboost-1.2.8','{fingerprint}','{meta["schema"]}',
           '{manifest["encoder"]}','{sha("hybrid-1")}','{sha(manifest["dictionary"])}','{sha(manifest["preferences"])}','{checksum}');"""
    if method!="M5":
        bundle+=f"""insert into semantic.centroids values('{candidate}','{method}',
            '{json.dumps(centers["positive"])}','{json.dumps(centers["negative"])}',120,480);"""
    # Тестовая фикстура проверяет положительную ветвь на отдельной БД. Эти числа не являются замерами.
    formula=sha("fixture-only")
    baseline=dict(hash=formula,ndcg=.6,recall=.72)
    evidence=dict(C=dict(hash=fingerprint,ndcg=.65,recall=.70),A=baseline,M3=baseline,
                  independent=True,complete=True,parity=True,revision=revision,positive=30,negative=30,
                  customers=3,groups=list(range(5)),performance=dict(positions=100000,attempts=20,withinTwoSeconds=19),
                  fixture=True)
    data=json.dumps(evidence)
    protocol=sha(candidate)
    execute(f"""
        insert into learning_dataset(id,digest,cutoff,origin,manifest)
        values('{dataset}','{protocol}',now(),'expert',
          '{{"corpus":1,"labels":1,"instructions":1,"queries":1,"split":1,"fixture":true}}');
        insert into model_candidate(id,profile,method,release_id,dataset_id,artifact_hash,manifest,alpha)
        values('{candidate}','{profile}','{method}','{release}','{dataset}','{fingerprint}','{{"fixture":true}}',{alpha});
        {bundle}
        insert into model_run(id,profile,dataset_id,method,revision,author,command_key,command_hash,stage)
        values('{run_id}','{profile}','{dataset}','{method}',{revision},'owner',gen_random_uuid(),'{protocol}','finished');
        insert into model_nomination(run_id,profile,dataset_id,candidate_id,active_hash,formula_hash,protocol_hash,revision,settings)
        values('{run_id}','{profile}','{dataset}','{candidate}','{formula}','{formula}','{protocol}',{revision},'{{}}');
        insert into experiment_report(id,candidate_id,digest,approved,details) values
        ('{report}','{candidate}',encode(sha256(convert_to('{data}'::jsonb::text,'UTF8')),'hex'),true,'{{"fixture":true}}');
        insert into model_decision(report_id,candidate_id,origin,evidence,result)
        values('{report}','{candidate}','expert','{data}','ready');
        update model_candidate set state='evaluated' where id='{candidate}';
        update model_candidate set state='ready' where id='{candidate}';
        """)
    return candidate,report


def start(secret):
    step("start")
    return session(secret,BASE)


def session(secret,base):
    client=build_opener(ProxyHandler({}),HTTPCookieProcessor(CookieJar()))
    for _ in range(60):
        try:
            if json.load(client.open(base+"/actuator/health",timeout=2))["status"]=="UP":
                break
        except OSError:
            pass
        time.sleep(1)
    else:
        raise TimeoutError("Не готова копия")
    def call(path,body=None,revision=0):
        data=None
        headers={}
        if body is not None:
            data=json.dumps(body).encode()
            headers={"X-CSRF-Token":call("/csrf")["token"],"Origin":base,"Content-Type":"application/json",
                     "If-Match":str(revision),"Idempotency-Key":str(uuid4())}
        with client.open(Request(base+"/api/v1"+path,data=data,headers=headers),timeout=10) as response:
            return json.load(response)
    call("/models/owner-session",dict(secret=secret))
    return call


def switch(call,revision,action,candidate=None,report=None,*,profile="schemes"):
    if profile not in TOPICS:
        raise ValueError("Неизвестный профиль")
    url=f"/models/profiles/{profile}/"
    req=dict(action=action,candidateId=candidate,reportId=report)
    intent=call(url+"intents",req,revision)
    result=call(url+"confirm",{k:intent[k] for k in ("intentId","permission")},revision)
    if result["revision"]!=revision+1 or result["candidateId"]!=candidate:
        raise ValueError("Не подтверждён переход")
    return revision+1


def canonical_scores(run, candidate):
    """На копии S сверяем H1 до экранного округления. Запрос не читает оценки эксперта."""
    from decimal import Decimal
    from tests.intelligence.lifecycle import reference

    ref = reference(run, "M4")
    # В учебном профиле «Схемы» применимы все четыре сигнала.
    inputs = [dict(k=k, **{t: float(row[t]) for t in "sldo"}) for k, row in ref.rows.items()]
    payload = json.dumps(inputs, allow_nan=False).encode().hex()
    result = sql(f"""
        with x as (
          select * from jsonb_to_recordset(convert_from(decode('{payload}','hex'),'utf8')::jsonb)
            as t(k text, s double precision, l numeric, d numeric, o numeric)
        ), y as (
          select x.*, m.alpha,
            greatest(0,least(1,0.5+((e.embedding <=> c.negative)-(e.embedding <=> c.positive))/4))::numeric as f
          from x join position p on concat_ws(':','44','61',p.plan_number,p.version,p.ikz)=x.k
          join semantic.embedding e on e.position_id=p.id and e.release_id='{UUID(ref.manifest["release"])}'
          join model_candidate m on m.id='{UUID(candidate)}' and m.release_id=e.release_id
            and m.state='active' and m.method='M4' and m.profile='schemes'
          join semantic.centroids c on c.candidate_id=m.id
        )
        select k,round(100*(45*s::numeric+20*l+15*d+10*o)/90*(1-alpha)+100*alpha*f,6) from y;
        """)
    values = dict(line.split("|") for line in result.splitlines())
    if values.keys() != ref.rows.keys() or len(result.splitlines()) != len(ref.rows):
        raise ValueError("Неполная сверка M4")
    errors = [abs(Decimal(score)-Decimal(str(ref.scores[k]))) for k, score in values.items()]
    return dict(canonicalCount=len(errors), differentCanonicalScores=sum(e != 0 for e in errors),
                maxCanonicalError=str(max(errors)))


def trial(runs):
    sys.path.insert(0,str(Path(__file__).parent.resolve()))
    from tests.intelligence.lifecycle import verify_catalog,ParityError
    secret=secrets.token_urlsafe(32)
    salt=secrets.token_bytes(16)
    (FOLDER/"owner").mkdir(parents=True)
    (FOLDER/"owner/verifier").write_text(salt.hex()+":"+pbkdf2_hmac("sha256",secret.encode(),salt,600000).hex())
    assemble(Path("."),FOLDER/"trial.jar")
    print("trial",TRIAL,flush=True)
    step("create")
    running=False
    try:
        sql("""insert into subscription(name,revision,state,cutoff,conditions,event_types,notify_during_initial_load)
             values ('QA',1,'active',0,'{"profile":"schemes"}','["FIRST_SEEN"]',true);""")
        failures=[]
        before=sql("select md5(coalesce(jsonb_agg(s)::text,'')) from subscription s;")
        revision=0
        step("start")
        running=True
        call=session(secret,BASE)
        query=dict(mode="hybrid",profile="schemes",query="Актуализация схемы теплоснабжения",filters={})
        original=call("/search",query)
        def order(result):
            return [r["key"] for r in result["items"]]
        for method,run in zip(("M4","M5","M6"),runs,strict=True):
            candidate,report=stage(run,method,revision)
            url="/models/profiles/schemes/"
            attempt=call(url+"intents",dict(action="activate",candidateId=candidate,reportId=report),revision)
            call(url+"cancel",dict(intentId=attempt["intentId"]),revision)
            if call("/models/profiles/schemes")["profiles"][0]["revision"]!=revision:
                raise ValueError("Отмена изменила профиль")
            revision=switch(call,revision,"activate",candidate,report)
            active=call("/search",query)
            if active["effectiveMode"]!=method or order(original)==order(active):
                raise ValueError("Не изменился порядок первой страницы "+method)
            print(method,"active in test copy",flush=True)
            try:
                checks=verify_catalog(lambda body:call("/search",body),run,method,candidate,revision)
            except ParityError as e:
                checks=e.report
                failures.append(method)
            if method == "M4":
                checks.update(canonical_scores(run, candidate))
                if checks["differentCanonicalScores"]:
                    failures.append("M4 (точный балл)")
            write(FOLDER/(method+".json"),checks)
            print(method,checks["sameOrder"],checks.get("sameFeatures"),flush=True)
            revision=switch(call,revision,"disable")
            if order(call("/search",query))!=order(original):
                raise ValueError("Не восстановлена формула")
            revision=switch(call,revision,"rollback",candidate,report)
            if method=="M6":
                step("stop")
                running=False
                step("start")
                running=True
                call=session(secret,BASE)
                if call("/models/profiles/schemes")["profiles"][0]["candidateId"]!=candidate:
                    raise ValueError("Потерян указатель")
            if order(call("/search",query))!=order(active):
                raise ValueError("Не восстановлен порядок после отката")
            if method=="M6":
                # Повреждаем только свежую тестовую копию артефакта с собственным UUID.
                artifact=ROOT/"qa30-models/registry"/candidate/"model.cbm"
                if artifact.is_symlink() or artifact.parent.is_symlink():
                    raise ValueError("Подмена пути")
                saved=artifact.read_bytes()
                if sha256(saved).hexdigest()!=checks["artifactHash"]:
                    raise ValueError("Подмена версии")
                try:
                    artifact.write_bytes(b"synthetic-damage")
                    fallback=call("/search",query)
                    if fallback["effectiveMode"]!="M3" or not fallback["fallbackReason"] or order(fallback)!=order(original):
                        raise ValueError("Неполный резервный ответ")
                    for _ in range(75):
                        if sql(f"select state from model_candidate where id='{candidate}';")=="blocked":
                            break
                        time.sleep(1)
                    else:
                        raise ValueError("Нет блокировки")
                finally:
                    artifact.write_bytes(saved)
                revision+=1
                if call("/models/profiles/schemes")["profiles"][0]["candidateId"] is not None:
                    raise ValueError("Самовключение после восстановления")
                print("full fallback and automatic block OK",flush=True)
            else:
                revision=switch(call,revision,"disable")
        after=sql("select md5(coalesce(jsonb_agg(s)::text,'')) from subscription s;")
        if after!=before or revision!=12:
            raise ValueError("Изменены подписки или ревизии")
        write(FOLDER/"events.json",call("/models/profiles/schemes/history"))
        if len(call("/models/profiles/schemes/history"))!=revision:
            raise ValueError("Пропуск события")
        print("12 transitions, restart and subscriptions OK",flush=True)
        if failures:
            raise ValueError("Нет допуска, порядок или признаки расходятся: "+", ".join(failures))
    finally:
        if running:
            step("stop")
        step("discard")


if __name__=="__main__":
    runs=[UUID(value).hex for value in sys.argv[1:]]
    if len(runs) not in (1,3):
        raise ValueError("Укажите общий опыт или три идентификатора для M4, M5, M6")
    trial(runs*3 if len(runs)==1 else runs)
