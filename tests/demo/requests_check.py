"""A10. Реальная БД и разбор реестра, сетевой транспорт заменён записью URL."""
from argparse import Namespace
from contextlib import nullcontext
import json
from unittest.mock import patch

import psycopg
from src import cli, eis


def registry():
    """Первая форма известна из baseline, вторая требует загрузки."""
    rows = ['<div class="search-results__total">2</div>']
    for i in (1, 2):
        number = f"{i:018}"
        rows.append(f"""<div class="search-registry-entry-block">
          44-ФЗ Размещено Финансовый год планирования 2027
          <a href="signview/listModal?planNumber={number}&version=0"></a>
          <a href="os/printForm/view.html?printFormId={i}"></a>
          <a href="pg2020/general-info.html?plan-number={number}"></a>
          <a href="?organizationCode=123">Заказчик</a></div>""")
    return "".join(rows)


def trace(db):
    urls = []

    def fetch(page, connection, run, url, label):
        urls.append(url)
        return registry() if url == eis.search_url(2027) else "fixture"

    run = db.execute("insert into import_run(mode) values ('discover') returning id").fetchone()[0]
    args = Namespace(mode="discover", years=[2027], max_pages=None, max_plans=None)
    with (patch.object(cli, "browser", return_value=nullcontext(None)),
          patch.object(eis, "page_html", fetch), patch.object(cli, "page_html", fetch),
          patch.object(cli, "cached", return_value=None), patch.object(cli, "snapshot"),
          patch.object(cli, "publish", return_value="fixture"),
          patch.object(cli, "signal", side_effect=lambda *a, **kw: "closed" if a[3] == "scopeClosed" else "observed")):
        cli.online(db, run, args)
    assert urls == [eis.search_url(2027), eis.BASE + "os/printForm/view.html?printFormId=2"], urls
    return urls


if __name__ == "__main__":
    with psycopg.connect() as conn:
        assert conn.info.dbname == "procurement_demo"
        assert conn.execute("select name from demo_guard.marker").fetchall() == [("synthetic-only",)]
        print(json.dumps(trace(conn)))
        conn.rollback()  # Пробный запуск не попадает в журнал демонстрации.
