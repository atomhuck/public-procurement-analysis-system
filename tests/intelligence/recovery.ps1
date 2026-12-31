#requires -Version 7.3
# Испытание A18. Ни имя БД, ни источник дампа, ни адрес сервера извне не принимаются.
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = [IO.Path]::GetFullPath("$PSScriptRoot/../..")
$run = [guid]::NewGuid().ToString('N')
$out = "$root/data/qa30/recovery/$run"
$baseJar = "$root/data/qa30/base30.jar"
$currentJar = "$root/backend/target/procurement.jar"
$plain = 'postgres:17.11-bookworm'
$vector = 'pgvector/pgvector@sha256:0a878d7e36210c23fc5a08d526a399a0c27726ac33e739e3dbfc78f5dea106ba'
$java = 'eclipse-temurin:21-jre'
$database = 'procurement_recovery'
$versions = '1,2,3,4,4.1,5,6,6.1,7,8,9,10,11,12,13,14'
$legacy = @('demo_guard.marker','workspace','source_state','schedule_run','processing_guard',
    'intake','intake_receipt','import_run','import_item','monitor_scope','quarantine_case','quarantine_review',
    'customer','customer_alias','plan','plan_version','position_track','position','position_code','payment',
    'position_event','subscription','notification','notification_reason','delivery','favorite')
$votes = @('relevance_interest','relevance','relevance_event','relevance_operation',
    'learning_dataset','learning_group','learning_label')
$search = @('search_release','search_work','semantic.embedding','model_activation','semantic.flyway_schema_history')
$archives = [ordered]@{}
$checks = [ordered]@{}

