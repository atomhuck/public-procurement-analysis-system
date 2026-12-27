# Время загрузки форм без сверки реестра. Доступно до обновления приложения.
$ErrorActionPreference = 'Stop'
$query = @"
with active as (select id from import_run where mode='discover' and status='running' order by id desc limit 1), recent as (
    select started from request_log where run_id=(select id from active) and purpose='Печатная форма'
    order by started desc limit 31
), cadence as (
    select greatest(60,round(extract(epoch from max(started)-min(started))
        / nullif(count(*)-1,0)))::bigint seconds from recent
    having count(*)>=3 and max(started)>now()-interval '30 minutes'
)
select g.plan_year, count(*) remaining, cadence.seconds interval_seconds,
    count(*)*cadence.seconds*interval '1 second' forms_only
from registry_progress g join registry_card c using(run_id,plan_year,pass)
cross join cadence
left join plan p on p.number=c.plan_number
where g.run_id=(select id from active) and not (select blocked from source_state where name='eis') and g.pass=1 and (g.finished or g.pages=0)
  and g.expected=g.found and (g.warning is null or g.pages=0)
  and (p.current_version is null or p.current_version<c.version)
  and not exists(select from import_item i where i.run_id=c.run_id
    and i.plan_year=c.plan_year and i.plan_number=c.plan_number)
  and not exists(select from import_scope s where s.run_id=g.run_id and s.plan_year=g.plan_year)
group by g.plan_year,cadence.seconds

"@
docker exec -e PGOPTIONS=-cdefault_transaction_read_only=on procurement-live-db-1 psql -X -U postgres -d procurement -v ON_ERROR_STOP=1 -c $query
if ($LASTEXITCODE -ne 0) { throw 'Не удалось прочитать состояние рабочего импорта' }
