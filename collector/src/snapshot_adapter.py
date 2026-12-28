"""Перевод целой печатной формы в контракт v1 без решений о публикации."""
from hashlib import sha256
from uuid import uuid4
from urllib.parse import urlsplit, parse_qs

from .print_form import parse


def rubles(value):
    return None if value is None else format(value, "f")


def adapt(meta, html, run, purpose="live", method="discover", delivery_id=None, *, parser=parse):
    """Пустые периоды сохраняются. Повтор транспорта использует прежний пакет целиком."""
    m = dict(meta)
    digest = sha256(html.encode("utf8")).hexdigest()
    if digest != m.get("sha256", digest):
        raise ValueError("Контрольная сумма формы изменилась")
    year = m["year"]
    rows, totals = parser(html, year, m)
    periods = [str(year+i) for i in range(3)] + ["later"]
    positions = [dict(number=r["number"], ikz=r["ikz"], externalId=None, title=r["title"],
                      plannedYear=r["year"], kind=r["kind"], cancelled=r["cancelled"],
                      codes=r["codes"], basis=r["basis"], amount=rubles(r["amounts"][0]),
                      payments=dict(zip(periods, map(rubles, r["amounts"][1:]), strict=True)))
                 for r in rows]
    key = dict(law="44", region=m["region"], planNumber=m["number"], revision=m["version"], planYear=year)
    customer = dict(key="org:"+m["org"], name=m["customer"], inn=m["inn"], kpp=m.get("kpp"))
    snapshot = dict(**key, full=True, publishedDate=m.get("published"), customer=customer,
                    positions=positions, totals=list(map(rubles, totals)))
    return dict(**key, schemaVersion=1, deliveryId=str(delivery_id or uuid4()), runId=run,
                purpose=purpose, type="snapshot", source="eis", method=method, fetchedAt=m["fetched"],
                cardUrl=m["card"], printUrl=m["url"], sha256=digest, snapshot=snapshot,
                sourceId=parse_qs(urlsplit(m["url"]).query)["printFormId"][0])
