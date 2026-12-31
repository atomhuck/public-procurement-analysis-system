"""Служебное сообщение с HTTP 200 не должно закрепляться за редакцией плана."""
from types import SimpleNamespace
from unittest.mock import MagicMock, Mock

import pytest

from src import cli, eis, pacing, remediation

NOTICE = ("Служба технической поддержки ГИС ЕИС ЗАКУПКИ сообщает о проведении "
          "<b>регламентных работ</b> в период с 15:00 31.12.2026 до 04:00 04.01.2027 "
          "по московскому времени.")
MAINTENANCE = f"<html><body><p>{NOTICE}</p></body></html>"
SERVER = ("<html><title>Внутренняя ошибка сервера.</title><body>"
          "<table><tr><td>Сервер временно недоступен.</td></tr></table></body></html>")
EMPTY = "<html><head></head><body></body></html>"
CARD = dict(number="1"*18, version=2, year=2027, org="2", url=eis.REGISTRY)


def response(html):
    page = MagicMock()
    page.goto.return_value.status = 200
    page.title.return_value = ""
    page.url = eis.REGISTRY
    page.locator.return_value.count.return_value = 0
    page.content.return_value = html
    return page


@pytest.mark.parametrize("html,reason", [
    (MAINTENANCE, "Регламентные работы ЕИС"),
    (SERVER, "Внутренняя ошибка сервера ЕИС"),
    (EMPTY, "Пустая страница ЕИС"),
    (" ", "Пустая страница ЕИС"),
])
def test_bad_200_does_not_get_saved_or_replayed(tmp_path, monkeypatch, html, reason):
    assert remediation.damaged(html) == reason
    assert remediation.classify(reason) == "Загрузка"
    monkeypatch.setenv("SNAPSHOTS", str(tmp_path))
    folder = tmp_path/CARD["number"]/"2"
    for name in ("a", "b"):
        (folder/name).mkdir(parents=True)
        (folder/name/"manifest.json").touch()
    good = "<title>План</title>"
    monkeypatch.setattr(cli, "local", lambda p: (CARD, html if p.parent.name == "a" else good))
    assert cli.cached(CARD) == (CARD, good)
    monkeypatch.setattr(cli, "local", lambda p: (CARD, html))
    assert cli.cached(CARD) is None

    page, db = response(html), MagicMock()
    db.execute.return_value.fetchone.return_value = None
    monkeypatch.setattr(eis, "reserve", Mock())
    monkeypatch.setattr(eis, "feedback", pacing.Feedback())
    monkeypatch.setattr(pacing, "interval", lambda: 60)
    monkeypatch.setattr(cli, "signal", Mock(return_value="observed"))
    monkeypatch.setattr(cli, "record", Mock())
    monkeypatch.setattr(cli, "snapshot", Mock())
    monkeypatch.setattr(cli, "publish", Mock())
    cli.process_cards(page, db, 1, SimpleNamespace(mode="discover"), [CARD.copy()])
    cli.record.assert_called_once_with(db, 1, CARD, "quarantine", reason)
    cli.snapshot.assert_not_called()
    cli.publish.assert_not_called()
    eis.reserve.assert_called_once()
    page.goto.assert_called_once()
    assert eis.feedback.penalty == 120


def test_registry_unavailable_is_not_zero_results(monkeypatch):
    monkeypatch.setattr(eis, "reserve", Mock())
    monkeypatch.setattr(eis, "feedback", pacing.Feedback())
    with pytest.raises(TimeoutError, match="Регламентные работы"):
        eis.page_html(response(MAINTENANCE), None, 1, eis.REGISTRY, "Реестр")
    eis.reserve.assert_called_once()


@pytest.mark.parametrize("html", [
    "<html><title>План</title><body>Внутренняя ошибка сервера.</body></html>",
    f"<html><body><table><tr><td>Поставка</td><td>{NOTICE}</td></tr></table></body></html>",
    "<html><body>Поиск не дал результатов</body></html>",
    "<html><body>Неизвестный формат документа</body></html>",
])
def test_text_in_a_document_is_not_a_service_page(monkeypatch, html):
    monkeypatch.setattr(eis, "reserve", Mock())
    monkeypatch.setattr(eis, "feedback", pacing.Feedback())
    assert eis.page_html(response(html), None, 1, eis.REGISTRY, "Реестр") == html
    assert remediation.damaged(html) is None


def test_quarantine_rechecks_archive_and_keeps_good_sibling(tmp_path, monkeypatch):
    from src import quarantine

    monkeypatch.setattr(quarantine, "ROOT", tmp_path)
    paths = []
    for name in ("a", "b"):
        folder = tmp_path / (name * 64)
        folder.mkdir()
        (folder / "form.html").touch()
        paths.append(folder / "manifest.json")

    def local(path):
        return dict(CARD, sha256=path.parent.name), MAINTENANCE if path == paths[0] else "план"

    monkeypatch.setattr(quarantine, "local", local)
    monkeypatch.setattr(quarantine, "alternate", Mock(side_effect=AssertionError))
    key = tuple(CARD[k] for k in ("number", "version", "year", "url"))
    with pytest.raises(ValueError, match="Регламентные работы ЕИС"):
        quarantine.prepare(key, paths[:1])
    adapt = Mock(return_value={"snapshot": {"customer": {"inn": "0"*10}, "positions": []}})
    monkeypatch.setattr(quarantine, "adapt", adapt)
    quarantine.prepare(key, paths)
    adapt.assert_called_once()
    assert adapt.call_args.args[1] == "план"
    db = Mock()
    remediation.save_case(db, key, 1, "Сверка", eis.MAINTENANCE)
    assert db.execute.call_args.args[1][-2:] == (True, 900)


def test_refetch_retains_known_reason_without_storing_page(monkeypatch):
    monkeypatch.setenv("QUARANTINE_FETCH", "1")
    monkeypatch.setenv("PILOT_OFFLINE", "0")
    monkeypatch.setattr(remediation, "near_schedule", lambda *args: False)
    monkeypatch.setattr(remediation, "browser", MagicMock())
    monkeypatch.setattr(remediation, "snapshot", Mock())
    monkeypatch.setattr(remediation, "page_html", Mock(side_effect=pacing.ServicePage(eis.SERVER_ERROR)))
    card = dict(CARD, customer="Тест", region="61",
                url=eis.BASE+"os/printForm/view.html?printFormId=1")
    key = tuple(card[k] for k in ("number", "version", "year", "url"))
    db = MagicMock()
    db.execute.side_effect = [
        Mock(fetchall=lambda: [(*key[:2], 0, 0)]),
        Mock(fetchone=lambda: (True,)), Mock(fetchone=lambda: (True,)),
        [key], Mock(fetchone=lambda: (card,)), Mock(fetchone=lambda: (2,)),
        None, None, None,
    ]
    assert remediation.refetch(db, "candidates") == 2
    assert db.execute.call_args.args[1][0] == eis.SERVER_ERROR
    remediation.snapshot.assert_not_called()
