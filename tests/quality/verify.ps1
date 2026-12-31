#requires -Version 7.3
# Запуск из корня репозитория. Тестовые БД создаёт Testcontainers, браузерный стенд проверяется отдельно.
[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$env:PYTHONDONTWRITEBYTECODE='1'
$env:PYTHONUTF8='1'
$env:HF_HUB_OFFLINE='1'
$env:TOKENIZERS_PARALLELISM='false'
$env:OPENBLAS_NUM_THREADS='1'
$env:OMP_NUM_THREADS='1'
$env:E5_DIR=(Resolve-Path 'data/qa30/e5').Path
$bin=if ($IsWindows) {'Scripts/python.exe'} else {'bin/python'}
$py=(Resolve-Path "data/qa30/py/$bin").Path
$ml=(Resolve-Path "data/qa30/ml/$bin").Path
$npm=if ($IsWindows) {'npm.cmd'} else {'npm'}
$wrapper=if ($IsWindows) {'backend/mvnw.cmd'} else {'./backend/mvnw'}
$sha=git rev-parse HEAD
& $ml -B tests/intelligence/fetch_e5.py --verify
& $py -B -m unittest discover -s tests/quality
& $py -B -m unittest discover -s tests/demo -p test_scale.py
& $py -B -m unittest discover -s tests/intelligence -p test_isolated_ingest.py
& $py -B tests/quality/measure_python.py
$env:COVERAGE_FILE=Join-Path $PWD 'coverage/.coverage.intelligence'
& $ml -m coverage run --rcfile=tests/quality/python.toml --source=intelligence --omit='intelligence/tests/*' -m pytest -q -p no:cacheprovider intelligence/tests tests/intelligence --ignore=tests/intelligence/test_isolated_ingest.py
& $ml -m coverage json --rcfile=tests/quality/python.toml -o coverage/intelligence.json
& $ml -B tests/quality/mutate.py
& $npm --prefix frontend run build
& $npm --prefix frontend test -- --coverage
& $wrapper -B -f backend/pom.xml '-DargLine=-Xmx250m -XX:ActiveProcessorCount=2' clean verify
if ($sha -cne (git rev-parse HEAD)) { throw 'Изменилась ревизия во время проверки' }
& $py -B tests/quality/check.py --ref HEAD | Tee-Object -FilePath 'coverage/quality.log'
Set-Content -LiteralPath 'coverage/verified.sha' -Value $sha -Encoding ascii
