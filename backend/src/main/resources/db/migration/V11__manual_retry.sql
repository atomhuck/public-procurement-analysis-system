-- Ручной повтор сохраняет исходный номер приёма и историю исчерпанных попыток.
create table intake_failure (
    id bigint generated always as identity primary key,
    delivery_id uuid not null references intake,
    reason text not null, failed_at timestamptz not null,
    resumed_at timestamptz not null default clock_timestamp()
);
grant select on intake_failure to procurement_app;

create function retry_intake(delivery uuid) returns boolean language plpgsql security definer
    set search_path = pg_catalog, public as $$
begin
    -- Синхронизация с обработчиком. Уже применённое или отклонённое повторять нельзя.
    perform pg_advisory_xact_lock(610045);
    perform 1 from public.intake where delivery_id=delivery and status='failed' for update;
    if not found then return false; end if;
    insert into public.intake_failure(delivery_id,reason,failed_at)
      select delivery_id,reason,recorded from public.intake_receipt
      where delivery_id=delivery and outcome='failed';
    if not found then raise exception 'Нет квитанции о сбое'; end if;
    delete from public.import_item where delivery_id=delivery and outcome='error';
    delete from public.intake_receipt where delivery_id=delivery;
    update public.intake set status='pending',attempts=0,next_attempt=clock_timestamp()
      where delivery_id=delivery;
    return true;
end $$;
revoke all on function retry_intake(uuid) from public;
grant execute on function retry_intake(uuid) to eis_writer;
