-- Снимок реквизитов хранится в редакции: переименование не меняет историю.
create table customer (
    id bigint generated always as identity primary key,
    identity_key text not null unique
);
create table plan (
    number text primary key check (number ~ '^[0-9]{18}$'),
    law text not null default '44' check (law='44'),
    current_version integer,
    stale boolean not null default false
);
create table plan_version (
    plan_number text references plan,
    version integer check (version>0),
    customer_id bigint references customer not null,
    customer_name text not null, inn text, kpp text, region text not null,
    plan_year integer not null, published date, card_url text not null,
    print_url text not null, digest text not null, totals jsonb not null,
    fetched timestamptz not null, checked timestamptz not null default now(),
    primary key(plan_number,version)
);
alter table plan add foreign key(number,current_version) references plan_version(plan_number,version);
create index version_customer on plan_version(customer_id);
create index version_inn on plan_version(inn);

create table position (
    id bigint generated always as identity primary key,
    plan_number text not null, version integer not null,
    ikz text not null check (ikz ~ '^[0-9]{36}$'),
    number text not null, external_id text, title text not null,
    planned_year integer, amount numeric(20,2) check(amount>=0),
    kind text not null check(kind in ('ordinary','special','unknown')),
    cancelled boolean, basis text not null,
    unique(plan_number,version,ikz),
    foreign key(plan_number,version) references plan_version
);
create index position_year_amount on position(planned_year,amount);
create index position_amount on position(amount);
create table position_code (
    position_id bigint references position, code text, label text,
    primary key(position_id,code)
);
create index code_prefix on position_code(code text_pattern_ops);
create table payment (
    position_id bigint references position, period text, amount numeric(20,2),
    primary key(position_id,period)
);
create table import_run (
    id bigint generated always as identity primary key,
    mode text not null, started timestamptz not null default now(), finished timestamptz,
    status text not null default 'running', note text, request_limit integer not null
);
create table import_item (
    id bigint generated always as identity primary key,
    run_id bigint not null references import_run, plan_number text, version integer,
    outcome text not null, note text, source text,
    ordinary integer default 0, special integer default 0, unknown integer default 0,
    cancelled integer default 0
);
create index items_by_run on import_item(run_id);
create table source_state (
    name text primary key, next_allowed timestamptz not null default '-infinity'
);
insert into source_state(name) values ('eis');
create table request_log (
    id bigint generated always as identity primary key, run_id bigint references import_run,
    started timestamptz not null, purpose text not null
);
grant select on all tables in schema public to eis_reader;
grant select,insert on customer,plan_version,position,position_code,payment,import_item,request_log to eis_writer;
grant select,insert,update on plan,import_run to eis_writer;
grant select,update on source_state to eis_writer;
grant update(checked) on plan_version to eis_writer;
grant usage on all sequences in schema public to eis_writer;