function Get-RecoveryHash([string]$Path) {
    (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Invoke-RecoverySql([string]$Sql) {
    $guard = @'
do $guard$
begin
    if current_database() <> 'procurement_recovery'
       or (select name from demo_guard.marker) is distinct from 'synthetic-only'
    then raise exception 'Чужая база'; end if;
end $guard$;
set timezone='UTC';
'@
    ($guard + "`n" + $Sql) | docker exec -i $server psql -X -qAt -v ON_ERROR_STOP=1 -U postgres -d $database
}

# Каждому этапу принадлежит один новый анонимный том. Останавливаем только свой контейнер по полному ID.
function Invoke-RecoveryStage([string]$Name, [string]$Image, [scriptblock]$Body) {
    $owner = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    $label = "$run-$Name"
    $server = docker run --pull=never --detach --rm --network none --memory 420m --cpus 2 `
        --label "procurement.recovery=$label" --volume /var/lib/postgresql/data `
        -e "POSTGRES_DB=$database" -e "POSTGRES_PASSWORD=$([guid]::NewGuid().ToString('N'))" $Image
    if ($server -cnotmatch '^[0-9a-f]{64}$') { throw 'Нет идентификатора временной БД' }
    try {
        $mode = docker inspect --format '{{.HostConfig.NetworkMode}}' $server
        if ($mode -cne 'none') { throw 'Внешняя сеть у временной БД' }
        docker exec $server sh -ec 'for i in $(seq 1 60); do pg_isready -q -h 127.0.0.1 -U postgres -d "$POSTGRES_DB" && exit 0; sleep 1; done; exit 1'
        @"
create role eis_owner login password '$owner';
create role procurement_app login;
create role eis_reader login;
create role eis_writer login;
revoke create on schema public from public;
grant create, usage on schema public to eis_owner;
grant usage on schema public to procurement_app,eis_reader,eis_writer;
create schema demo_guard;
create table demo_guard.marker(name text primary key);
insert into demo_guard.marker values ('synthetic-only');
"@ | docker exec -i $server psql -X -q -v ON_ERROR_STOP=1 -U postgres -d $database
        Write-Host "A18 · $Name · новый том, сеть отключена"
        & $Body
    } finally {
        $actual = docker inspect --format '{{index .Config.Labels "procurement.recovery"}}' $server
        if ($actual -cne $label) { throw 'Не совпала метка временного контейнера' }
        docker stop --time 15 $server | Out-Null
    }
}

# Одноразовый процесс Flyway видит только loopback временной БД. HTTP и фоновые задания не запускаются.
function Invoke-RecoveryMigration([string]$Jar, [switch]$Semantic) {
    $enabled = $Semantic.IsPresent.ToString().ToLowerInvariant()
    $owner | docker run --pull=never --rm -i --network "container:$server" --read-only --tmpfs /tmp `
        --memory 300m --cpus 2 --cap-drop ALL --security-opt no-new-privileges `
        --mount "type=bind,source=$Jar,target=/app.jar,readonly" `
        -e MIGRATE=true -e "MIGRATE_SEMANTIC=$enabled" -e "DB_URL=jdbc:postgresql://127.0.0.1:5432/$database" `
        $java sh -ec 'read -r OWNER_PASSWORD; export OWNER_PASSWORD; exec java -Xmx120m -XX:ActiveProcessorCount=2 -jar /app.jar'
}

function Save-RecoveryArchive([string]$Name) {
    [array]$parts = if ($Name -eq 'votes') {
        @('--data-only','--table=public.relevance*','--table=public.learning_*')
    } else { @('--exclude-schema=demo_guard') }
    docker exec $server pg_dump -U postgres -d $database -Fc -f "/tmp/$Name.dump" @parts
    docker cp "${server}:/tmp/$Name.dump" "$out/$Name.dump"
    $archives[$Name] = Get-RecoveryHash "$out/$Name.dump"
}

function Restore-RecoveryArchive([string]$Name) {
    $path = "$out/$Name.dump"
    if ((Get-RecoveryHash $path) -cne $archives[$Name]) { throw "Повреждён архив $Name" }
    docker cp $path "${server}:/tmp/$Name.dump"
    docker exec $server pg_restore --exit-on-error --single-transaction -U postgres -d $database "/tmp/$Name.dump"
}

# Сравниваем все поля небольших непустых таблиц, определения индексов и счётчики следующей вставки.
function Test-RecoveryRows([string]$Stage, [string[]]$Tables, [string]$Reference) {
    [array]$rows = foreach ($table in $Tables) {
        "select '$table' as name, count(*) as n, string_agg(to_jsonb(t)::text, E'\n' order by to_jsonb(t)::text) as payload from $table t"
    }
    $names = ($Tables | ForEach-Object { if ($_.Contains('.')) { "'$_'" } else { "'public.$_'" } }) -join ','
    $rows += @"
select '@indexes', count(*), string_agg(indexdef,E'\n' order by indexdef)
from pg_indexes where schemaname||'.'||tablename in ($names)
"@
    $rows += @"
select '@sequences', count(*), string_agg(s.relname||'='||coalesce(p.last_value::text,'-'),',' order by s.relname)
from pg_class s join pg_depend d on d.objid=s.oid and d.classid='pg_class'::regclass
join pg_class t on d.refobjid=t.oid join pg_namespace n on n.oid=t.relnamespace
join pg_sequences p on p.sequencename=s.relname and p.schemaname=n.nspname
where s.relkind='S' and d.deptype in ('a','i') and n.nspname||'.'||t.relname in ($names)
"@
    # В индексе поиска все ключи задаются явно. Счётчик есть у истории и оценок.
    $actual = @(Invoke-RecoverySql @"
select name,n,encode(sha256(convert_to(payload,'UTF8')),'hex')
from ($($rows -join ' union all ')) as x
where name<>'@sequences' or n>0 order by name;
"@)
    if ($actual.Count -lt ($Tables.Count + 1) -or $actual -match '\|0\|') { throw "$Stage · пустая контрольная таблица" }
    $checks[$Stage] = $actual
    if ($Reference -and ($actual -join "`n") -cne ($checks[$Reference] -join "`n")) {
        $different = Compare-Object $checks[$Reference] $actual | ForEach-Object { $_.InputObject.Split('|')[0] }
        throw "$Stage · разошлись $($different -join ', ')"
    }
    Write-Host "A18 · $Stage · сверено таблиц $($Tables.Count)"
}

function Test-RecoverySchema([string]$Stage, [switch]$Current, [switch]$Semantic) {
    $expected = if ($Current) { "$versions,15,16,17,18" } else { $versions }
    $actual = Invoke-RecoverySql @'
select string_agg(version,',' order by installed_rank) from public.flyway_schema_history having bool_and(success);
'@
    if ($actual -cne $expected) { throw "$Stage · история Flyway $actual" }
    $checks["$Stage-schema"] = $actual
    $valid = Invoke-RecoverySql @'
select has_table_privilege('procurement_app','position','select')
   and not has_table_privilege('eis_writer','position','insert')
   and has_function_privilege('eis_writer','submit_intake(jsonb)','execute')
   and not exists(select from pg_index where not indisvalid or not indisready);
'@
    if ($valid -cne 't') { throw "$Stage · права или индексы" }
    if ($Semantic) {
        $valid = Invoke-RecoverySql @'
select (select string_agg(version,',' order by installed_rank) from semantic.flyway_schema_history
        having bool_and(success))='1,2'
   and exists(select from pg_extension where extname='vector')
   and has_table_privilege('procurement_app','semantic.embedding','select')
   and not has_table_privilege('eis_writer','semantic.embedding','select')
   and not has_schema_privilege('procurement_app','semantic','create');
'@
        if ($valid -cne 't') { throw "$Stage · недоступны миграции или права semantic" }
    } elseif ((Invoke-RecoverySql "select to_regtype('public.vector') is null and to_regnamespace('semantic') is null;") -cne 't') {
        throw "$Stage · неожиданная зависимость от pgvector"
    }
}

# Архив формы хранится отдельно от дампа. Проверяем оба файла и привязку к сохранённой редакции.
function Test-RecoveryForm([string]$Stage) {
    $dest = "$out/$Stage"
    Expand-Archive -LiteralPath "$out/forms.zip" -DestinationPath $dest
    $digest = Get-RecoveryHash "$dest/form.html"
    $meta = Get-Content -LiteralPath "$dest/manifest.json" -Raw | ConvertFrom-Json
    if ((Get-RecoveryHash "$out/forms.zip") -cne $archives.forms -or
        (Get-RecoveryHash "$dest/manifest.json") -cne $archives.manifest -or $digest -cne $meta.sha256 -or
        (Invoke-RecoverySql "select plan_number,version,digest from plan_version;") -cne "$($meta.number)|$($meta.version)|$digest") {
        throw "$Stage · форма не соответствует манифесту или редакции"
    }
}

$report = [ordered]@{ run=$run; sha=(git -C $root rev-parse HEAD); baseJar=(Get-RecoveryHash $baseJar)
    currentJar=(Get-RecoveryHash $currentJar); archives=$archives; checks=$checks; complete=$false }
New-Item -ItemType Directory -Path "$out/source" | Out-Null
try {
    '<html><body>Учебная форма № 1 для проверки архива</body></html>' |
        Set-Content -LiteralPath "$out/source/form.html" -Encoding utf8
    $digest = Get-RecoveryHash "$out/source/form.html"
    @{number=('1' * 18); version=1; sha256=$digest; year=2027; region='61'} | ConvertTo-Json |
        Set-Content -LiteralPath "$out/source/manifest.json" -Encoding utf8
    $archives.manifest = Get-RecoveryHash "$out/source/manifest.json"
    Compress-Archive -LiteralPath "$out/source/form.html","$out/source/manifest.json" -DestinationPath "$out/forms.zip"
    $archives.forms = Get-RecoveryHash "$out/forms.zip"

    Invoke-RecoveryStage 'source14' $plain {
        Invoke-RecoveryMigration $baseJar
        Test-RecoverySchema 'source14'
        Invoke-RecoverySql @"
begin;
set local role eis_owner;
insert into customer(identity_key) values ('org:123');
insert into customer_alias values ('org:123',1);
insert into plan(number,highest_seen) values (repeat('1',18),1);
insert into import_run(mode,status,finished) values ('discover','partial',now());
insert into schedule_run(local_day,run_id,status) values ('2026-12-01',1,'partial');
update source_state set blocked=true,blocked_at=now(),next_allowed=now()+interval '60 seconds';
insert into monitor_scope(plan_year) values (2027);
insert into subscription(name,revision,state,cutoff,conditions,event_types,notify_during_initial_load)
    values ('Учебная',3,'active',0,'{"profile":"schemes"}','["FIRST_SEEN"]',true);
insert into intake(delivery_id,sequence,schema_version,run_id,purpose,message_type,plan_number,version,
    plan_year,payload,status,attempts) values (gen_random_uuid(),1,1,1,'live','snapshot',repeat('1',18),1,
    2027,'{"type":"snapshot"}','done',1);
update processing_guard set sequence=1;
insert into intake_receipt(delivery_id,outcome,reason,ordinary) select delivery_id,'applied','added',1 from intake;
insert into import_item(run_id,plan_number,version,plan_year,outcome,delivery_id,ordinary)
    select 1,plan_number,version,2027,'added',delivery_id,1 from intake;
insert into import_item(run_id,plan_number,version,plan_year,outcome) values (1,repeat('2',18),1,2027,'quarantine');
insert into quarantine_case(plan_number,version,category,strategy,detail,last_run)
    values (repeat('2',18),1,'Форма','Повтор','Учебный пример',1);
insert into quarantine_review select id,true from import_item where outcome='quarantine';
insert into plan_version(plan_number,version,customer_id,customer_name,region,plan_year,card_url,digest,
    totals,fetched,canonical_digest,digest_version,delivery_id)
    select plan_number,1,1,'Учебный заказчик','61',2027,'about:blank','$digest',
        '[100,100,0,0,0]',now(),'synthetic',1,delivery_id from intake;
update plan set current_version=1;
insert into position_track(plan_number,state) values (repeat('1',18),'confirmed');
insert into position(plan_number,version,ikz,number,title,planned_year,amount,kind,basis,track_id)
    values (repeat('1',18),1,repeat('1',36),'0001','Схема теплоснабжения',2027,100,'ordinary','Учебная',1);
insert into position_code values (1,'71.12','Услуги');
insert into payment values (1,'2027',100),(1,'2028',0),(1,'2029',0),(1,'later',0);
insert into position_event(plan_number,version,transition_key,track_id,after_id,type,changes,basis,gap,received)
    values (repeat('1',18),1,'new/1',1,1,'FIRST_SEEN','{}','Первое наблюдение',false,now());
insert into notification(event_id,position_id,read_at) values (1,1,now());
insert into notification_reason values (1,1,3,'{"name":"Учебная","side":"Новая редакция"}');
insert into delivery values (1,'inbox',1,'local'),(1,'MAX',1,'disabled');
insert into favorite(track_id,original_position_id) values (1,1);
commit;
"@
        Test-RecoveryRows 'before' $legacy
        Test-RecoveryRows 'history14' @('flyway_schema_history')
        Save-RecoveryArchive 'v14'
    }

    Invoke-RecoveryStage 'upgrade' $vector {
        Restore-RecoveryArchive 'v14'
        Test-RecoverySchema 'copy14'
        Test-RecoveryRows 'copy14' $legacy 'before'
        Test-RecoveryRows 'copy14-history' @('flyway_schema_history') 'history14'
        Test-RecoveryForm 'copy14'
        Invoke-RecoveryMigration $currentJar
        Test-RecoverySchema 'core18' -Current
        Test-RecoveryRows 'core18' $legacy 'before'
        Invoke-RecoverySql 'create extension vector with schema public; create schema semantic authorization eis_owner;'
        Invoke-RecoveryMigration $currentJar -Semantic
        Test-RecoverySchema 'upgrade18' -Current -Semantic
        Invoke-RecoverySql @'
begin;
set local role eis_owner;
insert into relevance_interest(profile,normalization,query_text) values ('schemes','nfc-space-v1','Учебная схема');
insert into relevance(interest_id,position_id,value,priority,revision) values (1,1,'suitable',true,1);
insert into relevance_event(interest_id,position_id,previous_value,previous_priority,value,priority,revision,recorded_at,context)
    values (1,1,'clear',false,'suitable',true,1,now(),
    '{"origin":"demo","filters":{},"rank":1,"versions":{},"effectiveMode":"M3","requestedMode":"hybrid","factors":[],"fallbackReason":null}');
insert into relevance_operation(operation_id,fingerprint,response)
    values (gen_random_uuid(),repeat('a',64),'{"revision":1,"value":"suitable","priority":true}');
insert into learning_dataset values (gen_random_uuid(),repeat('b',64),now(),'synthetic',
    '{"corpus":[],"labels":[],"instructions":[],"queries":[],"split":[]}');
insert into learning_group select id,'plan-1','train' from learning_dataset;
insert into learning_label select id,'plan-1',1 from learning_dataset;
insert into search_release(fingerprint,manifest) values (repeat('c',64),
    jsonb_build_object('model','fixture','revision','1','modelHash',repeat('a',64),'tokenizerHash',repeat('b',64),
    'normalization','nfc-space-v1','pooling','masked-mean-l2-v1','maxTokens',512,'protocol',1,'dimension',384));
update search_release set state='building';
insert into search_work(release_id,position_id,input_hash,state,attempts)
    select r.id,p.id,encode(sha256(convert_to(p.title,'UTF8')),'hex'),'done',1 from search_release r cross join position p;
insert into semantic.embedding
    select release_id,position_id,input_hash,('[1'||repeat(',0',383)||']')::vector,4,false from search_work;
update search_release set state='ready';
update search_release set state='active';
update model_activation set release_id=(select id from search_release);
commit;
'@
        Test-RecoveryRows 'upgrade18' $legacy 'before'
        Test-RecoveryRows 'votes18' $votes
        Test-RecoveryRows 'index18' $search
        Test-RecoveryRows 'history18' @('flyway_schema_history')
        Test-RecoveryForm 'upgrade18'
        Save-RecoveryArchive 'v18'
        Save-RecoveryArchive 'votes'
    }

    Invoke-RecoveryStage 'restore18' $vector {
        Restore-RecoveryArchive 'v18'
        Invoke-RecoveryMigration $currentJar -Semantic
        Test-RecoverySchema 'restored18' -Current -Semantic
        Test-RecoveryRows 'restored18' $legacy 'before'
        Test-RecoveryRows 'restored18-history' @('flyway_schema_history') 'history18'
        Test-RecoveryRows 'restored18-votes' $votes 'votes18'
        Test-RecoveryRows 'restored18-index' $search 'index18'
        Test-RecoveryForm 'restored18'
        $exact = Invoke-RecoverySql @'
set role procurement_app;
select count(*)=1 and bool_and(vector_dims(e.embedding)=384 and e.embedding <=> e.embedding = 0)
from semantic.embedding e join search_work w using(release_id,position_id,input_hash)
join search_release r on r.id=e.release_id where r.state='active' and w.state='done';
'@
        if ($exact -cne 't') { throw 'Не читается восстановленный вектор' }
    }

    Invoke-RecoveryStage 'rollback' $plain {
        Restore-RecoveryArchive 'v14'
        Invoke-RecoveryMigration $baseJar
        Test-RecoverySchema 'rollback14'
        Test-RecoveryRows 'rollback14' $legacy 'before'
        Test-RecoveryRows 'rollback14-history' @('flyway_schema_history') 'history14'
        Test-RecoveryForm 'rollback14'
        # На V14 оценок ещё нет. После повторного обновления возвращаем их без установки vector.
        Invoke-RecoveryMigration $currentJar
        Restore-RecoveryArchive 'votes'
        Test-RecoverySchema 'offline18' -Current
        Test-RecoveryRows 'offline18' $legacy 'before'
        Test-RecoveryRows 'offline18-votes' $votes 'votes18'
    }
    $report.complete = $true
} finally {
    $report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath "$out/report.json" -Encoding utf8
    Write-Host "A18 · завершено $($report.complete) · $out/report.json"
}
