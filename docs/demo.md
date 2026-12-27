# Автономный показ MVP 2.1

## Подготовка

Проверено в PowerShell 7.6, Docker Desktop с Compose 5.5.1. Для сборки нужны доступ к реестрам образов, Maven, npm и PyPI. После сборки приложение и учебные данные работают локально. Выполняйте из корня проекта. Для повторного показа с нуля задайте новое имя проекта и свободный порт, не подключайте существующий том.

```powershell
New-Item -ItemType Directory -Force data/pilot/import,data/pilot/snapshots | Out-Null
if (!(Test-Path data/pilot.env)) {
  Get-Content .env.example | ForEach-Object {
    if ($_ -match "_PASSWORD=$") { $_ + [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24)) } else { $_ }
  } | Set-Content data/pilot.env
}
$env:PILOT_PORT = '18082'
$env:PILOT_DB = 'procurement_demo'
$pilot = @('compose','--env-file','data/pilot.env','-p','procurement-show','-f','compose.yaml','-f','compose.pilot.yaml')
docker @pilot --profile demo config --quiet
docker @pilot --profile import build app collector
docker @pilot up -d --wait --no-build --pull never app
docker @pilot --profile demo run --rm --no-deps demo baseline
```

Маркер создаётся при инициализации отдельной базы procurement_demo. Драйвер проверяет имя, метку и состав планов. Он читает синтетическую пару из тестовых ресурсов и передаёт её через тот же вход, что сборщик. Ссылки учебных позиций не удостоверяют существование реальной закупки.

## Пять минут для аналитика

