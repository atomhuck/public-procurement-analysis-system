"""Воспроизводим границу 20 страниц без обращения к ЕИС."""
from types import SimpleNamespace
from urllib.parse import parse_qs, urlsplit
import pytest
from bs4 import BeautifulSoup
from src import eis, registry


def args():
    return SimpleNamespace(mode="discover", years=[2026], max_pages=None, max_plans=None, max_new=None)


def test_counts_and_empty_page():
    assert registry.total(BeautifulSoup('<div class="search-results__total">более 4&nbsp;900 записей</div>', "lxml")) == (None, 4901)
    assert eis.extract_cards("<p>Поиск не дал результатов</p>") == []
    with pytest.raises(ValueError):
        eis.extract_cards("<p>Сервис недоступен</p>")


def test_open_dates_and_hidden_pages(monkeypatch):
    # Все 1003 плана размещены в один день предыдущего календарного года.
    calls = []
    data = []

    def fetch(page, db, run, url, purpose):
        query = parse_qs(urlsplit(url).query)
        calls.append(query)
        idx = int(query["pageNumber"][0])
        if query.get("publishDateFrom") == ["30.12.2025"] or query.get("publishDateTo") == ["28.12.2025"]:
            data.clear()
            return "<p>Поиск не дал результатов</p>"
        data[:] = [dict(number=str(i), version=1, year=2026, customer="X", placed="2025-12-29")
                   for i in range((idx-1)*50, min(idx*50,1003))]
        return '<div class="search-results__total">более 1 000 записей</div>'

    monkeypatch.setattr(eis, "page_html", fetch)
    monkeypatch.setattr(eis, "extract_cards", lambda html: data.copy())
    options = args()
    assert len(eis.discover(None,None,1,options)) == 1003
    assert any(q["pageNumber"] == ["21"] for q in calls)
    stats = options.coverage[2026]
    assert stats["minimum"] == 1001 and stats["expected"] is None
    assert stats["exhausted"] and "warning" not in stats


def test_partial_counter_and_repeat(monkeypatch):
    monkeypatch.setattr(eis,"page_html",lambda *a: '<div class="search-results__total">51 запись</div>')
    monkeypatch.setattr(eis,"extract_cards",lambda html: [
        dict(number=str(n), year=2026, customer="X", version=0) for n in range(50)])
    options = args()
    assert len(eis.discover(None,None,1,options)) == 50
    assert options.coverage[2026]["warning"] == "Повтор страницы"
    assert not options.coverage[2026]["exhausted"]


def test_full_year_split_and_reconciliation(monkeypatch):
    """Модель 4923 планов. Повторный обход должен дать тот же набор пар номер/версия."""
    from datetime import date, datetime, timedelta

    plans = [dict(number=str(i), version=i % 5, customer="X", year=2026,
                  placed=(date(2025,12,16) + timedelta(days=i % 40)).isoformat())
             for i in range(4923)]
    result = []
    calls = []

    def fetch(page, db, run, url, purpose):
        q = parse_qs(urlsplit(url).query)
        calls.append(q)
        start = (int(q["pageNumber"][0])-1)*50
        lo, hi = [datetime.strptime(q.get("publishDate"+key, [default])[0], "%d.%m.%Y").date().isoformat()
                  for key,default in (("From","01.01.1900"),("To","31.12.2099"))]
        selected = [p for p in plans if lo <= p["placed"] <= hi]
        result[:] = selected[start:start+50]
        if not selected:
            return "<p>Поиск не дал результатов</p>"
        n = len(selected)
        count = f"более {(n-1)//100*100}" if n > 1000 else str(n)
        return f'<div class="search-results__total">{count} записей</div>'

    monkeypatch.setattr(eis,"page_html",fetch)
    monkeypatch.setattr(eis,"extract_cards",lambda html: result.copy())
    options = args()
    first = eis.discover(None,None,1,options)
    stats = options.coverage[2026]
    assert stats["minimum"] == 4901 and stats["expected"] == 4923
    assert "warning" not in stats and stats["exhausted"]
    assert {r["number"] for r in first} == {p["number"] for p in plans}
    second = registry.scan(None,None,1,options,2026,{},2)
    assert {k:v["version"] for k,v in second.items()} == {r["number"]:r["version"] for r in first}
    assert all(int(q["pageNumber"][0]) <= 20 for q in calls)
