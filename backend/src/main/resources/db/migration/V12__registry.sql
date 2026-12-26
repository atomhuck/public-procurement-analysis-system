-- Список карточек сохраняется до загрузки форм. Второй проход независим от первого.
create table registry_card (
    run_id bigint references import_run on delete cascade,
    plan_year integer not null,
    pass integer not null check (pass in (1,2)),
    plan_number text not null check (plan_number ~ '^[0-9]{18}$'),
    version integer not null check (version >= 0),
    metadata jsonb not null,
    primary key(run_id,plan_year,pass,plan_number)
);
create index registry_history on registry_card(plan_year,plan_number,version);
create table registry_progress (
    run_id bigint references import_run on delete cascade,
    plan_year integer not null,
    pass integer not null check (pass in (1,2)),
    pages integer not null, found integer not null,
    minimum integer, expected integer, warning text,
    finished boolean not null default false,
    primary key(run_id,plan_year,pass)
);
grant insert,select,update on registry_card,registry_progress to eis_writer;
grant select on registry_card,registry_progress to procurement_app;
create index import_item_year on import_item(run_id,plan_year,plan_number);
