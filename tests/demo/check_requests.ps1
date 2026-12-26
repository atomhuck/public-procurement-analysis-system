# Только отдельный проект A13 после загрузки catalog. Правила остаются на тестовом томе.
$ErrorActionPreference = 'Stop'
$env:PILOT_DB = 'procurement_demo'
$env:PILOT_PORT = '18083'
function Invoke-CheckCompose {
    docker compose --env-file data/pilot.env -p procurement-qa1000 -f compose.yaml -f compose.pilot.yaml @args
    if ($LASTEXITCODE) { throw 'Ошибка запуска контрольного стенда' }
}
function Invoke-CheckSql([string]$sql) {
    Invoke-CheckCompose exec -T db psql -X -U postgres -d procurement_demo -v ON_ERROR_STOP=1 -Atc $sql
}
function Get-RequestTrace([int]$count) {
    $actual = Invoke-CheckSql "select count(*) from subscription"
    if ($actual -ne "$count") { throw "Ожидалось $count правил, обнаружено $actual" }
    $trace = @(Invoke-CheckCompose --profile demo run --rm --no-deps --entrypoint python demo /demo/requests_check.py)
    Write-Host "$count правил — $($trace[-1])"
    return $trace[-1]
}
if ((Invoke-CheckSql 'select name from demo_guard.marker') -ne 'synthetic-only') { throw 'Нет метки' }
$before = Get-RequestTrace 0
Invoke-CheckSql @"
insert into subscription(name,state,cutoff,conditions,event_types)
select 'A10 '||i,'active',(select sequence from processing_guard),
       jsonb_build_object('customerId','1','minAmount',i::text),'["ADDED","FIRST_SEEN"]'
from generate_series(1,100) i
"@
$after = Get-RequestTrace 100
if ($before -cne $after) { throw 'Списки URL не совпали' }
