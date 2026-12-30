"""Печатает в stdout автономную транзакцию psql для пустой учебной БД."""
import argparse
import csv
import io
import json
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent

# Проверяем адрес до обращения к объектам стенда. Маркер доступен администратору,
# после проверки все записи выполняет только владелец прикладной схемы.
BEGIN = r"""\set ON_ERROR_STOP on
begin;
set local client_encoding = 'UTF8';
set local timezone = 'UTC';
do $guard$
begin
    if current_database() <> 'procurement_qa30' then
        raise exception 'Разрешена только учебная БД procurement_qa30';
    end if;
    if (select name from demo_guard.marker) is distinct from 'synthetic-only'
        or not pg_try_advisory_xact_lock(610044) then
        raise exception 'Нет метки учебной БД или заполнение уже запущено';
    end if;
end $guard$;
set local role eis_owner;
set local search_path = pg_catalog, public, pg_temp;
lock table plan, customer, import_run, subscription in share row exclusive mode nowait;
do $empty$
begin
    if exists (select from plan) or exists (select from customer)
        or exists (select from import_run) or exists (select from subscription)
        or exists (select from quarantine_case) or exists (select from monitor_scope)
        or exists (select from search_work) then
        raise exception 'Для S нужна пустая учебная база. Перезапись запрещена';
    end if;
end $empty$;
create temp table qa_positions (
    plan_number text, version integer, ikz text, number text, title text,
    planned_year integer, amount numeric(20,2), kind text, cancelled boolean, code text,
    primary key (plan_number, version, ikz)
) on commit drop;
copy qa_positions from stdin with (format csv);
"""

END = r"""\.
-- У плана 51 видна только старая редакция, вторую не приняли. План 52 пуст.
create temp table qa_plans on commit drop as
select i, lpad(i::text,18,'0') num, 2027 - i%2 yr, 'qa30-' || (1 + (i-1)%10) customer_key
from generate_series(1,52) i;
insert into customer(identity_key)
select distinct customer_key from qa_plans order by customer_key;
insert into customer_alias(alias_key,customer_id) select identity_key,id from customer;
insert into plan(number,stale) select num, i=51 from qa_plans;
insert into plan_version(plan_number,version,customer_id,customer_name,region,plan_year,
    published,card_url,print_url,digest,totals,fetched,accepted,checked,canonical_digest,digest_version)
select num, v, id, 'Учебный заказчик ' || identity_key, '61', yr,
    date '2026-01-01'+i+v, 'about:blank#qa30-card-'||num, 'about:blank#qa30-print-'||num,
    'demo-'||num||'-'||v, '[]', '2026-12-01', '2026-12-01', '2026-12-01', 'demo-'||num||'-'||v, 1
from qa_plans join customer on identity_key=customer_key
cross join generate_series(0,1) v where v=1 or i=1;
update plan set current_version=1, highest_seen=case when stale then 2 else 1 end;

-- Две редакции одного ИКЗ имеют общую историю и разные position.id.
-- Заранее резервируем ключи связей, независимо от значения счётчика identity.
create temp table qa_tracks on commit drop as
select plan_number,ikz,nextval(pg_get_serial_sequence('public.position_track','id')) track_id
from (select distinct plan_number,ikz from qa_positions order by plan_number,ikz) keys;
insert into position_track(id,plan_number,state) overriding system value
select track_id,plan_number,'confirmed' from qa_tracks;
insert into position(plan_number,version,ikz,number,title,planned_year,amount,kind,cancelled,
                     basis,track_id,match_basis)
select plan_number,version,ikz,number,title,planned_year,amount,kind,cancelled,
       'Учебный набор S',track_id,'ИКЗ'
from qa_positions join qa_tracks using(plan_number,ikz)
order by version desc, ikz;
insert into position_code(position_id,code,label)
select p.id,s.code,'Учебный код' from position p join qa_positions s using(plan_number,version,ikz)
where s.code is not null;
insert into position_code(position_id,code,label)
select id,'71.12.2','Второй код' from position where version=1 and ikz=repeat('0',35)||'1';
insert into payment(position_id,period,amount)
select id,planned_year::text,amount from position where kind='ordinary' and amount is not null;

-- Журнал и карантин доступны в интерфейсе. Нет события приема, запроса к ЕИС
-- и отложенного задания на повторную загрузку.
insert into import_run(mode,status,years,pages,found,expected,started,finished,note)
values ('discover','partial','2026,2027',2,52,52,'2026-12-01','2026-12-01 00:01',
        'Учебный набор S') returning id as run_id \gset
insert into import_item(run_id,plan_number,version,plan_year,outcome,ordinary,special,unknown,cancelled,source)
select :run_id,num,1,yr,'added',case when i<=50 then 20 when i=51 then 1 else 0 end,
       (i=1)::int,(i=1)::int,(i=1)::int,'synthetic-v1' from qa_plans order by i;
insert into import_item(run_id,plan_number,version,plan_year,outcome,note,source)
select :run_id,num,2,yr,'quarantine','Учебный пример повреждённой формы','synthetic-v1'
from qa_plans where i=51;
insert into quarantine_case(plan_number,version,category,strategy,detail,last_run)
select num,2,'Форма','Проверка архива','Учебный пример без повторной загрузки',:run_id
from qa_plans where i=51;
insert into monitor_scope(plan_year,state) values (2026,'building'),(2027,'building');

-- Убеждаемся до COMMIT, что исключения не попали в каталог, а второй код
-- не удвоил финансирование. Нулевые и неизвестные суммы различаются.
do $verify$
declare
    summary record;
begin
    select count(*) n, count(*)-count(amount) missing, sum(amount) total into summary
    from position p join plan a on a.number=p.plan_number and a.current_version=p.version
    join plan_version v using(plan_number,version)
    where a.law='44' and v.region='61' and not a.stale
        and p.kind='ordinary' and p.cancelled is not true;
    if summary.n<>1000 or summary.missing<>20 or summary.total<>1468999.95
        or (select count(*) from position)<>1005 then
        raise exception 'Не совпал контрольный итог S';
    end if;
    raise notice 'S: % строк, без суммы %, всего % руб.', summary.n,summary.missing,summary.total;
end $verify$;
commit;
"""


