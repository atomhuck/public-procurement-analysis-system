"""Доставка открытой части S в изолированную очередь qa30. Без изменения указателей."""
from pathlib import Path
from uuid import UUID
import shutil
import subprocess
import sys
import json
from intelligence.dataset import digest,read


def sql(command):
    guarded = """
begin;
do $guard$
begin
    if current_database()<>'procurement_qa30' or
       (select name from demo_guard.marker) is distinct from 'synthetic-only'
    then raise exception 'expected synthetic-only'; end if;
end $guard$;
set local role eis_owner;
""" + command + "\ncommit;"
    subprocess.run(["docker","exec","-i","procurement-qa30-db-1","psql","-Xq","-U","postgres",
                    "-d","procurement_qa30","-v","ON_ERROR_STOP=1"],input=guarded.encode(),check=True)


def prepare(run):
    key = UUID(run)
    base = Path("data/qa30")
    source = base/"runs"/key.hex/"development"
    manifest = read(source/"manifest.json")
    if manifest["run"]!=key.hex or manifest["origin"]!="synthetic":
        raise ValueError("Ожидался учебный набор")
    target = base/"qa30-models/datasets"/str(key)
    target.mkdir()
    for part in ("train","validation"):
        path = source/(part+".json")
        rows=read(path)
        if digest(rows)!=manifest["hashes"][part] or any(r["split"]!=part for r in rows):
            raise ValueError("Нарушена выборка")
        shutil.copyfile(path,target/path.name)
    shutil.copyfile(source/"manifest.json",target/"manifest.json")
    payload=json.dumps(manifest,ensure_ascii=False).encode().hex()
    sql(f"""
        with input as (select convert_from(decode('{payload}','hex'),'utf8')::jsonb as m)
        insert into learning_dataset(id,digest,cutoff,origin,manifest)
        select '{key}','{digest(manifest)}',(m->>'cutoff')::timestamptz,'synthetic',m from input;
        """)
    print(key)


if __name__=="__main__":
    prepare(sys.argv[1])
