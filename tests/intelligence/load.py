"""Подготовить L/J из уже запущенных учебных БД, без запуска приложения и сборщика.

data/qa30/ml/Scripts/python.exe -B tests/intelligence/load.py prepare <32 hex>
Этап index продолжает прерванное заполнение той же копии. Этап explain снимает
планы отдельно от прогона браузера. Артефакты остаются под data/qa30/load/<id>/.
"""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from time import perf_counter
from uuid import UUID, uuid4


ROOT = Path(__file__).resolve().parents[2]
STORE = ROOT/"data/qa30"
BASE, QA = "procurement-base30-db-1", "procurement-qa30-db-1"
SOURCE, SAMPLE = "procurement_base30", "procurement_qa30"
ELIGIBLE = """
    from public.position p join public.plan a on a.number=p.plan_number and a.current_version=p.version
    join public.plan_version v on v.plan_number=p.plan_number and v.version=p.version
    where a.law='44' and v.region='61' and not a.stale and p.kind='ordinary' and p.cancelled is not true
"""
HASH = """encode(sha256(convert_to(btrim(regexp_replace(normalize(p.title,NFC),
              '[[:space:]]+', ' ', 'g')), 'UTF8')), 'hex')"""
COUNT = 100_000
BATCH = 16
CHUNK = BATCH * 128


def require(valid, reason):
    if not valid:
        raise ValueError(reason)


def database(identifier):
    require(re.fullmatch("[0-9a-f]{32}", identifier), "Нужны 32 знака идентификатора копии")
    return "qa30_load_" + identifier


def run(args, data=None):
    return subprocess.run(args, cwd=ROOT, input=data, stdout=subprocess.PIPE,
                          check=True).stdout.decode("utf-8").strip()


def project(command):
    script = ". ./ops/qa30.ps1 -DefinitionOnly; Test-QaProject qa30; " + command
    return run(["pwsh", "-NoProfile", "-NonInteractive", "-Command", script])


def marker(db):
    return f"""
    do $check$ begin
        if current_database() <> '{db}' or
           (select name from demo_guard.marker) is distinct from 'synthetic-only'
        then raise exception 'expected synthetic-only database'; end if;
    end $check$;
    """


def sql(container, db, command):
    return run(["docker", "exec", "-i", container, "psql", "-XAtq", "-v", "ON_ERROR_STOP=1",
                "-U", "postgres", "-d", db], command.encode("utf-8"))


def trial(identifier, command, *, read_only=False):
    db = database(identifier)
    access = "read only" if read_only else "read write"
    return sql(QA, db, f"""begin {access};
        {marker(db)}
        do $check$ begin
            if (select identifier from demo_guard.load_trial) is distinct from '{identifier}'
               or not pg_try_advisory_xact_lock(610044)
            then raise exception 'wrong or busy L copy'; end if;
        end $check$;
        set local role eis_owner;
        set local search_path = pg_catalog, public, pg_temp;
        {command}
        commit;
    """)


def check_source(container, db):
    # Контрольный набор scale.sql включает четыре неподходящие строки.
    counts = sql(container, db, f"""begin read only;
        {marker(db)}
        select count(*), count(*) filter (where p.basis='demo'),
               (select count(*) from public.import_item), (select count(*) from public.intake_receipt),
               (select count(*) from public.position), to_regclass('public.search_release') is null
        {ELIGIBLE};
        commit;
    """)
    require(counts == "100000|100000|5000|10000|100004|t", "Нужны L/J версии 2.1 из tests/demo/scale.sql")


def active_release():
    raw = sql(QA, SAMPLE, f"""begin read only;
        {marker(SAMPLE)}
        select json_build_object('id',id,'fingerprint',fingerprint,'manifest',manifest)
        from public.search_release where state='active' and dimension=384;
        commit;
    """)
    info = json.loads(raw)
    require(str(UUID(info["id"])) == info["id"] and
            sha256(json.dumps(info["manifest"], sort_keys=True, separators=(",", ":")).encode()).hexdigest()
            == info["fingerprint"], "Неверный манифест активного E5 на S")
    return info


