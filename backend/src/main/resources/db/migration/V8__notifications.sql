create table notification (
    id bigint generated always as identity primary key,
    workspace_id text not null default 'pilot' references workspace,
    event_id bigint not null references position_event, position_id bigint not null references position,
    created timestamptz not null default clock_timestamp(), read_at timestamptz,
    unique(workspace_id,event_id)
);
create table notification_reason (
    notification_id bigint references notification, subscription_id bigint references subscription,
    revision integer, details jsonb not null, primary key(notification_id,subscription_id,revision)
);
create table delivery (
    notification_id bigint references notification, channel text, attempt int,
    status text not null check(status in ('local','disabled','simulated','failed','uncertain')),
    primary key(notification_id,channel,attempt)
);
grant select,insert on notification,notification_reason,delivery to procurement_app;
grant update(read_at) on notification to procurement_app;
grant usage on sequence notification_id_seq to procurement_app;