def positions():
    """Первые шесть строк фиксированы. Остальные названия и диапазоны взяты из описания опыта."""
    sample = json.loads((HERE / "synthetic.json").read_text(encoding="utf-8"))
    vectors = json.loads((HERE / "vectors.json").read_text(encoding="utf-8"))
    demo = sample["demo"]
    titles = vectors["passages"]
    if (sample["origin"] != "synthetic" or sample["version"] != "synthetic-v1"
            or demo["planRange"] != [1, 50] or demo["perPlan"] != 20
            or demo["range"] != [len(titles) + 1, 1000] or len(titles) != 6):
        raise ValueError("Ожидалось закреплённое описание набора S")
    if any(sample["experiment"][part][0] <= 52 for part in ("train", "validation", "test")):
        raise ValueError("Пересечение планов S и эксперимента")
    for n in range(1, 1001):
        plan = (n-1) // demo["perPlan"] + 1
        number = (n-1) % demo["perPlan"] + 1
        title = titles[n-1] if n <= len(titles) else demo["rest"].format(i=n)
        # Первые примеры разделяют 2026 год плана и 2027 год позиции.
        year = 2027 - plan % 2 + int(n % 3 != 0)
        amount = None if n % 50 == 0 else ("0.00" if n == 49 else f"{1000+n}.05")
        code = {1: "71.12.1", 2: "71.120", 3: None, 4: "71.12", 5: "42.21", 6: "35.30"}.get(n, "17.23")
        yield f"{plan:018}", 1, f"{n:036}", f"{number:04}", title, year, amount, "ordinary", False, code

    # Повтор названий здесь не должен влиять на контрольные места и сумму.
    yield f"{1:018}", 0, f"{1:036}", "0001", titles[0], 2026, "950.00", "ordinary", False, None
    for extra, kind in enumerate(("special", "unknown", "ordinary"), 1):
        yield (f"{1:018}", 1, f"{1000+extra:036}", f"{20+extra:04}", titles[0], 2027,
               "320.00", kind, kind == "ordinary", None)
    yield f"{51:018}", 1, f"{1004:036}", "0001", titles[1], 2027, "750.00", "ordinary", False, None


def sql():
    """Весь поток формируется до вывода. Данные не интерполируются в SQL."""
    data = io.StringIO()
    writer = csv.writer(data, lineterminator="\n")
    for row in positions():
        if any(c in row[4] for c in "\r\n\x00"):
            raise ValueError("Название выходит за пределы строки COPY")
        writer.writerow((*row[:8], str(row[8]).lower(), row[9]))
    return BEGIN + data.getvalue() + END


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dataset", choices=["S"], required=True)
    parser.parse_args()
    sys.stdout.buffer.write(sql().encode("utf-8"))
