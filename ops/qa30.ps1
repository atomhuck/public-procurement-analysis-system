#requires -Version 7.3
[CmdletBinding()]
param(
    [ValidateSet('check','verify','verify-recovery','init','baseline','stop','up','seed','index-status','rebuild','simulate-outage','restore-model','export','train','train-catboost','evaluate','report','promote','rollback')][string]$Action='check',
    [ValidateSet('qa30','base30')][string]$Target='qa30',
    [ValidateSet('S')][string]$Dataset='S',
    [ValidatePattern('^[0-9a-f]{32}$')][string]$RunId,
    [ValidateSet('design','schemes','geo','gis','eco')][string]$Profile,
    [ValidateRange(0,2147483647)][int]$Revision=0,
    [switch]$DryRun,
    [switch]$WithoutEncoder,
    [switch]$DefinitionOnly
)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$root=Split-Path $PSScriptRoot
$store=Join-Path $root 'data/qa30'
$baseline='915687e95de1d0675b8d81a4488ec8d25cf1253a'

function Get-QaPort($kind) {
    if ($kind -ceq 'qa30') { return 18300 }
    if ($kind -ceq 'base30') { return 18301 }
    throw 'Чужой проект'
}

function Invoke-QaCompose($kind, [string[]]$Arguments) {
    # Не наследуем .env, пароли и выбор Compose-проекта рабочего места.
    $port=Get-QaPort $kind
    $envFile="$store/$kind.env"
    $inspect='config' -in $Arguments
    $vars=@{QA_KIND=$kind; QA_PORT=$port; QA_DB_IMAGE='postgres:17.11-bookworm'}
    if (!(Test-Path -LiteralPath $envFile)) {
        if (!$inspect) { throw 'Сначала init' }
        $envFile="$root/tests/quality/empty.env"
        foreach ($key in 'ADMIN','OWNER','APP','READER','WRITER','MARK') { $vars["QA_$key"]='check-only' }
    }
    $vars['QA_SEMANTIC']=if ($kind -eq 'qa30') { 'true' } else { 'false' }
    if ($kind -eq 'qa30') {
        $vars['QA_DB_IMAGE']='pgvector/pgvector@sha256:0a878d7e36210c23fc5a08d526a399a0c27726ac33e739e3dbfc78f5dea106ba'
    }
    $vars['QA_SUBNET']=if ($kind -eq 'qa30') { '10.253.210.0/27' } else { '10.253.211.0/27' }
    $vars['QA_BRIDGE']=if ($kind -eq 'qa30') { '10.253.212.0/27' } else { '10.253.213.0/27' }
    $vars['QA_INFERENCE']=if ($kind -eq 'qa30') { '10.253.214.0/27' } else { '10.253.215.0/27' }
    $previous=@{}
    foreach ($key in @('QA_ADMIN','QA_OWNER','QA_APP','QA_READER','QA_WRITER','QA_MARK') + @($vars.Keys)) {
        if (!$previous.ContainsKey($key)) { $previous[$key]=[Environment]::GetEnvironmentVariable($key) }
        if ($vars.ContainsKey($key)) { [Environment]::SetEnvironmentVariable($key,$vars[$key]) }
        else { Remove-Item -LiteralPath "Env:$key" -ErrorAction SilentlyContinue }
    }
    try {
        docker compose --env-file $envFile -f "$root/compose.qa30.yaml" -p "procurement-$kind" @Arguments
    } finally {
        foreach ($key in $previous.Keys) {
            if ($null -eq $previous[$key]) { Remove-Item -LiteralPath "Env:$key" -ErrorAction SilentlyContinue }
            else { [Environment]::SetEnvironmentVariable($key,$previous[$key]) }
        }
    }
}

function Read-QaConfig($kind) {
    Invoke-QaCompose $kind @('--profile','offline','config','--format','json') | ConvertFrom-Json
}

