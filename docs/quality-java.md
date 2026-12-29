# Покрытие серверного кода

Для проверки нужны JDK 21, PowerShell 7 и Docker с доступным образом `postgres:17.11-bookworm`. Укажите JDK в `JAVA_HOME`. Тесты поднимают временный PostgreSQL через Testcontainers. Проект Compose, его пароли и сбор ЕИС для этого не нужны.

Запускайте команды из корня проекта. Параметры памяти и числа процессоров действуют отдельно для Maven и тестовой JVM.

```powershell
$ErrorActionPreference = 'Stop'
$env:MAVEN_OPTS = '-Xmx220m -XX:ActiveProcessorCount=2'
backend/mvnw.cmd -B -f backend/pom.xml "-DargLine=$env:MAVEN_OPTS" clean verify
if ($LASTEXITCODE) { throw 'Проверка Java завершилась ошибкой' }
Get-Item backend/target/site/jacoco/jacoco.xml,backend/target/site/jacoco/index.html
```

Фаза `verify` собирает XML и HTML для классов из `src/main/java`. Смотрите счётчики `LINE` и `BRANCH` в корне XML. Знаменатель каждого показателя равен сумме `covered` и `missed`. В отчёте Surefire проверьте число тестов, ошибки и пропуски. Строки `INBOX` в выводе Maven показывают первое измерение и 20 повторов до появления уведомлений по HTTP в миллисекундах.

JaCoCo 0.8.13 подключает агент через отдельное свойство `jacocoArgs`. Surefire сохраняет переданный `argLine`. На Windows относительный путь к `target/jacoco.exec` защищает от искажения кириллицы в параметрах агента JDK 21. Для диагностики без измерения можно указать `"-Djacoco.skip=true"`. Такой запуск не подтверждает покрытие.

## Контроль нулевого покрытия

Чтобы проверить, что отчёт учитывает незагруженные классы, в отдельной копии выполните только `CanonicalTest`. В XML найдите класс `ru/sfedu/procurement/catalog/CatalogRepository` и убедитесь, что у `LINE` ноль покрытых строк при ненулевом числе пропущенных. После проверки повторите полный `clean verify`, поскольку частичный запуск заменяет предыдущие результаты.

```powershell
backend/mvnw.cmd -B -f backend/pom.xml "-Dtest=CanonicalTest" clean verify
if ($LASTEXITCODE) { throw 'Контрольный тест не прошёл' }
[xml]$report = Get-Content -Raw backend/target/site/jacoco/jacoco.xml
$line = $report.SelectSingleNode("//class[@name='ru/sfedu/procurement/catalog/CatalogRepository']/counter[@type='LINE']")
if (!$line -or [int]$line.covered -ne 0 -or [int]$line.missed -lt 1) {
    throw 'В отчёте не подтверждён класс с нулевым покрытием'
}
```

Для сравнения с эталоном подготовьте [изолированную копию](qa30.md) версии `915687e`, перенесите в неё только настройку измерителя из `backend/pom.xml` и повторите полный запуск в корне копии. Сверяйте одинаковые версии JDK, Maven Wrapper и JaCoCo. Храните исходные отчёты отдельно от Git.
