-- Сначала перекрываем все старые пути, включая отдельный grant на checked.
revoke all on all tables in schema public from eis_writer;
revoke update(checked) on plan_version from eis_writer;
revoke all on all sequences in schema public from eis_writer;
grant select on known_plans,intake_state,intake_protocol to eis_writer;
grant execute on function submit_intake(jsonb) to eis_writer;
grant select,insert,update on import_run to eis_writer;
grant select,insert on import_item,request_log to eis_writer;
grant select,update on source_state to eis_writer;
grant usage on sequence import_run_id_seq,import_item_id_seq,request_log_id_seq to eis_writer;

grant insert on customer,customer_alias,plan,plan_version,position,position_code,payment,
    import_item,intake_receipt,import_scope,monitor_scope to procurement_app;
grant update(current_version,highest_seen,stale) on plan to procurement_app;
grant update(status,attempts,next_attempt) on intake to procurement_app;
grant update on monitor_scope to procurement_app;
grant usage on sequence customer_id_seq,position_id_seq,import_item_id_seq to procurement_app;
alter table plan_version alter column canonical_digest set not null, alter column digest_version set not null;
update processing_guard set enabled=true;
