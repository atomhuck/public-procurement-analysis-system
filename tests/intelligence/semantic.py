"""SC-01 на полном учебном S или проверка отключения модели на том же стенде."""
import argparse
from http.cookiejar import CookieJar
import json
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import build_opener, HTTPCookieProcessor, ProxyHandler, Request

from legacy import LocalOnly

ORIGIN = "http://127.0.0.1:18300"
API = ORIGIN + "/api/v1/"


def inspect(outage):
    fixtures = json.loads(Path(__file__).with_name("vectors.json").read_text(encoding="utf8"))
    opener = build_opener(ProxyHandler({}), LocalOnly(), HTTPCookieProcessor(CookieJar()))

    def read(path, body=None):
        data = json.dumps(body).encode() if body else None
        req = Request(API + path, data=data, headers=headers if data else {})
        with opener.open(req, timeout=8) as response:
            if data and "no-store" not in response.headers["Cache-Control"]:
                raise ValueError("Разрешено кэширование")
            return json.load(response)

    headers = {"Origin": ORIGIN, "X-CSRF-Token": read("csrf")["token"], "Content-Type": "application/json"}
    body = {"query": fixtures["query"], "mode": "semantic"}
    state = read("search/status")
    if outage:
        try:
            read("search", body)
        except HTTPError as exc:
            if exc.code == 503 and state["state"] == "unavailable" and json.load(exc)["code"] == "search_unavailable":
                return {"outage": True, "status": 503}
            raise
        raise ValueError("Ожидался отказ модели")
    if state["state"] != "ready" or state["indexed"] != 1000:
        raise ValueError("Нужен готовый набор S")
    keys, ranks = set(), {}
    for page in range(1, 41):
        result = read("search", dict(body, page=page))
        if (result["effectiveMode"] != "M2" or result["hasNext"] != (page < 40)
                or len(result["items"]) != 25 or result["summary"]["total"] != "1468999.95"):
            raise ValueError("Изменились режим, число результатов или сумма")
        body["snapshot"] = result["snapshot"]
        for item in result["items"]:
            keys.add(item["key"])
            if item["rank"] != len(keys):
                raise ValueError("Повтор позиции или ошибка ранга")
            title = item["position"]["title"]
            if title in fixtures["passages"]:
                ranks[title] = item["rank"]
    places = [ranks.get(t) for t in fixtures["passages"]]
    if None in places or places[0] > 10 or places[0] >= places[-1]:
        raise ValueError(places)
    return {"places": places, "size": len(keys), "encoder": result["versions"]["encoder"]}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--outage", action="store_true")
    print(json.dumps(inspect(parser.parse_args().outage)))
