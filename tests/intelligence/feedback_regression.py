"""Сверка побочных эффектов на маркированном S. Адреса и список таблиц закрыты."""
from http.cookiejar import CookieJar
import json
import subprocess
from urllib.request import build_opener, HTTPCookieProcessor, ProxyHandler, Request
from uuid import uuid4

from legacy import LocalOnly
from semantic import API, ORIGIN


def manifest():
    tables = ("subscription", "notification", "notification_reason", "favorite",
              "quarantine_case", "quarantine_review", "position_event")
    sql = """
        begin read only;
        do $$
        begin
            if current_database() <> 'procurement_qa30' or
                (select name from demo_guard.marker) is distinct from 'synthetic-only'
            then raise exception 'Wrong stand'; end if;
        end $$;
    """
    for name in tables:
        sql += f"""
            select '{name}',count(*),md5(coalesce(string_agg(to_jsonb(t)::text,'|' order by to_jsonb(t)::text),''))
            from {name} t;
        """
    sql += "commit;"
    return subprocess.check_output([
        "docker", "exec", "-i", "procurement-qa30-db-1", "psql", "-XAtq", "-v", "ON_ERROR_STOP=1",
        "-U", "postgres", "-d", "procurement_qa30"
    ], input=sql.encode())


def verify():
    before = manifest()
    opener = build_opener(ProxyHandler({}), LocalOnly(), HTTPCookieProcessor(CookieJar()))
    with opener.open(API + "csrf", timeout=5) as response:
        csrf = json.load(response)["token"]

    def send(path, data, revision=None):
        headers = {"Content-Type": "application/json", "Origin": ORIGIN, "X-CSRF-Token": csrf}
        if revision is not None:
            headers.update({"Idempotency-Key": str(uuid4()), "If-Match": str(revision)})
        req = Request(API + path, data=json.dumps(data).encode(), headers=headers,
                      method="PUT" if revision is not None else "POST")
        with opener.open(req, timeout=8) as response:
            return json.load(response)

    query = {"query": "Учебная проверка " + str(uuid4()), "profile": "schemes",
             "filters": {"okpdPrefix": "71.12.1"}}
    result = send("search", dict(query, mode="hybrid"))
    if result["summary"]["positions"] != 1 or result["coverage"]["eligible"] != 1:
        raise ValueError("Ожидался учебный набор S")
    item = result["items"][0]
    target = "search/feedback/" + item["position"]["id"]
    for i, (value, star) in enumerate([("suitable", True), ("suitable", False), ("unsuitable", False),
                                      ("uncertain", False), ("clear", False)]):
        saved = send(target, {"contextToken": item["contextToken"], "value": value, "priority": star}, i)
        if saved["revision"] != i + 1 or saved["value"] != value or saved["priority"] != star:
            raise ValueError("Нарушена последовательность")
    if send("search/reviews", dict(query, state="rated"))["items"]:
        raise ValueError("Оценка сохранилась после сброса")
    if before != manifest():
        raise ValueError("Изменения за пределами оценок")
    print("5 revisions, 7 unchanged tables")


if __name__ == "__main__":
    verify()
