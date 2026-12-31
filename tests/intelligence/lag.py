"""Время от передачи одной редакции до уведомления и поиска на отдельной копии S."""
from hashlib import pbkdf2_hmac
from pathlib import Path
import json
import secrets
from time import monotonic,sleep
from uuid import uuid4

from tests.intelligence.trial import FOLDER,TRIAL,sql,step,start
from tests.quality.assemble import assemble


def packet(run,i):
    number=f"{9000+i:018}"
    title=f"Разработка схемы теплоснабжения города {i}"
    codes={"71.12":"Услуги"}
    row=dict(number="0001",ikz="0"*18+number,externalId=None,title=title,plannedYear=2027,kind="ordinary",
             cancelled=False,basis="Учебная форма",codes=codes,amount="100.00",
             payments={"2027":"100.00","2028":"0.00","2029":"0.00","later":"0.00"})
    facts=dict(law="44",region="61",planNumber=number,revision=1,planYear=2027)
    snapshot=dict(**facts,full=True,publishedDate=None,positions=[row],
                  customer=dict(key="org:123",name="Учебный заказчик",inn=None,kpp=None),
                  totals=["100.00","100.00","0.00","0.00","0.00"])
    return dict(**facts,snapshot=snapshot,schemaVersion=1,deliveryId=str(uuid4()),runId=run,type="snapshot",
                purpose="live",source="eis",method="test",sourceId="1",fetchedAt="2026-12-01T10:00:00Z",
                cardUrl="https://zakupki.gov.ru/",sha256="1"*64)


def measure(call,run,i):
    body=packet(run,i)
    plan=body["planNumber"]
    begin=monotonic()
    sql(f"""set local role eis_writer;
        select submit_intake('{json.dumps(body,ensure_ascii=False)}'::jsonb);""")
    commit=monotonic()
    notified=None
    while monotonic()-commit<65:
        status=sql(f"""select count(distinct n.id),count(r.notification_id),
            exists(select from search_work w join position p on w.position_id=p.id
                   where w.state='done' and p.plan_number='{plan}')
            from notification n join position_event e on n.event_id=e.id
            join notification_reason r on n.id=r.notification_id where e.plan_number='{plan}';""")
        n,reasons,done=status.split("|")
        if n=="1" and reasons=="3" and notified is None:
            notified=round(1000*(monotonic()-begin))
        if done=="t":
            result=call("/search",dict(mode="hybrid",profile="schemes",query=body["snapshot"]["positions"][0]["title"],
                        filters={"minAmount":"100","maxAmount":"100"}))
            if (not notified or n!="1" or reasons!="3" or result["effectiveMode"]!="M3" or
                    not any(item["key"].split(":")[2]==plan for item in result["items"])):
                raise ValueError((status,result["summary"],notified))
            return dict(notifyMs=notified,searchMs=round(1000*(monotonic()-commit)))
        sleep(.4)
    raise TimeoutError((i,status,notified,sql("select status,count(*) from intake group by status;")))


def main():
    secret=secrets.token_urlsafe(32)
    salt=secrets.token_bytes(16)
    (FOLDER/"owner").mkdir(parents=True)
    (FOLDER/"owner/verifier").write_text(salt.hex()+":"+pbkdf2_hmac("sha256",secret.encode(),salt,600000).hex())
    assemble(Path("."),FOLDER/"trial.jar")
    print(TRIAL,flush=True)
    step("create")
    running=False
    try:
        run=int(sql("""insert into subscription(name,revision,state,cutoff,conditions,event_types,notify_during_initial_load)
            select 'QA '||i,1,'active',0,jsonb_build_object('profile',case when i<=3 then 'schemes' else 'geo' end),
                '["FIRST_SEEN"]'::jsonb,true from generate_series(1,100)i;
            insert into import_run(mode) values ('discover') returning id;"""))
        call=start(secret)
        running=True
        results=[]
        for i in range(1,21):
            item=measure(call,run,i)
            print(i,item,flush=True)
            results.append(item)
            (FOLDER/"lag.json").write_text(json.dumps(results))
        if sql("select count(*) from notification;")!="20":
            raise ValueError("Повторные уведомления")
        if sum(r["notifyMs"]<=10000 for r in results)<19 or sum(r["searchMs"]<=60000 for r in results)<19:
            raise ValueError("Превышено время")
    finally:
        if running:
            step("stop")
        step("discard")


if __name__=="__main__":
    main()
