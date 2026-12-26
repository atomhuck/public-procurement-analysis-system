-- Только для синтетической БД. Ключ запуска получаем из RETURNING, исходная БД должна быть пустой.
begin;
do $$
begin
 if current_database()<>'procurement_demo' or
    (select name from demo_guard.marker) is distinct from 'synthetic-only'
    or not pg_try_advisory_xact_lock(610044)
    or exists(select from plan) or exists(select from import_run) or exists(select from customer)
    then raise exception 'Требуется пустая учебная база'; end if;
end $$;
insert into customer(identity_key) select 'demo-'||i from generate_series(1,250) i;
create temp table sample as select i,lpad(i::text,18,'0') num,2027-i%2 yr
 from generate_series(1,5001) i;
insert into plan(number,stale) select num,i=5001 from sample;
insert into plan_version(plan_number,version,customer_id,customer_name,region,plan_year,published,
 card_url,print_url,digest,totals,fetched,canonical_digest,digest_version)
select num,v,id,'Учебный заказчик '||identity_key,'61',yr,date '2026-01-01'+i%30,
 'https://zakupki.gov.ru/','https://zakupki.gov.ru/',num,'[]','2026-12-01',num,1
 from sample join customer on identity_key='demo-'||(1+(i-1)%250)
 cross join generate_series(0,1) v where v=1 or i=1;
update plan set current_version=1,highest_seen=1;
insert into position(plan_number,version,ikz,number,title,planned_year,amount,kind,cancelled,basis)
select num,1,lpad(n::text,36,'0'),lpad(k::text,4,'0'),
 concat('Работы ',n,case when n%5=0 then ' теплоснабжение' end,case when n%997=0 then ' георадар' end),
 yr+case when n%3=0 then 1 else 0 end,case when n%50<>0 then 210.05+n%2000 end,
 'ordinary',false,'demo'
 from sample cross join generate_series(1,20) k cross join lateral (select (i-1)*20+k n) z
 where i<=5000 order by n;
insert into position_code select id,case when id%2=0 then '71.10' else '42' end,'demo' from position;
insert into position_code select id,'72','demo' from position where id%10=0;
insert into payment select id,planned_year::text,amount from position;
-- Четыре строки не должны попадать в текущий каталог.
insert into position(plan_number,version,ikz,number,title,planned_year,kind,cancelled,basis)
select num,v,lpad((100000+n)::text,36,'0'),'009'||n,'Контроль',yr,kind,flag,'demo'
from sample join (values(1,0,1,'ordinary',false),(1,1,2,'special',false),
 (1,1,3,'ordinary',true),(5001,1,4,'ordinary',false)) c(x,v,n,kind,flag) on i=x;
insert into import_run(mode,status,years,pages,found,expected,finished)
 values('discover','ok','2027,2026',200,5000,5000,now()) returning id as run_id \gset
insert into registry_progress(run_id,plan_year,pass,pages,found,minimum,expected,finished)
 select :run_id,y,p,50,2500,2500,2500,true from generate_series(2026,2027)y cross join generate_series(1,2)p;
insert into registry_card select :run_id,yr,p,num,1,'{}' from sample cross join generate_series(1,2)p where i<=5000;
insert into intake(delivery_id,sequence,schema_version,run_id,purpose,message_type,plan_number,version,plan_year,payload,status)
 select md5('demo'||n)::uuid,n,1,:run_id,'baseline',case when k=0 then 'snapshot' else 'revisionSeen' end,
 num,1,yr,'{"source":"demo"}','done' from sample cross join generate_series(0,1)k
 cross join lateral (select i*2-k n)z where i<=5000;
insert into intake_receipt(delivery_id,outcome,reason) select delivery_id,
 case when message_type='snapshot' then 'applied' else 'observed' end,'demo' from intake;
update processing_guard set sequence=10000;
insert into import_item(run_id,plan_number,version,plan_year,outcome,ordinary,delivery_id)
 select run_id,plan_number,version,plan_year,'added',20,delivery_id from intake where message_type='snapshot' order by sequence;
select json_build_object('seed',210,'run',:run_id,'rows',count(*),'hash',md5(string_agg(
 concat_ws('/',ikz,title,planned_year,amount),'|' order by ikz))) from position;
commit;
analyze;
