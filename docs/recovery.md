## Резервная копия и проверка восстановления

Дождитесь окончания загрузок. Перед первым обновлением используйте новые имена файлов и каталога, если такая копия уже существует. В PowerShell 7.4+ сохраните архив с новым именем, копию снимков и образы текущей версии. Для восстановления используйте пустой отдельный том, проект и локальный файл с другими паролями. Пилотная сеть изолирована. Рабочий том не очищайте.

```powershell
New-Item -ItemType Directory -Force data/backup | Out-Null
if (Test-Path data/backup/v3.dump) { throw 'Выберите новое имя копии' }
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


После восстановления выполните `docker @pilot up -d --wait --build app`. Проверяйте версии в flyway_schema_history, количество строк, распределение по годам, суммы и прежние ссылки. Запуск миграций рассчитан на исходные роли владельца V3. Новый пароль APP_PASSWORD добавьте в используемый файл окружения до первого запуска обновления. У существующей роли пароль не меняется автоматически.

Для перехода на рабочем томе дождитесь окончания импорта, остановите процессы сборщика и старое приложение. Не запускайте старый и новый комплекты одновременно. Соберите приложение и сборщик одной версии, затем запустите app. Убедитесь в готовности /actuator/health и сверьте показатели до первого сетевого сбора. Полное подтверждение года после переноса выполняется без рассылки.

## При сбое

Сохраните журналы и новую копию БД. До переключения можно оставить старый комплект на исходной базе. Если приём уже открыт, сохраните новые пакеты и пользовательские данные отдельно. Для возврата используйте согласованный старый код, образы из архива и копию V3 на отдельном томе. Убедитесь в совпадении контрольных итогов и разберите новые поступления до возобновления работы. Не редактируйте применённые миграции, не откатывайте один сборщик и не удаляйте рабочий том.
