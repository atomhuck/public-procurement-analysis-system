#requires -Version 7.3
param([Parameter(Mandatory)][ValidatePattern('^[0-9a-f]{32}$')][string]$ExperimentId)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$id=$ExperimentId
. "$PSScriptRoot/../../ops/qa30.ps1" -DefinitionOnly
Push-Location $root
try {
    Test-QaProject qa30
    $folder="$store/runs/$id"
    $experiment="$store/experiments/$id"
    $demo="$experiment/demo"
    $replay="$experiment/replay"
    python -B -m intelligence.evaluate report $id
    $timings="$experiment/training-stats"
    $hash=(Get-Content "$folder/manifest.json" -Raw | ConvertFrom-Json).digest
    New-Item -ItemType Directory -Path $timings | Out-Null
    Invoke-QaCompose qa30 @('--profile','offline','run','--rm','--no-deps',
        '-v',"$folder/development:/input:ro",'-v',"${timings}:/output",
        '-v',"${root}/tests/intelligence/profile_training.py:/app/profile_training.py:ro",
        'experiment','python','-m','profile_training',$hash)
    python -B tests/intelligence/reproduce.py prepare $demo $id
    Invoke-QaCompose qa30 @('run','--rm','--no-deps','-e','INDEX_COMMAND=export','-e',"RUN_ID=$id",
        '-v',"${demo}:/experiment",'app')
    New-Item -ItemType Directory -Path $replay | Out-Null
    Invoke-QaCompose qa30 @('--profile','offline','run','--rm','--no-deps',
        '-v',"$folder/trained:/centers:ro",'-v',"$folder/scoring:/input:ro",
        '-v',"$folder/development:/development:ro",'-v',"${demo}:/demo:ro",
        '-v',"${experiment}:/models:ro",'-v',"${replay}:/output",
        '-v',"${root}/tests/intelligence/reproduce.py:/app/reproduce.py:ro",
        'experiment','python','-m','reproduce','score')
    python -B -m tests.intelligence.reproduce verify $id
} finally {
    Pop-Location
}
