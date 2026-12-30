#!/bin/sh
set -eu
case "$POSTGRES_DB" in
  procurement_qa30|procurement_base30) ;;
  *) exit 20 ;;
esac
psql -X -U postgres -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 <<'SQL'
create schema demo_guard;
create table demo_guard.marker (name text primary key);
insert into demo_guard.marker values ('synthetic-only');
grant usage on schema demo_guard to eis_writer, procurement_app;
grant select on demo_guard.marker to eis_writer, procurement_app;
SQL
