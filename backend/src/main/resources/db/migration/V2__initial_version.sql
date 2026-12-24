-- В реестре и карточке ЕИС исходной публикации может соответствовать версия 0.
alter table plan_version drop constraint plan_version_version_check;
alter table plan_version add constraint plan_version_version_check check (version >= 0);
