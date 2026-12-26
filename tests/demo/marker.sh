#!/bin/sh
set -eu
# Метка создаётся только на новом демонстрационном томе до запуска Flyway.
if [ "$POSTGRES_DB" = procurement_demo ]; then
  psql -X -U postgres -d procurement_demo -v ON_ERROR_STOP=1 <<'SQL'
create schema demo_guard;
create table demo_guard.marker (name text primary key);
insert into demo_guard.marker values ('synthetic-only');
grant usage on schema demo_guard to eis_writer;
grant select on demo_guard.marker to eis_writer;
SQL
fi