def prepare(identifier):
    db = database(identifier)
    project("Test-QaProject base30")
    check_source(BASE, SOURCE)
    active_release()
    print("Creating", db, flush=True)
    # CREATE DATABASE без IF NOT EXISTS. При совпадении имени восстановление не выполняется.
    sql(QA, "postgres", f"create database {db} template template0;")
    # Бинарный поток не проходит через PowerShell или промежуточный файл.
    with subprocess.Popen(["docker", "exec", BASE, "pg_dump", "-U", "postgres", "-Fc", "-d", SOURCE],
                          stdout=subprocess.PIPE, cwd=ROOT) as dump:
        try:
            subprocess.run(["docker", "exec", "-i", QA, "pg_restore", "--single-transaction",
                            "--exit-on-error", "-U", "postgres", "-d", db],
                           stdin=dump.stdout, cwd=ROOT, check=True)
        finally:
            dump.stdout.close()
        require(dump.wait() == 0, "Не завершена выгрузка L/J")
    check_source(QA, db)
    sql(QA, db, f"""begin;
        {marker(db)}
        create table demo_guard.load_trial as select '{identifier}'::text as identifier;
        grant create, usage on schema public to eis_owner;
        grant usage on schema public to procurement_app, eis_reader, eis_writer;
        grant usage on schema demo_guard to procurement_app;
        grant select on demo_guard.marker to procurement_app;
        create extension vector with schema public;
        create schema semantic authorization eis_owner;
        commit;
    """)
    project(f"""$db='{db}'; Invoke-QaCompose qa30 @('run','--rm','--no-deps','-e',
              "DB_URL=jdbc:postgresql://db:5432/$db",'migrate')""")
    print("L/J migrated", db, flush=True)


def stage(identifier, release):
    uid = release["id"]
    manifest = json.dumps(release["manifest"]).encode().hex()
    trial(identifier, f"""
        insert into search_release(id,fingerprint,manifest)
        values ('{uid}','{release["fingerprint"]}',convert_from(decode('{manifest}','hex'),'UTF8')::jsonb)
        on conflict(id) do nothing;
        update search_release set state='building' where id='{uid}' and state='staged';
        do $check$ begin
            if (select count(*) from search_release) <> 1 or not exists(
                select from search_release where id='{uid}' and fingerprint='{release["fingerprint"]}'
                and manifest=convert_from(decode('{manifest}','hex'),'UTF8')::jsonb and state='building')
            then raise exception 'expected single building release'; end if;
        end $check$;
        insert into search_work(release_id,position_id,input_hash)
        select '{uid}',p.id,{HASH} {ELIGIBLE} on conflict do nothing;
        analyze search_work;
    """)


def encoder(release):
    # Используем тот же код, что служба /v1/encode. Загрузки из сети нет.
    sys.path.insert(0, str(ROOT))
    os.environ.update(HF_HUB_OFFLINE="1", TOKENIZERS_PARALLELISM="false", OMP_NUM_THREADS="1")
    from intelligence.encoder import E5, MANIFEST
    require(release["manifest"] | {"fingerprint": release["fingerprint"]} == MANIFEST, "Несовместимый E5")
    return E5.load(STORE/"e5")


def encode(model, fingerprint, texts, kind="passage"):
    items = [dict(key=str(i), text=text) for i, text in enumerate(texts)]
    result = model.encode(dict(kind=kind, fingerprint=fingerprint, items=items))
    require(result["fingerprint"] == fingerprint, "Подмена версии E5")
    for source, row in zip(items, result["items"], strict=True):
        require(row["key"] == source["key"] and type(row["tokens"]) is int and 1 <= row["tokens"] <= 512
                and type(row["truncated"]) is bool and len(row["vector"]) == 384
                and abs(sum(x*x for x in row["vector"])-1) <= 0.0002, "Непригодный ответ E5")
        yield row


def store_vectors(identifier, release, chunk, model):
    # В COPY попадают только проверенные хеши, координаты и счётчики.
    stream = []
    for start in range(0, len(chunk), BATCH):
        batch = chunk[start:start+BATCH]
        encoded = encode(model, release["fingerprint"], [title for _, title in batch])
        for (fingerprint, _), row in zip(batch, encoded, strict=True):
            require(re.fullmatch("[0-9a-f]{64}", fingerprint), "Неверный хеш строки")
            vector = json.dumps(row["vector"], separators=(",", ":"), allow_nan=False)
            stream.append(f"{fingerprint}\t{vector}\t{row['tokens']}\t{row['truncated']}\n")
    # Одна транзакция на контрольную точку. Повторно кодировать готовые названия не нужно.
    return int(trial(identifier, f"""
        create temp table vectors(digest text primary key, coordinates public.vector(384),
                                  tokens integer, truncated boolean) on commit drop;
        copy vectors from stdin;
{''.join(stream)}\\.
        analyze vectors;
        with applied as (
            update search_work w set state='done', attempts=1, updated_at=clock_timestamp()
            from vectors s join search_release r on r.id='{release["id"]}' and r.state='building'
            where w.release_id=r.id and w.input_hash=s.digest and w.state='pending'
            returning w.release_id,w.position_id,w.input_hash,s.coordinates,s.tokens,s.truncated
        ), saved as (
            insert into semantic.embedding(release_id,position_id,input_hash,embedding,tokens,truncated)
            select * from applied returning input_hash
        ) select count(*) from saved;
    """))


