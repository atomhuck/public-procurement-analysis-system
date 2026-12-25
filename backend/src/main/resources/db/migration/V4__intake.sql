-- Номер выдаётся в той же транзакции, что и приём. Откат не оставляет дыр в границе подписки.
create table processing_guard (
    singleton boolean primary key default true check(singleton),
    sequence bigint not null default 0,
    enabled boolean not null default false
);
insert into processing_guard default values;
create table intake (
    delivery_id uuid primary key,
    sequence bigint unique not null,
    schema_version integer not null,
    run_id bigint not null references import_run,
    purpose text not null check(purpose in ('live','baseline','replay')),
    message_type text not null,
    plan_number text, version integer, plan_year integer not null,
    payload jsonb not null, received timestamptz not null default clock_timestamp(),
    status text not null default 'pending' check(status in ('pending','retry','done','failed')),
    attempts integer not null default 0 check(attempts between 0 and 3),
    next_attempt timestamptz not null default now()
);
create index intake_pending on intake(sequence) where status in ('pending','retry');
create index intake_run on intake(run_id,plan_year);
create table intake_receipt (
    delivery_id uuid primary key references intake,
    outcome text not null check(outcome in ('applied','duplicate','superseded','conflict','rejected',
        'failed','observed','closed','partial')),
    reason text not null, recorded timestamptz not null default clock_timestamp(),
    ordinary integer not null default 0, special integer not null default 0,
    unknown integer not null default 0, cancelled integer not null default 0
);

-- Единственный вход для поставщика. Повтор id с тем же телом не сдвигает границу.
create function submit_intake(body jsonb) returns bigint language plpgsql security definer
    set search_path = pg_catalog, public as $$
declare
    delivery uuid := (body->>'deliveryId')::uuid;
    prior public.intake%rowtype;
    seq bigint;
begin
    if not (select enabled from public.processing_guard for update) then
        raise exception 'Приём закрыт';
    end if;
    select * into prior from public.intake where delivery_id=delivery;
    if found then
        if prior.payload <> body then raise exception 'Идентификатор доставки уже занят'; end if;
        return prior.sequence;
    end if;
    if body->>'law' is distinct from '44' or body->>'region' is distinct from '61'
       or coalesce(body->>'planYear','') !~ '^[1-9][0-9]{3}$' then
        raise exception 'Недопустимая область';
    end if;
    update public.processing_guard set sequence=sequence+1 returning sequence into seq;
    insert into public.intake(delivery_id,sequence,schema_version,run_id,purpose,message_type,
        plan_number,version,plan_year,payload)
    values(delivery,seq,(body->>'schemaVersion')::int,(body->>'runId')::bigint,
        body->>'purpose',body->>'type',body->>'planNumber',(body->>'revision')::int,
        (body->>'planYear')::int,body);
    return seq;
end $$;
revoke all on function submit_intake(jsonb) from public;

alter table import_run add constraint import_status check(status in ('running','ok','partial','error')
    or (mode='probe' and status='probe'));
alter table import_item add column delivery_id uuid unique references intake;
alter table import_item add column plan_year integer;
create table import_scope (
    run_id bigint references import_run, law text default '44' check(law='44'),
    region text default '61' check(region='61'), plan_year integer,
    pages int not null default 0, found int not null default 0, expected int,
    processed int not null default 0, skipped int not null default 0,
    quarantined int not null default 0, errors int not null default 0,
    exhausted boolean not null default false, limited boolean not null default false,
    complete boolean not null default false, finished timestamptz, reason text,
    primary key(run_id,law,region,plan_year)
);
create table monitor_scope (
    law text default '44' check(law='44'), region text default '61' check(region='61'),
    plan_year integer, state text not null default 'building' check(state in ('building','ready')),
    ready_at timestamptz, last_complete timestamptz, last_partial timestamptz, uncertain_since timestamptz,
    primary key(law,region,plan_year)
);
insert into monitor_scope(plan_year) select distinct plan_year from plan_version;
create table customer_alias (
    alias_key text primary key, customer_id bigint not null references customer
);
insert into customer_alias select identity_key,id from customer;
alter table plan add column highest_seen integer check(highest_seen>=0);
-- Для старой отметки stale точная новая версия неизвестна.
update plan set highest_seen=current_version where not stale;
alter table plan_version add column canonical_digest text,
    add column digest_version smallint, add column accepted timestamptz,
    add column delivery_id uuid unique references intake, alter column print_url drop not null;

create view known_plans as select number,current_version,highest_seen,stale from plan;
create view intake_state as
    select i.delivery_id,i.run_id,i.plan_number,i.version,i.plan_year,i.status,i.message_type,
           r.outcome,r.reason from intake i left join intake_receipt r using(delivery_id);
create view intake_protocol as select case when enabled then 1 else 0 end as version from processing_guard;
grant select on customer,plan,plan_version,position,position_code,payment,import_run,import_item,
    request_log,source_state,import_scope,monitor_scope,intake,intake_receipt,processing_guard,
    customer_alias to procurement_app;
