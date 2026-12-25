create table favorite (
    workspace_id text default 'pilot' references workspace,
    track_id bigint references position_track, original_position_id bigint not null references position,
    saved timestamptz not null default now(), primary key(workspace_id,track_id)
);
grant select,insert,delete on favorite to procurement_app;
