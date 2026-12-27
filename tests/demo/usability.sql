-- A17. Только отдельная копия L. Сценарий меняет сводку, поэтому непригоден для замеров L/J.
\set ON_ERROR_STOP on
begin;
do $$
begin
  if current_database() <> 'procurement_demo'
     or (select name from demo_guard.marker) is distinct from 'synthetic-only'
     or not pg_try_advisory_xact_lock(610044)
     or (select count(*) from import_run) <> 1
     or not exists (select from import_run where id=1 and status='ok' and import_run.found=5000 and expected=5000)
     or (select count(*) from position) <> 100004
     or (select count(*) from registry_progress where run_id=1 and registry_progress.found=2500 and expected=2500
         and plan_year in (2026,2027) and pass in (1,2) and finished) <> 4
     or exists (select from monitor_scope) or exists (select from import_scope)
  then raise exception 'Требуется исходная учебная копия L'; end if;
end $$;

-- Обе сверки совпали, но объявлено больше планов, чем удалось получить.
update registry_progress set expected=2501, minimum=2501 where run_id=1 and plan_year=2026;
update import_run set expected=5001, status='partial' where id=1;
insert into import_scope(run_id,plan_year,pages,found,expected,processed,exhausted,complete,finished,reason)
select id,yr,100,2500,total,2500,true,yr=2027,finished,
       case when yr=2026 then 'Получено 2500 из 2501 плана' end
from import_run cross join (values (2026,2501),(2027,2500)) years(yr,total) where id=1;
insert into monitor_scope(plan_year,state,ready_at,last_complete,last_partial)
select plan_year,case when complete then 'ready' else 'building' end,
       case when complete then finished end, case when complete then finished end,
       case when not complete then finished end
from import_scope where run_id=1;
commit;
