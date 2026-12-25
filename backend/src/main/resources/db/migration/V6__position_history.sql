create table position_track (
    id bigint generated always as identity primary key,
    plan_number text not null references plan, state text not null check(state in ('confirmed','review'))
);
alter table position add column track_id bigint references position_track,
    add column match_basis text, add constraint one_row_per_version unique(track_id,version);
create table position_event (
    id bigint generated always as identity primary key,
    plan_number text not null, previous_version int, version int not null, transition_key text not null,
    track_id bigint not null references position_track, before_id bigint references position, after_id bigint references position,
    type text not null check(type in ('ADDED','FIRST_SEEN','CHANGED','RETURNED','CANCELLED','MISSING','REVIEW')),
    changes jsonb not null, basis text not null, gap boolean not null,
    detected timestamptz not null default clock_timestamp(), received timestamptz not null,
    check(before_id is not null or after_id is not null), unique(plan_number,version,transition_key),
    foreign key(plan_number,version) references plan_version
);
create index events_feed on position_event(detected desc,id desc);
create index events_track on position_event(track_id);
-- Суммы выдаются строками, чтобы браузер не округлял копейки.
create view position_facts as
select p.*,v.customer_id,v.customer_name,v.plan_year,v.inn,v.kpp,v.region,v.published,v.card_url,v.print_url,
    v.fetched,a.stale,a.current_version,t.state track_state,
    coalesce((select jsonb_object_agg(code,label order by code) from position_code where position_id=p.id),'{}') codes,
    (select jsonb_object_agg(period,amount::text order by period) from payment where position_id=p.id) payments
from position p join plan_version v using(plan_number,version) join plan a on a.number=p.plan_number
left join position_track t on t.id=p.track_id;
grant select,insert on position_event to procurement_app;
grant select,insert,update on position_track to procurement_app;
grant update(track_id,match_basis) on position to procurement_app;
grant select on position_facts to procurement_app;
grant usage on sequence position_track_id_seq,position_event_id_seq to procurement_app;
