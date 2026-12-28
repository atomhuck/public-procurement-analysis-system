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

def cells(values):
    return "<tr>" + "".join(f"<td>{value}</td>" for value in values) + "</tr>"


def test_confirmed_empty():
    head = HTML.split("<tr><td>0001")[0]
    numbered = cells(range(1, 15))
    total = cells(["Всего для осуществления закупок,"] + ["0.00"] * 5)
    assert parse(head + numbered + total, 2026)[0] == []
    for malformed in (total, numbered, numbered + cells(["?"]) + total,
                      numbered + total.replace("0.00", "", 1), numbered + total.replace("0.00", "1", 1)):
        with pytest.raises(ValueError):
            parse(head + malformed, 2026)


def test_identical_pair_must_reconcile_every_period():
    head = HTML.split("<tr><td>0001")[0]
    row = cells(["0001", "1"*36, "36.00", "Вода", "Водоснабжение", 2026, 12, 10, 2, 0, 0, "нет", "", ""])
    total = cells(["Всего для осуществления закупок,", 24, 20, 4, 0, 0])
    items, _ = parse(head + row + row + total, 2026)
    assert len(items) == 1 and items[0]["amounts"] == [24, 20, 4, 0, 0]
    assert "12.00" in items[0]["basis"]
    for tail in (row + row + total, row.replace("Вода", "Воды") + total,
                 row + total.replace(">20<", ">10<"), row + total.replace(">4<", "><")):
        with pytest.raises(ValueError):
            parse(head + row + tail, 2026)
