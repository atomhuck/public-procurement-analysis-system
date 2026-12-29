# Проверка сборщика и операторских программ

Требуется Python 3.12. Из корня репозитория подготовьте отдельное окружение. Загрузка пакетов нужна только при установке. Браузер, запущенная база и доступ к Docker для этих тестов не нужны.

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
py -3.12 -m venv data/qa30/py
$python = (Resolve-Path data/qa30/py/Scripts/python.exe).Path
$measure = (Resolve-Path tests/quality/measure_python.py).Path
& $python -m pip install --no-cache-dir --only-binary=:all: -r collector/requirements-test.txt
& $python -IB $measure
```

В Linux после создания окружения и установки тех же зависимостей используйте `data/qa30/py/bin/python -IB tests/quality/measure_python.py`. Для сравнения двух версий выполните последнюю команду с абсолютными путями к тому же интерпретатору и скрипту из корня каждой чистой копии. Проверяемый код, тесты и контрольные пары берутся из текущего каталога. Настройки измерителя берутся из [python.toml](../tests/quality/python.toml) рядом с [программой запуска](../tests/quality/measure_python.py).

| Набор | Область | Отчёт |
| --- | --- | --- |
| pytest | Все модули `collector/src` | `coverage/collector.json` |
| unittest | Все модули `ops` за вычетом тестов `test_*.py` | `coverage/ops.json` |

Каждый набор стартует в отдельном процессе с ограниченным составом переменных среды. Проверки подменяют вызовы PostgreSQL и Docker. Дополнительная защита запрещает случайное открытие сетевого соединения через сокеты Python и запуск дочерних программ. Для проверки парсера обязательны оба файла `backend/src/test/resources/snapshots/html-{0,1}.json`. Если временно убрать один из них в одноразовой копии, команда должна завершиться ошибкой до запуска pytest.

Используйте отчёты только после успешного выхода команды. Отсутствие рабочего файла в отчёте считается ошибкой. Даже если тесты не импортировали `ops/preview_sync.py`, его строки остаются в знаменателе. В `totals` считайте строки как `covered_lines / num_statements`, ветви как `covered_branches / num_branches`. Поле `percent_covered` объединяет обе величины и для раздельных порогов не подходит.
