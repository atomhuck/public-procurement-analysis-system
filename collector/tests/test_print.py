from pathlib import Path
import pytest
from src.print_form import parse

HTML = (Path(__file__).parent / "fixtures/plan.html").read_text("utf8")


def test_read():
    items, totals = parse(HTML, 2026)
    assert str(totals[0]) == "1020.20"
    assert list(items[0]["codes"]) == ["71.12", "71.13"]
    assert items[1]["kind"] == "special"
    assert items[0]["cancelled"] is None
    changed = HTML.replace("71.12<br>71.13", "").replace("Изыскания", "Отменена")
    assert parse(changed, 2026)[0][0]["kind"] == "unknown"


@pytest.mark.parametrize("bad", [HTML.replace("1020", "1021"), HTML.replace("520.", "521."),
                                 HTML.replace("1"*36, "2"*36), "Проверка браузера"])
def test_quarantine(bad):
    with pytest.raises(ValueError):
        parse(bad, 2026)


def test_explicit_cancellation():
    marked = HTML.replace("Изыскания", "<del>Изыскания</del>")
    assert parse(marked, 2026)[0][0]["cancelled"] is True