def activate_index(identifier, uid):
    # Тот же переход building → ready → active, что в WorkRepository.publish.
    # Не переносим с S ни оценки, ни обученные модели, ни решения владельца.
    trial(identifier, f"""
        do $check$ begin
            if (select count(*) {ELIGIBLE}) <> {COUNT}
              or (select count(*) from search_work) <> {COUNT}
              or (select count(*) from semantic.embedding) <> {COUNT}
              or (select count(*) {ELIGIBLE} and exists (
                  select from search_work w join semantic.embedding e using(release_id,position_id,input_hash)
                  where w.position_id=p.id and w.release_id='{uid}' and w.input_hash={HASH}
                  and w.state='done')) <> {COUNT}
              or (select count(*) from model_activation where revision=0 and candidate_id is null) <> 5
            then raise exception 'incomplete L'; end if;
        end $check$;
        update search_release set state='ready' where id='{uid}' and state='building';
        update search_release set state='active' where id='{uid}' and state='ready';
        update model_activation set release_id='{uid}' where candidate_id is null;
        analyze position, plan, plan_version, position_code, search_work, semantic.embedding,
                import_item, intake_receipt, payment;
    """)


def status(identifier):
    return json.loads(trial(identifier, """select json_build_object(
        'release', id, 'state', state, 'fingerprint', fingerprint,
        'positions', (select count(*) from search_work),
        'indexed', (select count(*) from semantic.embedding),
        'embeddingBytes', pg_total_relation_size('semantic.embedding'),
        'queueBytes', pg_total_relation_size('search_work'),
        'databaseBytes', pg_database_size(current_database()))
        from search_release;""", read_only=True))


def index(identifier):
    started = perf_counter()
    release = active_release()
    stage(identifier, release)
    pending = trial(identifier, """select json_build_array(input_hash,min(p.title))
        from search_work w join position p on w.position_id=p.id
        where w.state='pending' group by input_hash order by min(p.id);""", read_only=True)
    rows = [json.loads(line) for line in pending.splitlines()]
    model = encoder(release)
    encoded, inserted = 0, 0
    for start in range(0, len(rows), CHUNK):
        chunk = rows[start:start+CHUNK]
        stored = store_vectors(identifier, release, chunk, model)
        require(stored >= len(chunk), "Потеря строк при записи E5")
        encoded += len(chunk)
        inserted += stored
        print(f"E5 {encoded}/{len(rows)} distinct, {inserted} indexed, {perf_counter()-started:.1f}s", flush=True)
    activate_index(identifier, release["id"])
    duration = perf_counter()-started
    report = status(identifier)
    require(report["state"] == "active" and report["indexed"] == report["positions"] == COUNT, "Индекс не готов")
    return report | dict(encodedTitles=encoded, inserted=inserted, batch=BATCH, elapsedSeconds=duration,
                         titlesPerSecond=encoded/duration, resumed=inserted < COUNT)


