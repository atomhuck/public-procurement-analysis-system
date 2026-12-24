from types import SimpleNamespace
import pytest
from src import eis


def test_filters_and_duplicates(monkeypatch):
    urls = []
    def load(page, db, run, url, purpose):
        urls.append(url)
        return '<a data-pagenumber="2">2</a>'
    monkeypatch.setattr(eis, "page_html", load)
    monkeypatch.setattr(eis, "extract_cards", lambda html: [
        dict(number="1", customer="Администрация", year=2027)])
    args = SimpleNamespace(mode="discover", years=[2027], max_pages=4, max_plans=1)
    assert len(eis.discover(None, None, 1, args)) == 1
    assert len(urls) == 2 and "pageNumber=2" in urls[1]
    assert "recordsPerPage=_50" in urls[0]
    assert "customerPlace=61000000000" in urls[0]
    assert "actualPeriodRangeYearFrom=2027" in urls[0]


def test_foreign_host_and_check_page():
    with pytest.raises(ValueError):
        eis.checked("https://example.org/epz/orderplan/")
    with pytest.raises(ValueError):
        eis.extract_cards("<title>Проверка браузера</title>")


def test_all_pages_without_limits(monkeypatch):
    urls = []

    def load(page, db, run, url, purpose):
        urls.append(url)
        i = len(urls)
        return f'<a data-pagenumber="{i+1}">Далее</a>' if i < 4 else "<div>Конец</div>"

    monkeypatch.setattr(eis, "page_html", load)
    monkeypatch.setattr(eis, "extract_cards", lambda html: [
        dict(number=str(len(urls)*10+i), customer="Заказчик", year=2027) for i in range(10)])
    args = SimpleNamespace(mode="discover", years=[2027], max_pages=None, max_plans=None)
    assert len(eis.discover(None, None, 1, args)) == 40
    assert len(urls) == 4 and "pageNumber=4" in urls[-1]
    assert all("YearFrom=2027" in u and "YearTo=2027" in u for u in urls)
