"""A14. Контрольные значения относятся только к архиву от 25 декабря 2026 года."""
import hashlib
import json
from urllib.parse import urlencode
from urllib.request import build_opener, ProxyHandler, HTTPCookieProcessor, Request

ORIGIN = "http://127.0.0.1:18085"
API = ORIGIN + "/api/v1/"
client = build_opener(ProxyHandler({}), HTTPCookieProcessor())


def catalog(**filters):
    url = API + "catalog?" + urlencode(filters)
    with client.open(url, timeout=10) as response:
        return json.load(response)


def compare_preview(conditions):
    """A06. Сверяем каждую страницу через независимые REST-запросы без записи правил."""
    with client.open(API + "csrf", timeout=10) as response:
        token = json.load(response)["token"]
    seen = set()
    for page in range(1, 100):
        result = catalog(**conditions, page=page)
        request = Request(API + f"subscriptions/preview?page={page}",
                          data=json.dumps({"conditions": conditions}).encode(),
                          headers={"Content-Type": "application/json", "Origin": ORIGIN, "X-CSRF-Token": token})
        with client.open(request, timeout=10) as response:
            preview = json.load(response)
        ids = [row["id"] for row in result["items"]]
        assert ids == [row["id"] for row in preview["items"]]
        assert result["summary"]["positions"] == preview["count"]
        assert result["hasNext"] == preview["hasNext"]
        seen.update(ids)
        if not result["hasNext"]:
            assert len(seen) == preview["count"]
            print("A06 OK", conditions, len(seen), page)
            return
    raise AssertionError("Пагинация не завершилась")


def check():
    data = catalog()
    assert data["summary"] == dict(positions=1166, customers=36, total="9120040814.25", missing=0)
    assert data["coverage"]["plans"] == 40
    assert {r["plannedYear"]: r["quantity"] for r in data["years"]} == {
        2026: 599, 2027: 325, 2028: 153, 2029: 89,
    }
    sample = catalog(q="теплоснабж")
    assert len(sample["items"]) == 20 and not sample["hasNext"]
    # SHA-256 отсортированных строк экспертного листа без завершающего перевода строки.
    keys = ("planNumber", "version", "number", "plannedYear", "amount")
    rows = sorted("|".join(str(row[key]) for key in keys) for row in sample["items"])
    digest = hashlib.sha256("\n".join(rows).encode()).hexdigest()
    assert digest == "f3aaedc9a811c1593e2f50d394d61d642453f52b577735cf8ae06db751590ac7"
    assert sample["summary"]["total"] == "129610351.91"
    for profile in ("schemes", "gis"):
        match = catalog(q="теплоснабж", profile=profile)
        assert match["summary"]["positions"] == 1
        row = match["items"][0]
        assert (row["planNumber"], row["number"], row["amount"]) == (
            "202703583003929002", "0002", "26092000.00",
        )
    for profile in ("design", "schemes", "geo", "gis", "eco"):
        compare_preview({"profile": profile})
    compare_preview({"q": "поставк", "year": "2027", "minAmount": "100", "maxAmount": "100000000"})
    compare_preview({"customerId": row["customerId"], "q": "теплоснабж", "profile": "gis",
                     "exclude": "ремонт", "minAmount": "26092000", "maxAmount": "26092000"})
    print("A14 OK", data["summary"], sample["summary"], digest)


if __name__ == "__main__":
    check()