def plans(uid, vector):
    """Диагностика этапов SQL отдельно от замера всего HTTP-поиска и отрисовки."""
    yield "catalog400", f"select p.id {ELIGIBLE} order by p.amount desc nulls last,p.id limit 26 offset 9975"
    yield "catalogPrefix", f"""select count(*),count(distinct v.customer_id),sum(p.amount)
        {ELIGIBLE} and p.amount between 100 and 1000000
        and exists(select from position_code c where c.position_id=p.id and c.code like '71%')"""
    yield "receipts400", """select delivery_id,outcome from intake_receipt
        join intake using(delivery_id) where run_id=1 order by sequence desc limit 26 offset 9975"""
    # Сравниваем общий запрос с двумя отдельными чтениями для профиля schemes.
    allowed = f"""select p.id,p.amount,p.title,p.planned_year,
        v.plan_year,replace(lower(normalize(p.title,NFC)),'ё','е') folded,
        concat_ws(':',a.law,v.region,p.plan_number,p.version,p.ikz) as key {ELIGIBLE}"""
    join = f"""from allowed a join search_work w on w.position_id=a.id and w.release_id='{uid}' and w.state='done'
        join semantic.embedding e using(release_id,position_id)"""
    semantic = f"greatest(0,least(1,1-(e.embedding <=> '{vector}'::vector)/2))"
    signals = """, ((case when strpos(a.folded,'работы')>0 then (a.folded ~ '(^|[^[:alnum:]])работы($|[^[:alnum:]])')::int else 0 end)
                 + (case when strpos(a.folded,'теплоснабжение')>0 then
                    (a.folded ~ '(^|[^[:alnum:]])теплоснабжение($|[^[:alnum:]])')::int else 0 end))::numeric/2 as l,
        (a.folded ~ 'схем|программ[а-я]* комплексного развития'
            and a.title ~ '(?i)теплоснабж|водоснабж|водоотвед|коммунальн')::int as d,
        (a.id in (select c.position_id from position_code c, unnest(string_to_array('71.12',' ')) prefix
                  where c.code=prefix or starts_with(c.code,prefix||'.')))::int as o"""
    hybrid = "round(100*(45*s+20*l+15*d+10*o)/90,6)"
    for mode, extra, score in (("M2", "", "round(100*s,6)"), ("M3", signals, hybrid), ("M5Shared", signals, hybrid)):
        shared = mode == "M5Shared"
        years = "p.planned_year,v.plan_year," if shared else ""
        source = "(select available.*,raw_s::numeric as s from available) signals" if shared else "available"
        similarity = " as raw_s,a.planned_year,a.plan_year" if shared else "::numeric as s"
        empty = ",null::float8,null::numeric,null::numeric,null::numeric,null::numeric,null::int,null::int,null::text[]" if shared else ""
        matrix = """union all
            select null,null,null,null,null,null,null,null,a.id,a.key,null,null,null,
                   a.raw_s,a.l,a.d,a.o,a.amount,a.plan_year,a.planned_year,
                   array(select code from position_code where position_id=a.id)
            from available a""" if shared else ""
        title = "p.title,replace(lower(normalize(p.title,NFC)),'ё','е') folded," if extra else ""
        yield mode, f"""with allowed as materialized (
                select p.id,v.customer_id,p.amount,{title}{years}
                       concat_ws(':',a.law,v.region,p.plan_number,p.version,p.ikz) as key {ELIGIBLE}
            ), available as {"materialized" if shared else ""} (
                select a.id,a.key,a.customer_id,a.amount,w.updated_at,
                       {semantic}{similarity} {extra} {join} offset 0
            ), scored as (select *,{score} as score from {source}),
            ranked as materialized (
                select id,key,s,score,customer_id,amount,updated_at,
                       row_number() over(order by score desc,key collate "C") as rank from scored
            ), totals as (
                select max(updated_at) last_success_at,count(*) positions,count(distinct customer_id) customers,count(*)-count(amount) missing,
                       coalesce(sum(amount),0.00) total,(select count(*) from allowed) eligible,
                       (select count(*) from allowed a join search_work w on w.release_id='{uid}'
                        and w.position_id=a.id and w.state='failed') failed,
                       encode(sha256(convert_to(string_agg(key,',' order by rank),'UTF8')),'hex') keys
                from ranked
            ) (select totals.*,page.id,page.key,page.rank,page.score,page.s{empty} from totals left join
                (select * from ranked where rank>0 and rank<=25) page on true order by page.rank) {matrix}"""
    yield "M5Inputs", f"""with allowed as ({allowed} offset 0)
        select a.id,a.key,a.amount,a.planned_year,a.plan_year,{semantic} as s,
            array(select code from position_code where position_id=a.id) as codes
            {signals} {join} order by a.key collate "C" """


def explain(identifier):
    info = status(identifier)
    release = active_release()
    require(info["state"] == "active" and info["indexed"] == COUNT and info["release"] == release["id"],
            "Нужен готовый L с той же версией E5")
    query = next(encode(encoder(release), release["fingerprint"], ["Работы теплоснабжение"], "query"))
    vector = json.dumps(query["vector"], separators=(",", ":"), allow_nan=False)
    report = {}
    for name, command in plans(release["id"], vector):
        raw = trial(identifier, f"""set local role procurement_app;
            set local work_mem='32MB'; set local jit=off;
            explain (analyze, buffers, timing off, summary, format json) {command};""", read_only=True)
        # Удаляем распечатанный литерал vector из выражений плана.
        plan = json.loads(re.sub(r"\[(?:[-+.0-9eE]+,){383}[-+.0-9eE]+\]", "[E5]", raw))[0]
        report[name] = plan
        print(name, plan["Execution Time"], "ms", flush=True)
    return dict(database=info, plans=report)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("step", choices=("prepare", "index", "status", "explain"))
    parser.add_argument("identifier")
    args = parser.parse_args()
    identifier = args.identifier
    database(identifier)
    if args.step == "prepare":
        prepare(identifier)
    else:
        project("")
    if args.step == "status":
        print(json.dumps(status(identifier)))
        return
    action = "index" if args.step == "prepare" else args.step
    report = index(identifier) if action == "index" else explain(identifier)
    folder = STORE/"load"/identifier
    folder.mkdir(parents=True, exist_ok=True)
    target = folder/(action+".json")
    if target.exists():
        target = folder/(action+"-"+uuid4().hex+".json")
    with target.open("x", encoding="utf-8") as file:
        json.dump(report, file, ensure_ascii=False, indent=2, allow_nan=False)
    print(target)


if __name__ == "__main__":
    main()