function Assert-QaConfig($c,$kind) {
    $project="procurement-$kind"
    $db="procurement_$kind"
    $s=$c.services
    $vol=$c.volumes.pgdata
    $ports=@($s.app.ports)
    $url="jdbc:postgresql://db:5432/$db"
    foreach ($secret in 'OWNER_PASSWORD','APP_PASSWORD','READER_PASSWORD','WRITER_PASSWORD','POSTGRES_PASSWORD') {
        if (!$s.db.environment.$secret) { throw 'Пустой пароль стенда' }
    }
    if (!$vol.labels.'procurement.isolation' -or $c.name -cne $project -or $vol.name -cne "${project}_pgdata" -or $vol.external -or
        $c.networks.default.name -cne "${project}_default" -or !$c.networks.default.internal -or
        $c.networks.inference.name -cne "${project}_inference" -or !$c.networks.inference.internal -or
        $c.networks.inference.external -or !$s.encoder.read_only -or $s.encoder.ports -or
        @($s.encoder.volumes).Count -ne 1 -or $s.encoder.volumes[0].target -ne '/models' -or
        ($s.encoder.environment.PSObject.Properties.Name -match '(DB|PASSWORD|SECRET|TOKEN$|PGUSER)') -or
        $c.networks.ui.name -cne "${project}_ui" -or $c.networks.ui.external -or
        $c.networks.default.external -or $s.db.environment.POSTGRES_DB -cne $db -or
        $s.app.environment.DB_URL -cne $url -or $s.migrate.environment.DB_URL -cne $url -or
        $ports.Count -ne 1 -or $ports[0].host_ip -ne '127.0.0.1' -or
        $ports[0].published -ne "$(Get-QaPort $kind)" -or $ports[0].target -ne 8080) {
        throw 'Не изолированы БД, сеть, порт или том'
    }
    foreach ($name in $s.PSObject.Properties.Name) {
        $service=$s.$name
        $files="$store/$kind-models"
        if ($name -in 'trainer','scoring') {
            $inputMounts=@{'/app/intelligence'="$root/intelligence"}
            $writeMounts=@()
            if ($name -eq 'trainer') {
                if ($service.network_mode -ne 'none' -or $service.networks) { throw 'Сеть исполнителя' }
                foreach ($part in 'datasets','requests','results','drafts') { $inputMounts["/$part"]="$files/$part" }
                $writeMounts=@('/results','/drafts')
            } else {
                if ($service.network_mode -or ($service.networks.PSObject.Properties.Name -join ',') -ne 'inference') {
                    throw 'Сеть прогноза'
                }
                $inputMounts['/registry']="$files/registry"
            }
            if (!$service.read_only -or $service.privileged -or $service.devices -or $service.ports -or
                $service.environment -or $service.image -cne 'procurement-qa30-experiment:local' -or
                @($service.volumes).Count -ne $inputMounts.Count) { throw 'Контейнер модели' }
            foreach ($mount in $service.volumes) {
                if ($mount.type -ne 'bind' -or !$inputMounts.ContainsKey($mount.target) -or
                    [bool]$mount.read_only -eq ($mount.target -in $writeMounts) -or
                    [IO.Path]::GetFullPath($mount.source) -ne [IO.Path]::GetFullPath($inputMounts[$mount.target])) {
                    throw 'Подмена файлов задания'
                }
            }
            continue
        }
        if ($name -eq 'experiment') {
            if ($service.network_mode -ne 'none' -or !$service.read_only -or $service.networks -or
                $service.environment -or $service.privileged -or $service.ports -or $service.devices -or
                $service.image -cne 'procurement-qa30-experiment:local' -or
                @($service.volumes).Count -ne 1 -or !$service.volumes[0].read_only -or
                $service.volumes[0].target -ne '/app/intelligence' -or
                [IO.Path]::GetFullPath($service.volumes[0].source) -ne [IO.Path]::GetFullPath("$root/intelligence")) {
                throw 'Чужая сеть, параметры или файлы исполнителя обучения'
            }
            continue
        }
        $expected=if ($name -eq 'app') { 'default,inference,ui' } elseif ($name -eq 'encoder') { 'inference' } else { 'default' }
        if ($name -notin 'db','app','migrate','encoder' -or ($name -ne 'app' -and $service.ports) -or
            $service.network_mode -or $service.privileged -or $service.container_name -or
            (($service.networks.PSObject.Properties.Name | Sort-Object) -join ',') -ne $expected) { throw 'Небезопасный сервис' }
        foreach ($mount in $service.volumes) {
            if ($mount.type -eq 'volume' -and $name -eq 'db' -and $mount.source -ceq 'pgdata' -and
                $mount.target -ceq '/var/lib/postgresql/data') { continue }
            if ($name -eq 'app' -and $mount.target -in '/jobs/requests','/jobs/results','/owner','/registry') {
                $part=$mount.target.Split('/')[-1]
                if ($mount.type -ne 'bind' -or [bool]$mount.read_only -eq ($part -eq 'requests') -or
                    [IO.Path]::GetFullPath($mount.source) -ne [IO.Path]::GetFullPath("$files/$part")) {
                    throw 'Подмена файлов приложения'
                }
                continue
            }
            if ($name -eq 'encoder') {
                if ($mount.type -ne 'bind' -or !$mount.read_only -or
                    [IO.Path]::GetFullPath($mount.source) -ne [IO.Path]::GetFullPath("$store/e5")) {
                    throw 'Подмена файлов модели'
                }
                continue
            }
            if ($mount.type -ne 'bind' -or !$mount.read_only -or
                [IO.Path]::GetFullPath($mount.source) -notin @('db/init','db/ensure-roles.sh',
                'tests/quality/marker.sh',"data/qa30/$kind.jar").ForEach({[IO.Path]::GetFullPath("$root/$_")})) {
                throw 'Чужое подключение'
            }
        }
    }
}

