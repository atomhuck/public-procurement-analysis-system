"""Контрольные пары создаются из синтетических ячеек, без сети."""
import json
from pathlib import Path
from src.snapshot_adapter import adapt


def sample(version):
    meta = dict(year=2027, version=version, region="61", number="000000000000000001",
                org="123", customer="Учебный заказчик", fetched="2026-12-01T10:00:00Z",
                card="https://zakupki.gov.ru/", url="https://zakupki.gov.ru/?printFormId=1")
    rows = ["на 2027 финансовый год Идентификационный код закупки Наименование объекта закупки Всего",
            "<table><tr><td>Полное наименование</td><td>Учебный заказчик</td><td>ИНН</td><td></td></tr>"]
    for i in range(1, 103 if version else 101):
        title = "Разработка схемы теплоснабжения и ГИС" if i == 101 else f"Работы {i}"
        a,b = (0,200) if version and i == 1 else (i*100,0)
        cells = [f"{i:04}", f"{i:036}", "71.12", "", title, 2027, a+b, a, b, 0, 0]
        rows.append("<tr>"+"".join(f"<td>{x}</td>" for x in cells)+"</tr>")
    totals = [525400,525200,200,0,0] if version else [505000,505000,0,0,0]
    rows.append("<tr><td>Всего для осуществления закупок</td>"+
                "".join(f"<td>{x}</td>" for x in totals)+"</tr></table>")
    return adapt(meta, "".join(rows), 1)


def test_real_parser():
    for version in (0,1):
        message = sample(version)
        snapshot = message["snapshot"]
        assert len(snapshot["positions"]) == 100+2*version
        assert snapshot["positions"][0]["payments"]["2028"] == ("200.00" if version else "0.00")
        assert message["deliveryId"] != sample(version)["deliveryId"]
        path = Path(__file__).parents[2]/"backend/src/test/resources/snapshots"/f"html-{version}.json"
        if path.exists():
            assert json.loads(path.read_text("utf8")) == snapshot
