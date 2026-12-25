-- Существующие слоты и журнал не пересоздаём.
alter table source_state add column blocked boolean not null default false, add column blocked_at timestamptz;
create table schedule_run (
    job text not null default 'eis', local_day date not null, started timestamptz default now(),
    run_id bigint references import_run, status text not null check(status in ('running','skipped','ok','partial','error')),
    primary key(job,local_day)
);
grant select,insert,update on schedule_run to eis_writer;
grant select on schedule_run,intake_state to procurement_app;
grant insert on import_scope to eis_writer;
-- Новые колонки таблицы доступны по прежнему праву SELECT.
create function preserve_slot() returns trigger language plpgsql as $$
begin
    new.next_allowed=greatest(old.next_allowed,new.next_allowed);
    return new;
end $$;
create trigger monotone_slot before update on source_state for each row execute function preserve_slot();
