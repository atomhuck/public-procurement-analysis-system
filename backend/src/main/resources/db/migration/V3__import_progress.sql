-- NULL означает обход до конца выдачи. Число запросов заранее неизвестно.
alter table import_run alter column request_limit drop not null;
alter table import_run add column years text;
alter table import_run add column pages integer not null default 0;
alter table import_run add column found integer not null default 0;
alter table import_run add column expected integer;
alter table import_run add column current_plan text;
alter table import_run add column discovery_warning text;
