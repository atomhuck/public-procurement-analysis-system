#requires -Version 7.3
param([Parameter(Mandatory)][ValidatePattern('^[0-9a-f]{32}$')][string]$Trial,
      [Parameter(Mandatory)][ValidateSet('create','start','stop','discard')][string]$Step)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
. "$PSScriptRoot/../../ops/qa30.ps1" -DefinitionOnly
Push-Location $root
try {
    Test-QaProject qa30
    $db="qa30_trial_$Trial"
    $name="procurement-qa30-trial-$Trial"
    $folder="$store/trials/$Trial"
    $sql=@('exec','procurement-qa30-db-1','psql','-XAtq','-v','ON_ERROR_STOP=1','-U','postgres')
    if ($Step -eq 'create') {
        if ((docker @sql -d procurement_qa30 -c 'select name from demo_guard.marker') -cne 'synthetic-only') {
            throw 'Выгружать можно только S'
        }
        docker @sql -d postgres -c "create database $db"
        docker exec procurement-qa30-db-1 pg_dump -U postgres -Fc -f "/tmp/$Trial.dump" procurement_qa30
        docker exec procurement-qa30-db-1 pg_restore --exit-on-error -U postgres -d $db "/tmp/$Trial.dump"
        docker @sql -d $db -c "create table demo_guard.trial as select '$Trial' as identifier"
        return
    }
    if ((docker @sql -d $db -c 'select identifier from demo_guard.trial') -cne $Trial) { throw 'Чужая база' }
    switch ($Step) {
        start {
            Invoke-QaCompose qa30 @('run','--rm','--detach','--no-deps','--name',$name,
                '-p','127.0.0.1:18302:8080','-e',"DB_URL=jdbc:postgresql://db:5432/$db",
                '-e','MODEL_OWNER_FILE=/trial/verifier','-e','MODEL_JOBS=',
                '-v',"${folder}/owner:/trial:ro",'-v',"${folder}/trial.jar:/app.jar:ro",'app')
        }
        stop {
            $label=docker inspect $name --format '{{index .Config.Labels "com.docker.compose.project"}}'
            if ($label -cne 'procurement-qa30') { throw 'Чужой контейнер' }
            docker stop $name
        }
        discard {
            docker @sql -d postgres -c "drop database $db"
        }
    }
} finally { Pop-Location }