function Test-QaProject($kind) {
    $c=Read-QaConfig $kind
    Assert-QaConfig $c $kind
    $port=Get-QaPort $kind
    $owned=$false
    foreach ($line in docker ps -a --format '{{json .}}') {
        $row=$line | ConvertFrom-Json
        if ($row.Ports -match ":$port->") {
            if ($row.Names -cne "procurement-$kind-app-1") { throw "Порт $port уже занят" }
            $owned=$true
        }
    }
    if (!$owned -and [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $port) {
        throw "Порт $port занят"
    }
    $v=$c.volumes.pgdata
    if (@(docker volume ls -q) -contains $v.name) {
        $mark=docker volume inspect $v.name --format '{{index .Labels "procurement.isolation"}}'
        if (!$mark -or $mark -eq 'check-only' -or $mark -cne $v.labels.'procurement.isolation') { throw 'Нет метки тома' }
    }
}

function Initialize-QaProject($kind) {
    [void][IO.Directory]::CreateDirectory($store)
    $file="$store/$kind.env"
    if (Test-Path -LiteralPath $file) { return }
    $lines=foreach ($key in 'ADMIN','OWNER','APP','READER','WRITER','MARK') {
        "QA_$key="+[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    }
    New-Item -ItemType File -Path $file -Value ($lines -join [Environment]::NewLine) | Out-Null
}

function Initialize-QaVector {
    # Сначала идентификация тома и БД. Расширение создаёт только одноразовая команда администратора.
    Test-QaProject qa30
    Invoke-QaCompose qa30 @('up','-d','--wait','db')
    Test-QaProject qa30
    @'
begin;
do $guard$
begin
    if current_database() <> 'procurement_qa30'
       or (select name from demo_guard.marker) is distinct from 'synthetic-only'
    then raise exception 'Неверная учебная БД'; end if;
end $guard$;
create extension if not exists vector with schema public;
create schema if not exists semantic authorization eis_owner;
grant usage on schema demo_guard to procurement_app;
grant select on demo_guard.marker to procurement_app;
commit;
'@ | docker exec -i procurement-qa30-db-1 psql -X -U postgres -d procurement_qa30 -v ON_ERROR_STOP=1
}

function Start-QaCandidate {
    # Хеши сверяются до запуска. Веса подключаются только в контейнере E5 для чтения.
    $weights=(Test-Path "$store/e5/model.onnx") -and (Test-Path "$store/e5/tokenizer.json")
    if ($weights -and !$WithoutEncoder) { python tests/intelligence/fetch_e5.py --verify }
    foreach ($part in 'requests','results','owner','registry','datasets','drafts') {
        [void][IO.Directory]::CreateDirectory("$store/qa30-models/$part")
    }
    # В Windows bind mount удерживает JAR до остановки учебного приложения.
    Invoke-QaCompose qa30 @('stop','app')
    python tests/quality/assemble.py qa30
    Initialize-QaVector
    Invoke-QaCompose qa30 @('run','--rm','--no-deps','migrate')
    Invoke-QaCompose qa30 @('up','--no-deps','--force-recreate','-d','app')
    for ($i=0; $i -lt 45; $i++) {
        try {
            $health=Invoke-RestMethod 'http://127.0.0.1:18300/actuator/health' -NoProxy -TimeoutSec 2
            if ($health.status -eq 'UP') { break }
        } catch { Start-Sleep 1 }
    }
    if ($health.status -ne 'UP') { throw 'Приложение не готово' }
    if ((docker image ls --format '{{.Repository}}:{{.Tag}}') -contains 'procurement-qa30-experiment:local') {
        Invoke-QaCompose qa30 @('up','--no-deps','-d','scoring','trainer')
    }
    if (!$weights -or $WithoutEncoder) {
        Invoke-QaCompose qa30 @('stop','encoder')
        Write-Warning 'Доступен только поиск по правилам'
        return
    }
    Invoke-QaCompose qa30 @('up','--no-deps','--wait','--wait-timeout','100','-d','encoder')
}

if ($DefinitionOnly) { return }
if ($Action -eq 'verify') {
    if ($Target -ne 'qa30') { throw 'Проверка доступна только на стенде' }
    Push-Location $root
    try {
        Test-QaProject qa30
        & "$root/tests/quality/verify.ps1"
    } finally { Pop-Location }
    return
}
if ($Action -eq 'verify-recovery') {
    if ($Target -ne 'qa30') { throw 'Проверка восстановления доступна только на стенде' }
    & "$root/tests/intelligence/recovery.ps1"
    return
}
Push-Location $root
try {
    if ($Action -eq 'baseline') { $Target='base30' }
    if ($Action -in 'index-status','rebuild','simulate-outage','restore-model','export','train','train-catboost','evaluate','report','promote','rollback' -and $Target -ne 'qa30') {
        throw 'Операции с индексом разрешены только на qa30'
    }
    if ($Action -in 'export','train','train-catboost','evaluate','report','promote' -and !$RunId) { throw 'Нужен уникальный RunId' }
    if ($Action -in 'promote','rollback' -and (!$DryRun -or !$Profile)) {
        throw 'Только предварительная проверка с -DryRun и -Profile'
    }
    $folder="$store/runs/$RunId"
    $targets=if ($Action -in 'check','init') { 'qa30','base30' } else { $Target }
    foreach ($kind in $targets) { Test-QaProject $kind }
    switch ($Action) {
        check { 'Изоляция qa30 и base30 проверена' }
        init { foreach ($kind in $targets) { Initialize-QaProject $kind } }
        baseline {
            if (!(Test-Path "$store/base30.env")) { throw 'Сначала init' }
            if (Test-Path "$store/base") { throw 'Эталон уже существует, перезапись запрещена' }
            git archive --format=zip -o "$store/base.zip" $baseline
            [IO.Compression.ZipFile]::ExtractToDirectory("$store/base.zip","$store/base")
            Set-Content "$store/base.sha" $baseline
        }
        up {
            if ($Target -ne 'qa30') { throw 'Эталон изолирован от новой версии' }
            Start-QaCandidate
        }
        seed {
            if ($Target -ne 'qa30') { throw 'Учебные наборы загружаются только в qa30' }
            $sql=python -X utf8 tests/intelligence/seed.py --dataset $Dataset
            $sql | docker exec -i procurement-qa30-db-1 psql -X -U postgres -d procurement_qa30 -v ON_ERROR_STOP=1
        }
        export {
            $sha=git rev-parse HEAD
            python -B -m intelligence.dataset prepare $RunId $sha
            Invoke-QaCompose qa30 @('run','--rm','--no-deps','-e','INDEX_COMMAND=export','-e',"RUN_ID=$RunId",
                '-v',"${folder}:/experiment",'app')
            python -B -m intelligence.dataset seal $RunId $sha
        }
        train {
            # Контрольные ответы остаются вне контейнера. Нет сети, паролей БД и Docker socket.
            $digest=(Get-Content "$folder/manifest.json" -Raw | ConvertFrom-Json).digest
            if ($digest -cnotmatch '^[0-9a-f]{64}$') { throw 'Нет отпечатка' }
            New-Item -ItemType Directory -Path "$folder/trained" | Out-Null
            docker run --rm --network none --read-only --no-healthcheck --memory 800m --cpus 2 `
                --cap-drop ALL --security-opt no-new-privileges `
                -v "${root}/intelligence:/app/intelligence:ro" -v "$folder/development:/input:ro" `
                -v "$folder/trained:/output" procurement-qa30-encoder:local python -m intelligence.train $RunId $digest
        }
        { $_ -in 'train-catboost','evaluate','report' } {
            $destination="$store/experiments/$RunId"
            $hash=(Get-Content "$folder/manifest.json" -Raw | ConvertFrom-Json).digest
            if ($hash -cnotmatch '^[0-9a-f]{64}$') { throw 'Нет отпечатка' }
            $job=@('--profile','offline','run','--rm','--no-deps','-v',"$folder/trained:/centers:ro")
            if ($Action -eq 'train-catboost') {
                New-Item -ItemType Directory -Path $destination | Out-Null
                Invoke-QaCompose qa30 ($job+@('-v',"$folder/development:/input:ro",'-v',"${destination}:/output",
                    'experiment','python','-m','intelligence.experiments.select',$RunId,$hash))
            } elseif ($Action -eq 'evaluate') {
                New-Item -ItemType Directory -Path "$destination/scored" | Out-Null
                Invoke-QaCompose qa30 ($job+@('-v',"$folder/scoring:/input:ro",'-v',"${destination}:/models:ro",
                    '-v',"$destination/scored:/output",'experiment','python','-m','intelligence.experiments.scoring',$RunId,$hash))
                python -B -m intelligence.evaluate evaluate $RunId
            } else {
                python -B -m intelligence.evaluate report $RunId
                python -B tests/quality/evidence.py $RunId
            }
        }
        { $_ -in 'promote','rollback' } {
            $hash=if ($Action -eq 'promote') { python -B -m intelligence.dataset verify $RunId $Profile } else { 'previous' }
            Invoke-QaCompose qa30 @('run','--rm','--no-deps','-e','INDEX_COMMAND=preview','-e',"MODEL_ACTION=$Action",
                '-e',"MODEL_PROFILE=$Profile",'-e',"MODEL_REVISION=$Revision",'-e',"MODEL_HASH=$hash",'app')
        }
        index-status { Invoke-RestMethod 'http://127.0.0.1:18300/api/v1/search/status' -NoProxy -TimeoutSec 10 }
        rebuild { Invoke-QaCompose qa30 @('run','--rm','--no-deps','-e','INDEX_COMMAND=rebuild','app') }
        simulate-outage { Invoke-QaCompose qa30 @('stop','encoder') }
        restore-model {
            python tests/intelligence/fetch_e5.py --verify
            Invoke-QaCompose qa30 @('up','--no-deps','--wait','--wait-timeout','100','-d','encoder')
        }
        stop { Invoke-QaCompose $Target @('stop') }
    }
} finally { Pop-Location }
