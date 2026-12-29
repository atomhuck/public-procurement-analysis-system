#requires -Version 7.3
[CmdletBinding()]
param(
    [ValidateSet('check','init','baseline','stop')][string]$Action='check',
    [ValidateSet('qa30','base30')][string]$Target='qa30',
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
    $inspect=$Arguments[0] -eq 'config'
    $vars=@{QA_KIND=$kind; QA_PORT=$port; QA_DB_IMAGE='postgres:17.11-bookworm'}
    if (!(Test-Path -LiteralPath $envFile)) {
        if (!$inspect) { throw 'Сначала init' }
        $envFile="$root/tests/quality/empty.env"
        foreach ($key in 'ADMIN','OWNER','APP','READER','WRITER','MARK') { $vars["QA_$key"]='check-only' }
    }
    $vars['QA_SUBNET']=if ($kind -eq 'qa30') { '10.253.210.0/27' } else { '10.253.211.0/27' }
    $vars['QA_BRIDGE']=if ($kind -eq 'qa30') { '10.253.212.0/27' } else { '10.253.213.0/27' }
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
    Invoke-QaCompose $kind @('config','--format','json') | ConvertFrom-Json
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
        $c.networks.ui.name -cne "${project}_ui" -or $c.networks.ui.external -or
        $c.networks.default.external -or $s.db.environment.POSTGRES_DB -cne $db -or
        $s.app.environment.DB_URL -cne $url -or $s.migrate.environment.DB_URL -cne $url -or
        $ports.Count -ne 1 -or $ports[0].host_ip -ne '127.0.0.1' -or
        $ports[0].published -ne "$(Get-QaPort $kind)" -or $ports[0].target -ne 8080) {
        throw 'Не изолированы БД, сеть, порт или том'
    }
    foreach ($name in $s.PSObject.Properties.Name) {
        $service=$s.$name
        $expected=if ($name -eq 'app') { 'default,ui' } else { 'default' }
        if ($name -notin 'db','app','migrate' -or ($name -ne 'app' -and $service.ports) -or
            $service.network_mode -or $service.privileged -or $service.container_name -or
            (($service.networks.PSObject.Properties.Name | Sort-Object) -join ',') -ne $expected) { throw 'Небезопасный сервис' }
        foreach ($mount in $service.volumes) {
            if ($mount.type -eq 'volume' -and $name -eq 'db' -and $mount.source -ceq 'pgdata' -and
                $mount.target -ceq '/var/lib/postgresql/data') { continue }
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

if ($DefinitionOnly) { return }
Push-Location $root
try {
    if ($Action -eq 'baseline') { $Target='base30' }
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
        stop { Invoke-QaCompose $Target @('stop') }
    }
} finally { Pop-Location }
