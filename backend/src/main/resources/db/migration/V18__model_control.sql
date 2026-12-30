-- Миграция не назначает профиль, владельца или одобренную модель.
create domain model_digest as text check(value ~ '^[0-9a-f]{64}$');

create table model_run (
    id uuid primary key default gen_random_uuid(),
    profile text not null references model_activation,
    dataset_id uuid not null references learning_dataset,
    method text not null check(method in ('all','M4','M5','M6')),
    revision bigint not null check(revision>=0),
    author text not null check(author='owner'),
    command_key uuid not null unique,
    command_hash model_digest not null,
    stage text not null default 'queued' check(stage in ('queued','training','validating','finished','insufficient','failed')),
    progress jsonb not null default '{}' check(jsonb_typeof(progress)='object'),
    reason text,
    lease_id uuid,
    lease_until timestamptz,
    created_at timestamptz not null default clock_timestamp(),
    updated_at timestamptz not null default clock_timestamp(),
    unique(id,profile,dataset_id),
    check((lease_id is null)=(lease_until is null)),
    check(lease_id is null or stage in ('training','validating'))
);
create unique index model_pending on model_run(profile) where stage in ('queued','training','validating');
create unique index model_worker on model_run((true)) where lease_id is not null;

create table model_bundle (
    candidate_id uuid primary key,
    method text not null,
    profile text not null,
    release_id uuid not null,
    runtime text not null,
    artifact_hash model_digest not null,
    schema_hash model_digest not null,
    encoder model_digest not null,
    rules_hash model_digest not null,
    dictionary_hash model_digest not null,
    preferences_hash model_digest not null,
    manifest_hash model_digest not null,
    created_at timestamptz not null default clock_timestamp(),
    foreign key(candidate_id,method) references model_candidate(id,method),
    foreign key(candidate_id,profile,release_id) references model_candidate(id,profile,release_id)
);

alter table model_candidate add unique(id,profile,dataset_id);
create table model_nomination (
    run_id uuid primary key,
    profile text not null,
    dataset_id uuid not null,
    candidate_id uuid not null unique,
    active_id uuid references model_candidate,
    active_hash model_digest not null,
    formula_hash model_digest not null,
    protocol_hash model_digest not null unique,
    revision bigint not null check(revision>=0),
    settings jsonb not null check(jsonb_typeof(settings)='object'),
    frozen_at timestamptz not null default clock_timestamp(),
    foreign key(run_id,profile,dataset_id) references model_run(id,profile,dataset_id),
    foreign key(candidate_id,profile,dataset_id) references model_candidate(id,profile,dataset_id),
    check(candidate_id is distinct from active_id)
);
create table model_control_group (
    group_key text primary key check(length(group_key)>0),
    dataset_id uuid not null,
    opened_at timestamptz not null default clock_timestamp(),
    foreign key(dataset_id,group_key) references learning_group
);
create table model_decision (
    report_id uuid primary key references experiment_report,
    candidate_id uuid not null unique references model_nomination(candidate_id),
    origin text not null check(origin in ('synthetic','expert','working')),
    evidence jsonb not null check(jsonb_typeof(evidence)='object'),
    result text not null,
    recorded_at timestamptz not null default clock_timestamp(),
    check(result<>'ready' or (origin='expert' and evidence ?& array['C','M3','A','parity','performance','groups']))
);
create table model_intent (
    id uuid primary key default gen_random_uuid(),
    permission_hash model_digest not null unique,
    author text not null check(author='owner'),
    session_hash model_digest not null,
    profile text not null references model_activation,
    action text not null check(action in ('activate','rollback','disable')),
    previous_id uuid references model_candidate,
    candidate_id uuid references model_candidate,
    revision bigint not null check(revision>=0),
    report_id uuid references experiment_report,
    report_hash model_digest,
    issued_at timestamptz not null,
    expires_at timestamptz not null,
    state text not null default 'issued' check(state in ('issued','consumed','cancelled','expired')),
    check(expires_at>issued_at and expires_at<=issued_at+interval '120 seconds'),
    check(previous_id is distinct from candidate_id),
    check((action='disable')=(candidate_id is null) and (candidate_id is null)=(report_id is null)
           and (report_id is null)=(report_hash is null))
);
create table model_operation (
    author text not null check(author='owner'),
    action text not null check(action in ('prepare','confirm','cancel')),
    command_key uuid not null,
    command_hash model_digest not null,
    intent_id uuid not null references model_intent,
    result jsonb not null check(jsonb_typeof(result)='object' and not result ? 'permission'),
    created_at timestamptz not null default clock_timestamp(),
    primary key(author,action,command_key)
);
create unique index model_consumed on model_operation(intent_id) where action='confirm';
alter table activation_event add column actor text not null default 'owner' check(actor in ('owner','system'));
alter table activation_event add column result text not null default 'applied';
alter table activation_event add column reason text;
alter table activation_event add constraint system_block check(actor<>'system' or action='block');
grant select,insert on model_run,model_intent,model_operation to procurement_app;
grant update(stage,progress,reason,lease_id,lease_until,updated_at) on model_run to procurement_app;
grant update(state) on model_intent to procurement_app;
grant select on model_bundle,model_nomination,model_control_group,model_decision to procurement_app;
