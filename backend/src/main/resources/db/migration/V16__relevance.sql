-- Текст интереса появляется в базе только при явном сохранении решения.
create table relevance_interest (
    id bigint generated always as identity primary key,
    workspace_id text not null default 'pilot' references workspace,
    profile text not null check (profile in ('general','schemes','design','geo','gis','eco')),
    normalization text not null check (normalization='nfc-space-v1'),
    query_text text not null check(char_length(query_text) between 1 and 500),
    unique(workspace_id,profile,normalization,query_text),
    unique(workspace_id,id)
);

create table relevance (
    workspace_id text not null default 'pilot',
    interest_id bigint not null,
    position_id bigint not null references position,
    value text not null check(value in ('suitable','unsuitable','uncertain','clear')),
    priority boolean not null default false check(not priority or value='suitable'),
    revision bigint not null check(revision>=1),
    updated_at timestamptz not null default clock_timestamp(),
    primary key(workspace_id,interest_id,position_id),
    foreign key(workspace_id,interest_id) references relevance_interest(workspace_id,id)
);
create index relevance_queue on relevance(interest_id,value,updated_at desc);

-- События остаются при очистке векторов. Исправление добавляет новую строку.
create table relevance_event (
    id bigint generated always as identity primary key,
    workspace_id text not null default 'pilot',
    interest_id bigint not null,
    position_id bigint not null,
    previous_value text not null check(previous_value in ('suitable','unsuitable','uncertain','clear')),
    previous_priority boolean not null check(not previous_priority or previous_value='suitable'),
    value text not null check(value in ('suitable','unsuitable','uncertain','clear')),
    priority boolean not null check(not priority or value='suitable'),
    revision bigint not null check(revision>=1),
    recorded_at timestamptz not null,
    context jsonb not null check (
        (jsonb_typeof(context->'filters')='object' and context->>'origin' in ('demo','working','expert')
         and context ?& array['rank','versions','effectiveMode','requestedMode','factors','fallbackReason']) is true),
    foreign key(workspace_id,interest_id,position_id) references relevance,
    unique(workspace_id,interest_id,position_id,revision)
);
create index relevance_slice on relevance_event(interest_id,recorded_at,id);

-- Ключ намерения запоминает и подтверждённое отсутствие изменений.
create table relevance_operation (
    workspace_id text not null default 'pilot' references workspace,
    operation_id uuid not null,
    fingerprint text not null check(fingerprint ~ '^[0-9a-f]{64}$'),
    response jsonb not null check(jsonb_typeof(response)='object'),
    primary key(workspace_id,operation_id)
);

grant select,insert on relevance_interest,relevance,relevance_event,relevance_operation to procurement_app;
grant update(value,priority,revision,updated_at) on relevance to procurement_app;
