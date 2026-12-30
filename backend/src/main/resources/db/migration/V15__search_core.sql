-- Обычная установка хранит манифест и очередь даже без pgvector.
-- Версию кодирования можно сменить только новой записью с другим отпечатком.
create table search_release (
    id uuid primary key default gen_random_uuid(),
    fingerprint text not null unique check (fingerprint ~ '^[0-9a-f]{64}$'),
    manifest jsonb not null,
    dimension integer not null default 384 check (dimension = 384),
    state text not null default 'staged'
        check (state in ('staged','building','ready','active','retired','failed')),
    created_at timestamptz not null default clock_timestamp(),
    -- IS TRUE отклоняет отсутствующие и JSON-null поля, которые иначе пропустил бы CHECK.
    constraint complete_encoder check ((
        manifest @> '{"dimension":384,"protocol":1,"normalization":"nfc-space-v1","pooling":"masked-mean-l2-v1"}'
        and jsonb_typeof(manifest->'model') = 'string'
        and length(btrim(manifest->>'model')) between 1 and 160
        and jsonb_typeof(manifest->'revision') = 'string'
        and length(btrim(manifest->>'revision')) between 1 and 128
        and (manifest->>'modelHash') ~ '^[0-9a-f]{64}$'
        and (manifest->>'tokenizerHash') ~ '^[0-9a-f]{64}$'
        and jsonb_typeof(manifest->'maxTokens') = 'number'
        and (manifest->>'maxTokens') ~ '^[1-9][0-9]{0,2}$'
        and (manifest->>'maxTokens')::numeric <= 512
    ) is true)
);
create unique index search_one_active on search_release(state) where state='active';

-- Порядок переходов контролирует БД. Полноту среза и совместимость при возврате
-- проверяет служба индекса под блокировкой версии до изменения состояния.
create function check_release_transition() returns trigger language plpgsql as $$
begin
    if tg_op = 'INSERT' then
        if new.state = 'staged' then return new; end if;
    elsif old.state = new.state
        or old.state = 'staged' and new.state in ('building','failed')
        or old.state = 'building' and new.state in ('ready','failed')
        or old.state = 'ready' and new.state in ('active','failed')
        or old.state = 'active' and new.state = 'retired'
        or old.state = 'retired' and new.state = 'active' then
        return new;
    end if;
    raise exception 'Недопустимый переход версии индекса' using errcode='23514';
end $$;
create trigger release_transition before insert or update of state on search_release
    for each row execute function check_release_transition();

create table search_work (
    release_id uuid not null references search_release,
    position_id bigint not null references position,
    input_hash text not null check (input_hash ~ '^[0-9a-f]{64}$'),
    state text not null default 'pending'
        check (state in ('pending','leased','done','retry','failed','obsolete')),
    token uuid,
    lease_until timestamptz,
    attempts smallint not null default 0 check (attempts between 0 and 5),
    next_at timestamptz not null default now(),
    error_code text check (error_code ~ '^[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}$'),
    updated_at timestamptz not null default now(),
    primary key (release_id, position_id),
    -- Вектор обязан ссылаться на задание с тем же хешем нормализованного названия.
    unique (release_id, position_id, input_hash),
    constraint search_lease check (
        (state='leased' and token is not null and lease_until is not null and attempts > 0
            and lease_until > updated_at and lease_until <= updated_at + interval '120 seconds')
        or (state<>'leased' and token is null and lease_until is null))
);
create index search_due on search_work(release_id, state, next_at, position_id);
create index search_expired on search_work(release_id, lease_until) where state='leased';

grant select,insert,update(state) on search_release to procurement_app;
grant select,insert,update,delete on search_work to procurement_app;
