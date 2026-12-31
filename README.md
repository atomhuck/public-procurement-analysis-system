# Система анализа государственных закупок

Ветка разработки MVP 3.0 для поиска инженерных работ по позициям планов-графиков 44-ФЗ. Источник — [публичная ЕИС](https://zakupki.gov.ru/epz/orderplan/search/results.html), регион **заказчика** — Ростовская область. План может измениться. Стадия извещения и факт заключения контракта не проверяются.

Для начала откройте [руководство пользователя](docs/user-guide.md) или [автономную демонстрацию](docs/demo.md). Изменения 2.1 включают ускоренный каталог, раздельную загрузку журнала, проверку условий подписки и адаптивное меню. [Карантин документов](docs/user-guide.md#карантин) · [Приёмка 2.1](docs/acceptance-2.1.md) · [Приёмка 3.0](docs/acceptance-3.0.md) · [Измерения](docs/performance.md) · [Ручная проверка](docs/usability.md).

[Архитектура](docs/architecture.md) · [Контроль охвата ЕИС](docs/architecture.md#контроль-охвата-еис) · [REST API](docs/api.md) · [Обновление и восстановление](docs/recovery.md) · [Показ и проверки](docs/demo.md) · [Результаты приёмки MVP 2.0](docs/acceptance.md)

## Учебная установка MVP 3.0

Ветка добавляет [смысловой поиск](docs/search.md), [формулу ранжирования](docs/ranking.md), журнал оценок и [управление моделями](docs/model-operations.md). Для всех пяти направлений на учебной установке действует M3. [Сравнение M1–M6](docs/evaluation-results.md) получено на синтетических примерах. Допуск обученных версий в рабочую систему остаётся закрытым.

Нужны Git с историей 915687e, Docker с Linux-контейнерами и Compose v2, JDK 21, Node.js 22, Python 3.12 и PowerShell 7.3+. Команды ниже рассчитаны на Windows. Для установки зависимостей требуется сеть. Запускайте в чистой копии с незанятыми портами 18300–18303 и без другого проекта procurement-qa30 на этом Docker.

```powershell
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
python -m venv data/qa30/py
python -m venv data/qa30/ml
data/qa30/py/Scripts/python.exe -m pip install -r collector/requirements-test.txt
data/qa30/ml/Scripts/python.exe -m pip install -r intelligence/requirements-test.txt -r intelligence/requirements-experiment.lock
npm.cmd --prefix frontend ci
python tests/intelligence/fetch_e5.py --download
./ops/qa30.ps1 -Action check
./ops/qa30.ps1 -Action verify
docker build -t procurement-qa30-encoder:local -f intelligence/Dockerfile intelligence
```

Команда verify сверяет закреплённые веса, запускает тесты Python, сборку и тесты React, Maven с Testcontainers и проверку покрытия. Для запуска служб CatBoost подготовьте [изолированный образ](docs/adr/catboost.md). Для Linux amd64 на Docker Desktop зависимости можно забрать из контейнера подготовки. Сборка и выполнение модели не используют внешнюю сеть.

```powershell
$context = Join-Path $PWD ('data/qa30/build-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path "$context/wheels" | Out-Null
Copy-Item intelligence/Experiment.Dockerfile,intelligence/requirements-experiment.lock -Destination $context
docker run --rm -v "${context}:/build" procurement-qa30-encoder:local python -m pip download --no-cache-dir --only-binary=:all: --no-deps -r /build/requirements-experiment.lock -d /build/wheels
docker build --network=none -t procurement-qa30-experiment:local -f "$context/Experiment.Dockerfile" $context
```

Затем следуйте [инструкции стенда](docs/search.md#изолированная-проверка). Заполнение S выполняется один раз. После готовности индекса откройте [локальный каталог](http://127.0.0.1:18300/) и [Модели](http://127.0.0.1:18300/models). Проверьте [сценарий обучения](docs/catboost.md). Для остановки учебного приложения и его служб есть `./ops/qa30.ps1 -Action stop`. Эта команда не удаляет данные.

## Отдельная установка с подключением к источнику

**Для существующей V3 сначала сделайте резервную копию и проверьте восстановление на отдельном томе.** Не запускайте старый сборщик после обновления. Профили schedule и import при обычном запуске выключены.

Нужны PowerShell 7 и Docker Desktop с Linux-контейнерами. Выполните в корне проекта. Секреты генерируются только при отсутствии .env. Для существующего тома PostgreSQL сохраните исходные пароли.

```powershell
if (!(Test-Path .env)) {
  Get-Content .env.example | ForEach-Object {
    if ($_ -match "_PASSWORD=$") { $_ + [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24)) } else { $_ }
  } | Set-Content .env
}
if (!(Select-String -Quiet "^APP_PASSWORD=" .env)) {
  Add-Content .env ("APP_PASSWORD=" + [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24)))
}
New-Item -ItemType Directory -Force data/import,data/snapshots | Out-Null
docker compose config --quiet
docker compose up -d --build --wait db app
docker compose --profile import build collector
```

[Каталог](http://127.0.0.1:8080/) · [Журнал](http://127.0.0.1:8080/imports) · [Состояние](http://127.0.0.1:8080/actuator/health)

В новом клоне база пустая. Spring Boot на Java 21 отдаёт React и REST API. Flyway запускается отдельно перед приложением. PostgreSQL 17 хранит как данные, так и очередь. Приём сохранённых форм работает без сети. Свежие сведения требуют доступа к ЕИС.

## Наблюдение

В каталоге выберите тему и нажмите «Создать подписку». Для подписки на организацию найдите её в разделе «Заказчики» и сверьте ИНН и КПП. На форме можно объединить оба условия и посмотреть совпадения. По умолчанию сообщения начинаются после первого полного обхода за год плана. Чтобы получать их раньше, включите «Уведомлять при первичном сборе», отметьте «Впервые обнаружено», нажмите «Предпросмотр» и «Сохранить». Старые совпадения из предпросмотра в сообщения не превращаются. При последующем поступлении новых позиций смотрите «Входящие» и «Изменения». Избранное хранит исходную редакцию. MAX доступен только как предпросмотр.

## Получение данных

Если для ЕИС требуется Russian Trusted Root CA и вы уже доверяете ему в Windows, экспортируйте **только публичный сертификат** в каталог импорта. Проверьте владельца и отпечаток по доверенному источнику. Контейнер использует его в своём временном хранилище браузера. Не отключайте проверку TLS.

```powershell
$ca = Get-ChildItem Cert:\LocalMachine\Root | Where-Object Subject -Match 'CN=Russian Trusted Root CA' | Select-Object -First 1
if ($ca) { Export-Certificate -Cert $ca -FilePath "$PWD/data/import/eis-root.cer" }
```

Выберите один вариант. Один план обычно требует двух целевых обращений. Между ними минимум 60 секунд. Подождите завершения. Одновременно допускается один сборщик.

```powershell
docker compose --profile import run --rm collector plan --number 202603583001721001
docker compose --profile import run --rm collector discover --region 61 --years 2027 2026 --max-pages 2 --max-plans 5
```

Повторите команду для обновления. Проверенные редакции пропускаются. Без --max-pages, --max-plans и --max-new сбор идёт до конца выдачи. Если указать положительные лимиты, они относятся ко всему запуску. Страницы распределяются по годам по очереди. Приоритет получают муниципальные заказчики, ЖКХ и строительство. Это ограниченная выборка. Для повторной проверки сохранённой формы без сети скопируйте пару form.html и manifest.json из одного подкаталога data/snapshots в data/import и выполните:

```powershell
docker compose --profile import run --rm collector file --manifest /imports/manifest.json
```

Используйте только собственные доверенные снимки. Контрольная сумма выявляет изменения файла, но не удостоверяет его автора. В снимках могут быть контакты. Храните их локально и ограничьте доступ. Файлы данных, секреты и том базы не публикуются.

## Проверка и демонстрация

Выберите «Геодезия и карты», год 2027, затем уточните запрос словом «кадастров». Совпадения зависят от загруженных документов. Нажмите на название, чтобы увидеть ИКЗ и платежи. Год позиции может отличаться от года платежа. Показатели охватывают все страницы отбора. Особые, отменённые и неразобранные строки исключены. Отсутствие отметки об отмене не гарантирует актуальность потребности.

Годы подключайте отдельно. Для небольшого прохода по 2026 году используйте discover --years 2026 --max-new 5. Ранее принятые формы не расходуют этот лимит. Для подтверждения охвата потребуется полный проход без лимитов. При блокировке сначала проверьте причину. Для незавершённой проверки браузера предусмотрена отдельная служба восстановления. См. [порядок продолжения](docs/recovery.md#продолжение-после-незавершённой-проверки-браузера-еис).

Расписание включается только явно через профиль schedule. Настройки MONITOR_YEARS (через запятую), MONITOR_TIME, MONITOR_ZONE и MONITOR_REGION приведены в .env.example. Реальная автоматическая загрузка в рамках автономной приёмки не запускалась. Доступ к Контуру и отправка в MAX не подключены.

## Скорость загрузки ЕИС

[Регламент сбора и обновления](docs/collector.md) описывает паузы, возобновление архива, прогноз и безопасное переключение. На рабочем локальном стенде прогноз по оставшимся формам можно получить без сетевых обращений из корня проекта командой `./ops/estimate.ps1` в PowerShell 7.
