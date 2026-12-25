create table workspace (id text primary key check(id='pilot'));
insert into workspace values ('pilot');
create table subscription (
    id bigint generated always as identity primary key,
    workspace_id text not null default 'pilot' references workspace,
    name text not null check(length(trim(name)) between 1 and 100),
    revision int not null default 1 check(revision>0),
    state text not null check(state in ('active','paused','deleted')),
    cutoff bigint not null, conditions jsonb not null, event_types jsonb not null,
    effective_at timestamptz not null default clock_timestamp()
);
create table creation_request (
    operation uuid primary key, request jsonb not null, response jsonb not null
);
grant select on workspace to procurement_app;
grant select,insert,update on subscription to procurement_app;
grant select,insert on creation_request to procurement_app;
grant usage on sequence subscription_id_seq to procurement_app;
-- FOR UPDATE требует разрешения обновления хотя бы одного поля.
grant update(singleton) on processing_guard to procurement_app;
