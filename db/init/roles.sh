#!/bin/sh
set -eu
psql --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -v ON_ERROR_STOP=1 <<'SQL'
\getenv owner OWNER_PASSWORD
\getenv reader READER_PASSWORD
\getenv writer WRITER_PASSWORD
CREATE ROLE eis_owner LOGIN PASSWORD :'owner';
CREATE ROLE eis_reader LOGIN PASSWORD :'reader';
CREATE ROLE eis_writer LOGIN PASSWORD :'writer';
GRANT CREATE, USAGE ON SCHEMA public TO eis_owner;
SQL
