-- Установить на БД источника от eis_owner. При занятой таблице отступаем без ожидания.
begin;
lock table public.import_item in share row exclusive mode nowait;
create or replace function public.wake_quarantine() returns trigger
language plpgsql set search_path=pg_catalog,public as $$
begin
    -- Сигнал не содержит реквизитов. Строки файловых повторов не будят сами себя.
    if exists(select from public.import_run where id=new.run_id and mode in ('discover','plan')) then
        perform pg_notify('eis_quarantine','');
    end if;
    return null;
end $$;
create or replace trigger wake_quarantine after insert on public.import_item
    for each row when (new.outcome='quarantine' and new.delivery_id is null)
    execute function public.wake_quarantine();
commit;
