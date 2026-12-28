-- Одна запись планирования на редакцию. История попыток остаётся в журнале импорта.
create table if not exists quarantine_case (
    plan_number text not null, version integer not null,
    category text not null, strategy text not null, detail text not null,
    attempts integer not null default 0 check (attempts between 0 and 4),
    next_at timestamptz, last_run bigint references import_run,
    primary key(plan_number,version)
);
grant select,insert,update on quarantine_case to eis_writer;
grant select on quarantine_case to procurement_app;

-- Отметка аналитика локальна для стенда. Новое отклонение имеет новый id.
create table if not exists quarantine_review (
    item_id bigint primary key references import_item on delete cascade,
    reviewed boolean not null
);
grant select,insert,update on quarantine_review to procurement_app;
