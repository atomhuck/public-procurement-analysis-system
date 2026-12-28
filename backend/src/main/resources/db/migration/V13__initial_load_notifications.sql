-- Уведомления при наполнении включаются отдельно для каждого правила.
-- У существующих подписок сохраняется прежний тихий режим и исходная граница приёма.
alter table subscription add column notify_during_initial_load boolean not null default false;