1. Откройте [каталог](http://127.0.0.1:18082/). В нём 100 позиций. В разделе «Загрузки» показан подтверждённый год плана 2027.
2. Откройте учебного заказчика и выберите «Следить за заказчиком». Назовите правило, проверьте 100 совпадений, сохраните. Создайте вторую подписку по направлению «Схемы и программы». Оставьте стандартные события. Входящие пока пусты.
3. В том же окне PowerShell выполните `docker @pilot --profile demo run --rm --no-deps demo revision`.
4. Проверьте 102 позиции и три события. У первой строки сумма меняется со 100 до 200 рублей, платёж переносится с 2027 на 2028 год. Две новые позиции дают два сообщения. У работы по схемам и ГИС два основания.
5. Откройте макет MAX, отметьте сообщение прочитанным. Сохраните позицию в избранное и вернитесь к фильтрам. Повтор revision возвращает duplicate и сохраняет число сообщений.

Для повторного запуска после остановки используйте `docker @pilot up -d --wait --no-build --pull never app`. Не запускайте baseline повторно после revision. В конце закройте окно PowerShell или удалите переменные PILOT_DB и PILOT_PORT из текущей сессии.

## Проверки разработчика

Для Java нужен JDK 21 или совместимый JDK, для интерфейса использовался Node 22.13.1. Запустите Docker Desktop. Браузер Chromium должен быть установлен для Playwright. Можно указать локальный исполняемый файл через PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH.

```powershell
backend/mvnw.cmd -f backend/pom.xml clean verify
npm --prefix frontend ci
npm --prefix frontend test
npm --prefix frontend run build
npm --prefix frontend run test:e2e
docker run --rm --network none --entrypoint python procurement-show-collector -m pytest -q -p no:cacheprovider
```

Тесты Java используют временную PostgreSQL Testcontainers. Тесты интерфейса читают порт PILOT_PORT, по умолчанию 18080. Изменяющие сценарии monitoring.spec.ts запускаются только на 18081 с отдельным томом, до и после подачи второй версии с UI_PHASE=baseline и UI_PHASE=revision соответственно. Не включайте эту переменную на архивной выборке.

## Как повторить измерения

Для браузера подготовьте отдельный чистый проект procurement-bench на порту 18083 теми же командами, заменив baseline на catalog. Выполните `npm --prefix frontend run performance`. Для уведомлений запустите `backend/mvnw.cmd -f backend/pom.xml "-Dtest=PilotPerformanceTest#visibleOverHttp" test`. Первый результат записывается отдельно. p95 берётся как 19-е из 20 упорядоченных значений.

На Ryzen 5 5600H при 7,44 ГиБ памяти Docker каталог из 1 000 строк открылся в Chromium за 369 мс при первом переходе, p95 составил 150 мс, максимум после прогрева 183 мс. При 100 правилах и переходе со 100 на 102 строки задержка до видимости двух сообщений через HTTP составила 670 мс на первом прогоне, p95 711 мс, максимум после прогрева 925 мс. Эти величины зависят от компьютера. Интервал до следующей проверки источника и время получения документа в замер не входят.

Повторная проверка с V11 во время параллельной сборки дала 937 мс на первом запросе, p95 1 011 мс и максимум 1 096 мс для входящих. Все 20 повторов уложились в 10 секунд.

## Повтор сквозной приёмки

Для A02 запустите Java-проверки из раздела выше. Тест independentDatabases создаёт вторую базу внутри Testcontainers и удаляет её после сравнения. Чтобы отдельно проверить соответствие JSON результату разбора HTML, смонтируйте контрольные снимки по пути /backend/src/test/resources/snapshots. В примере ниже запускайте команды из корня проекта после подготовки data/pilot.env.

Для A10, A12 и A13 нужны три чистых тома и свободные порты. Тесты изменяют данные только на учебных стендах. При повторном прогоне сохраните прежние тома отдельно. Блок останавливается, если имена уже заняты. Для нового прогона можно использовать отдельный контекст Docker.

```powershell
$env:PILOT_DB = 'procurement_demo'
foreach ($width in 390,1366,1000) {
  $project = "procurement-qa$width"
  $env:PILOT_PORT = @{390='18081';1366='18084';1000='18083'}[$width]
  if ((docker volume ls -q) -contains "${project}_pgdata") { throw "Занят том проекта $project" }
  $qa = @('compose','--env-file','data/pilot.env','-p',$project,'-f','compose.yaml','-f','compose.pilot.yaml')
  docker @qa --profile import build app collector
  if ($LASTEXITCODE) { throw 'Ошибка сборки' }
  docker @qa up -d --wait app
  if ($LASTEXITCODE) { throw 'Ошибка запуска' }
}
docker @qa --profile demo run --rm --no-deps demo catalog
docker @qa --profile import run --rm --no-deps -v ./backend/src/test/resources/snapshots:/backend/src/test/resources/snapshots:ro --entrypoint python collector -m pytest -q -p no:cacheprovider
./tests/demo/check_requests.ps1
npm --prefix frontend run performance
Push-Location frontend
try {
  ./node_modules/.bin/playwright.cmd test tests/demo.spec.ts
  if ($LASTEXITCODE) { throw 'Сбой сквозной демонстрации' }
  ./node_modules/.bin/playwright.cmd test tests/max.spec.ts
} finally {
  Pop-Location
}
```

Программа check_requests.ps1 сравнивает URL до и после записи 100 правил. Драйвер подменяет сетевые ответы и публикацию, сохраняет штатный разбор реестра, планирование запросов и проверку версии по БД. Сами учебные правила остаются на томе qa1000. Playwright загружает обе редакции на остальных двух стендах и перезапускает только их приложения.

Для A01 и A14 выполните [восстановление](recovery.md) на новом томе с именем проекта procurement-qacopy, базой procurement_pilot и портом 18085. Сначала задайте эти параметры вместо значений из предыдущего блока. После миграции выполните `python -X utf8 tests/demo/check_archive.py`. Тест ожидает конкретный архив от 25.12.2026. Сравнение предпросмотра обращается к API с токеном текущей сессии и не создаёт правил. У других архивов ожидаемые показатели будут отличаться.

## Проверка рабочего места

На отдельном пилоте с заданным PILOT_PORT запустите `npm --prefix frontend run test:e2e` и `npm --prefix frontend run test:21`. Сценарий повторного чтения имитирует сбой и проверяет сохранение страницы. Для измерения на большой выборке см. [подготовку базы](../tests/demo/README.md).

## Большой каталог и журнал

Используйте [инструкцию к генератору](../tests/demo/README.md). При подготовке учебной конфигурации выше замените имя проекта на `procurement-qa21`, порт на `18121` и создайте отдельный пустой том. Для этих серий вместо baseline и revision выполните из корня следующие команды после запуска app.

```powershell
$env:PILOT_PORT = '18121'
python -m unittest discover -s tests/demo -p test_scale.py
python tests/demo/scale.py
npm.cmd --prefix frontend run test:21
npm.cmd --prefix frontend run performance:21
$env:QA_FRAMES = '1'
Push-Location frontend
node node_modules/@playwright/test/cli.js test tests/motion21.spec.ts
Pop-Location
Remove-Item Env:QA_FRAMES
```

Сценарии записи запускайте отдельно на 18081 с UI_PHASE=baseline, затем UI_PHASE=revision. На каждой фазе из frontend выполните `node node_modules/@playwright/test/cli.js test tests/monitor21.spec.ts tests/monitoring.spec.ts`. Новый повтор цикла требует чистого стенда. Измерения выполняйте последовательно. Сравнение смотрите в [отчёте](performance.md).
