-- Снимок переживает повторную индексацию. Секреты и содержимое файлов модели здесь не хранятся.
create table learning_dataset (
    id uuid primary key,
    digest text not null check(digest ~ '^[0-9a-f]{64}$'),
    cutoff timestamptz not null,
    origin text not null check(origin in ('synthetic','working','expert')),
    manifest jsonb not null check(jsonb_typeof(manifest)='object'
        and manifest ?& array['corpus','labels','instructions','queries','split'])
);
create table learning_group (
    dataset_id uuid not null references learning_dataset,
    group_key text not null check(length(group_key)>0),
    partition_name text not null check(partition_name in ('train','validation','test')),
    primary key(dataset_id,group_key)
);
create table learning_label (
    dataset_id uuid not null,
    group_key text not null,
    event_id bigint not null references relevance_event,
    primary key(dataset_id,event_id),
    foreign key(dataset_id,group_key) references learning_group
);

create table model_candidate (
    id uuid primary key,
    profile text not null check(profile in ('design','schemes','geo','gis','eco')),
    method text not null check(method in ('M4','M5','M6')),
    release_id uuid not null references search_release,
    dataset_id uuid not null references learning_dataset,
    scoring text not null default 'hybrid-1',
    artifact_hash text not null check(artifact_hash ~ '^[0-9a-f]{64}$'),
    manifest jsonb not null check(jsonb_typeof(manifest)='object'),
    alpha numeric,
    state text not null default 'draft' check(state in
        ('draft','evaluated','ready','active','retired','insufficient','rejected','not_selected','stale','blocked')),
    check((method='M4' and alpha is not null and alpha in (0.05,0.10,0.15,0.20))
        or (method in ('M5','M6') and alpha is null)),
    unique(id,method),
    unique(id,profile,release_id)
);
create unique index active_by_profile on model_candidate(profile) where state='active';

create table experiment_report (
    id uuid primary key default gen_random_uuid(),
    candidate_id uuid not null unique references model_candidate,
    digest text not null check(digest ~ '^[0-9a-f]{64}$'),
    approved boolean not null,
    details jsonb not null check(jsonb_typeof(details)='object'),
    recorded_at timestamptz not null default clock_timestamp()
);

create function candidate_transition() returns trigger language plpgsql as $$
begin
    if tg_op='INSERT' then
        if new.state='draft' then return new; end if;
    elsif old.state=new.state
        or old.state='draft' and new.state in ('evaluated','insufficient','rejected')
        or old.state='evaluated' and new.state in ('not_selected','rejected')
        or old.state='evaluated' and new.state='ready' and exists(
            select from experiment_report where candidate_id=new.id and approved)
        or old.state in ('ready','retired') and new.state='active'
        or old.state='active' and new.state='retired'
        or old.state in ('draft','evaluated','ready','active','retired') and new.state in ('blocked','stale')
    then return new;
    end if;
    raise exception 'Недопустимый переход кандидата' using errcode='23514';
end $$;
create trigger candidate_state before insert or update of state on model_candidate
    for each row execute function candidate_transition();

create table model_activation (
    profile text primary key check(profile in ('design','schemes','geo','gis','eco')),
    revision bigint not null default 0 check(revision>=0),
    release_id uuid references search_release,
    candidate_id uuid references model_candidate,
    check(candidate_id is null or release_id is not null),
    foreign key(candidate_id,profile,release_id) references model_candidate(id,profile,release_id)
);
insert into model_activation(profile,release_id)
select profile,(select id from search_release where state='active')
from unnest(array['design','schemes','geo','gis','eco']) profile;

create table activation_event (
    profile text not null references model_activation,
    revision bigint not null check(revision>0),
    previous_id uuid references model_candidate,
    candidate_id uuid references model_candidate,
    action text not null check(action in ('activate','rollback','disable','block')),
    report_hash text check(report_hash ~ '^[0-9a-f]{64}$'),
    recorded_at timestamptz not null default clock_timestamp(),
    primary key(profile,revision)
);
grant select,insert on learning_dataset,learning_group,learning_label,model_candidate,activation_event to procurement_app;
grant select on experiment_report,model_activation to procurement_app;
grant update(state) on model_candidate to procurement_app;
grant update(revision,release_id,candidate_id) on model_activation to procurement_app;
