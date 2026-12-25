#!/bin/sh
set -eu

# При инициализации доступ идёт через локальный сокет. Для существующего
# тома одноразовое задание подключается по закрытой сети Compose.
: "${OWNER_PASSWORD:?}" "${READER_PASSWORD:?}" "${WRITER_PASSWORD:?}" "${APP_PASSWORD:?}"
export PGPASSWORD="${POSTGRES_PASSWORD:?}"
psql -X --username "${POSTGRES_USER:-postgres}" --dbname "${POSTGRES_DB:?}" -v ON_ERROR_STOP=1 <<'SQL'
\getenv owner OWNER_PASSWORD
\getenv reader READER_PASSWORD
\getenv writer WRITER_PASSWORD
\getenv app APP_PASSWORD
BEGIN;
-- Повторный запуск не меняет пароли и права ранее созданных ролей.
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', r.name, r.secret)
FROM (VALUES ('eis_owner', :'owner'), ('eis_reader', :'reader'),
             ('eis_writer', :'writer'), ('procurement_app', :'app')) AS r(name, secret)
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = r.name)
\gexec
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT CREATE, USAGE ON SCHEMA public TO eis_owner;
GRANT USAGE ON SCHEMA public TO procurement_app, eis_reader, eis_writer;
COMMIT;
SQL
