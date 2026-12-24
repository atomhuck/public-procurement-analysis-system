"""Атомарная публикация только сверенных редакций."""
import hashlib
import json
from collections import Counter
from psycopg.types.json import Jsonb
from .print_form import parse


def record(db, run, m, outcome, note="", items=()):
    counts = Counter("cancelled" if x["cancelled"] else x["kind"] for x in items)
    db.execute("""insert into import_item(run_id,plan_number,version,outcome,note,source,
                  ordinary,special,unknown,cancelled) values (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
               (run, m["number"], m["version"], outcome, note, m["url"],
                counts["ordinary"], counts["special"], counts["unknown"], counts["cancelled"]))
    return outcome


def publish(db, run: int, m: dict, html: str) -> str:
    """Сбой новой редакции скрывает устаревшие сведения, сохраняя их для аудита."""
    try:
        items, totals = parse(html, m["year"], m)
        with db.transaction():
            return persist(db, run, m, items, totals)
    except ValueError as err:
        with db.transaction():
            db.execute("update plan set stale=true where number=%s and current_version<%s",
                       (m["number"], m["version"]))
            return record(db, run, m, "quarantine", str(err))


def persist(db, run, m, items, totals):
    key = m["number"], m["version"]
    content = [m["customer"], m["inn"], m.get("kpp"), m["year"], items, totals]
    digest = hashlib.sha256(json.dumps(content, sort_keys=True, default=str).encode()).hexdigest()
    db.execute("insert into plan(number) values (%s) on conflict do nothing", key[:1])
    current, = db.execute("select current_version from plan where number=%s for update", key[:1]).fetchone()
    old = db.execute("select digest from plan_version where plan_number=%s and version=%s", key).fetchone()
    if old:
        if old[0] != digest:
            raise ValueError("Разные сведения в одной редакции")
        db.execute("update plan_version set checked=now() where plan_number=%s and version=%s", key)
        return record(db, run, m, "skipped", "Редакция уже проверена")
    if current is not None and current > key[1]:
        return record(db, run, m, "skipped", "Уже есть более новая редакция")
    identity = "org:" + m["org"]
    db.execute("insert into customer(identity_key) values (%s) on conflict do nothing", (identity,))
    db.execute("""insert into plan_version(plan_number,version,customer_id,customer_name,inn,kpp,
                  region,plan_year,published,card_url,print_url,digest,totals,fetched)
                  values (%s,%s,(select id from customer where identity_key=%s),%s,%s,%s,
                  %s,%s,%s,%s,%s,%s,%s,%s)""",
               (*key, identity, m["customer"], m["inn"], m.get("kpp"), m["region"], m["year"],
                m["published"], m["card"], m["url"], digest,
                Jsonb([str(n) if n is not None else None for n in totals]), m["fetched"]))
    with db.cursor() as cur:
        cur.executemany("""insert into position(plan_number,version,ikz,number,title,planned_year,
                        amount,kind,cancelled,basis) values (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
                        [(*key, x["ikz"], x["number"], x["title"], x["year"], x["amounts"][0],
                          x["kind"], x["cancelled"], x["basis"]) for x in items])
        ids = dict(cur.execute("select ikz,id from position where plan_number=%s and version=%s", key).fetchall())
        cur.executemany("insert into position_code values (%s,%s,%s)",
                        [(ids[x["ikz"]], code, name) for x in items for code, name in x["codes"].items()])
        periods = [str(m["year"] + i) for i in range(3)] + ["later"]
        cur.executemany("insert into payment values (%s,%s,%s)",
                        [(ids[x["ikz"]], period, amount) for x in items
                         for period, amount in zip(periods, x["amounts"][1:])])
    db.execute("update plan set current_version=%s,stale=false where number=%s", key[::-1])
    return record(db, run, m, "updated" if current is not None else "added", items=items)
