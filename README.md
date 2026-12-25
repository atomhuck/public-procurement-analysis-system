# Система анализа государственных закупок

Локальный MVP для поиска инженерных работ по позициям планов-графиков 44-ФЗ. Источник — [публичная ЕИС](https://zakupki.gov.ru/epz/orderplan/search/results.html), регион **заказчика** — Ростовская область. План может измениться. Стадия извещения и факт заключения контракта не проверяются.

## Первый запуск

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

В новом клоне база пустая. Веб-приложение на Java 21, Spring Boot и Thymeleaf читает PostgreSQL, Flyway управляет схемой. Загрузку выполняет отдельный Python-контейнер с Playwright.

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

Повторите команду для обновления. Проверенные редакции пропускаются. Без --max-pages и --max-plans сбор идёт до конца выдачи. Если указать положительные лимиты, они относятся ко всему запуску. Страницы распределяются по годам по очереди. Приоритет получают муниципальные заказчики, ЖКХ и строительство. Это ограниченная выборка. Для повторной проверки сохранённой формы без сети скопируйте пару form.html и manifest.json из одного подкаталога data/snapshots в data/import и выполните:

```powershell
docker compose --profile import run --rm collector file --manifest /imports/manifest.json
```

Используйте только собственные доверенные снимки. Контрольная сумма выявляет изменения файла, но не удостоверяет его автора. В снимках могут быть контакты. Храните их локально и ограничьте доступ. Файлы данных, секреты и том базы не публикуются.

## Проверка и демонстрация

Выберите «Геодезия и карты», год 2027, затем уточните запрос словом «кадастров». Совпадения зависят от загруженных документов. Нажмите на название, чтобы увидеть ИКЗ и платежи. Год позиции может отличаться от года платежа. Показатели охватывают все страницы отбора. Особые, отменённые и неразобранные строки исключены. Отсутствие отметки об отмене не гарантирует актуальность потребности.

Для фоновой загрузки всех структурированных планов Ростовской области по 44-ФЗ за финансовый год 2027 запустите отдельно:

```powershell
docker compose --profile import run -d --rm collector discover --region 61 --years 2027
```

[Журнал](http://127.0.0.1:8080/imports) и каталог обновляют счётчики каждые 10 секунд через локальный сервер. Обновите страницу для получения новых строк таблицы. Процент показывает долю обработанных планов, включая пропуски и ошибки. После остановки компьютера запустите сбор повторно. Уже принятые редакции будут пропущены. Пока сбор идёт, оставьте Docker и БД работающими. Год плана может отличаться от года конкретной позиции.

После первой сборки для автономного показа достаточно локальных образов и тома. Ссылки ЕИС требуют интернета.

```powershell
docker compose stop
docker compose up -d --no-build --pull never --wait db app
docker compose ps
docker compose logs --tail 60 app
```

При блокировке, проверке браузера или несовпадении сумм изучите журнал. Не обходите ограничения. При недоступности ЕИС используйте последний проверенный снимок. Не удаляйте том с данными.

## Тесты

При работающей БД выполните команды ниже. Python-тест импорта откатывает транзакцию. Для Java требуется JDK 21 или совместимый JDK, Maven Wrapper запускает отдельную PostgreSQL в Testcontainers. Тесты не делают запросов в ЕИС.

```powershell
docker compose --profile import run --rm --entrypoint python collector -m pytest -q -p no:cacheprovider
Push-Location backend
try { .\mvnw.cmd verify } finally { Pop-Location }
```

## Резервная копия и проверка восстановления

Дождитесь окончания загрузок. В PowerShell 7.4+ сохраните архив с новым именем, копию снимков и образы текущей версии. Для восстановления используйте пустой отдельный том, проект и локальный файл с другими паролями. Пилотная сеть изолирована. Рабочий том не очищайте.

```powershell
New-Item -ItemType Directory -Force data/backup | Out-Null
docker compose exec -T db pg_dump -U postgres -Fc procurement > data/backup/v3.dump
Copy-Item data/snapshots data/backup/snapshots -Recurse
docker image save -o data/backup/v3-images.tar procurement-app procurement-collector
if (!(Test-Path data/pilot.env)) {
  Get-Content .env.example | ForEach-Object {
    if ($_ -match "_PASSWORD=$") { $_ + [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24)) } else { $_ }
  } | Set-Content data/pilot.env
}
$pilot = @('compose','--env-file','data/pilot.env','-p','procurement-pilot','-f','compose.yaml','-f','compose.pilot.yaml')
docker @pilot config --quiet
docker @pilot up -d --wait db
docker @pilot cp data/backup/v3.dump db:/tmp/source.dump
docker @pilot exec -T db pg_restore -U postgres --exit-on-error -d procurement_pilot /tmp/source.dump
docker @pilot exec -T db psql -U postgres -d procurement_pilot -c "select kind,count(*),sum(amount) from position group by kind"
```

Сверьте число строк и суммы с тем же запросом в исходной базе. При ошибке восстановления остановитесь до миграции и сохраните архив.
