"""A15. Изолированные проверки сбора без браузера, внешней сети, файлов и подключений к БД.

Из корня проекта с зависимостями collector/requirements.txt выполнить
python -B -m unittest discover -s tests/intelligence -p test_isolated_ingest.py
"""

from contextlib import nullcontext
from datetime import datetime
from types import SimpleNamespace
import unittest
from unittest.mock import MagicMock, Mock, patch

from collector.src import cli, eis, pacing, registry, remediation


def card(i):
    """Карточка сохранённой описи. Адреса используются только при разборе полей."""
    number = f"{i:018}"
    return dict(number=number, version=2, year=2027, region="61", org="123",
                customer="Учебный заказчик", fetched="2026-12-01T10:00:00Z",
                card=eis.BASE + f"pg2020/general-info.html?plan-number={number}&version=2",
                url=eis.BASE + f"os/printForm/view.html?printFormId={i}")


FORM = f"""на 2027 финансовый год Идентификационный код закупки Наименование объекта закупки
<table>
<tr><td>Полное наименование</td><td>Учебный заказчик</td><td>ИНН</td><td></td></tr>
<tr><td>0001</td><td>{'1' * 36}</td><td>71.12</td><td></td><td>Схема теплоснабжения</td>
<td>2027</td><td>100</td><td>100</td><td>0</td><td>0</td><td>0</td></tr>
<tr><td>Всего для осуществления закупок</td><td>100</td><td>100</td><td>0</td><td>0</td><td>0</td></tr>
</table>"""


class IsolatedIngestTest(unittest.TestCase):
    def setUp(self):
        for target in ("socket.socket.connect", "collector.src.eis.sync_playwright", "psycopg.connect"):
            self.enterContext(patch(target, side_effect=AssertionError("Внешнее соединение запрещено")))
        self.enterContext(patch.object(pacing, "feedback", pacing.Feedback()))
        self.enterContext(patch.object(cli, "snapshot", side_effect=AssertionError("Запись на диск запрещена")))

    def test_disconnect_retries_reserve_slots_and_restart_keeps_last_slot(self):
        """Разрыв и HTTP 503 не дают бесплатного слота. После перезапуска отсчёт не обнуляется."""
        self.enterContext(patch.object(pacing.Path, "read_text", return_value="1"))
        db = MagicMock()
        starts = []
        now = 0

        def advance(seconds):
            nonlocal now
            now += seconds

        def execute(sql, params):
            if "for update" in sql:
                self.assertIn("next_allowed", sql)
                self.assertEqual(params, (60,))
                remaining = max(0, starts[-1][0] + 60 - now) if starts else 0
                return Mock(fetchone=lambda: (remaining,))
            self.assertIn("insert into request_log", sql)
            self.assertEqual(params[:2], (60, 60))
            starts.append((now, params[2]))

        def gate():
            pacing.reserve(db, 8, "Форма", advance)

        db.execute.side_effect = execute
        load = Mock(side_effect=[TimeoutError(), (503, "", 0), (200, FORM, 0)])
        self.assertEqual(pacing.fetch(gate, load, advance), FORM)
        advance(7)
        pacing.reserve(db, 9, "Реестр", advance)
        self.assertEqual(starts, [(0, 8), (60, 8), (180, 8), (240, 9)])
        for status in (403, 429):
            denied = Mock(return_value=(status, "", 0))
            with self.assertRaises(pacing.Blocked):
                pacing.fetch(gate, denied, advance)
            denied.assert_called_once()

    def test_lock_and_source_pause_do_not_spend_quarantine_attempts(self):
        """Общий замок и пауза источника проверяются до регистрации запроса."""
        for lock, ready in ((False, None), (True, False)):
            with self.subTest(lock=lock, ready=ready):
                db = MagicMock()
                db.execute.return_value.fetchall.return_value = [(card(1)["number"], 2, 0, 0)]
                db.execute.return_value.fetchone.side_effect = [(lock,), (ready,)]
                with self.quarantine_window(), patch.object(remediation, "browser") as browser:
                    self.assertEqual(remediation.refetch(db, "candidates"), 300)
                    browser.assert_not_called()
                calls = db.execute.call_args_list
                self.assertEqual(len(calls), 3 if lock else 2)
                self.assertIn("pg_try_advisory_lock(610044)", calls[1].args[0])
                if lock:
                    self.assertIn("not blocked", calls[2].args[0])
                db.transaction.assert_not_called()

    def quarantine_window(self):
        """Фиксированное полуденное окно вдали от времени суточного обхода."""
        env = {"QUARANTINE_FETCH": "1", "MONITOR_ZONE": "UTC", "MONITOR_TIME": "02:00"}
        clock = Mock(now=Mock(return_value=datetime(2026, 12, 1, 12)))
        return patch.multiple(remediation, os=Mock(getenv=env.get), datetime=clock)

    def test_four_quarantine_attempts_are_reserved_before_failed_requests(self):
        """После 15 минут, 1 часа, 6 и 24 часов пятая загрузка не назначается."""
        db = MagicMock()
        meta = card(1)
        key = (meta["number"], meta["version"], meta["year"], meta["url"])
        remediation.save_case(db, key, 7, "retry", "Обрыв HTML")
        self.assertEqual(db.execute.call_args.args[1][-2:], (True, 900))
        self.assertIn("attempts<4", db.execute.call_args.args[0])

        def disconnected(*args):
            sql, params = db.execute.call_args.args
            self.assertIn("attempts=attempts+1", sql)
            self.assertEqual(params, (8 + attempt, delay, *key[:2]))
            raise TimeoutError("Разрыв соединения")

        with self.quarantine_window(), patch.object(remediation, "browser", return_value=nullcontext(None)), \
                patch.object(remediation, "page_html", side_effect=disconnected) as fetch:
            for attempt, delay in enumerate((3600, 21600, 86400, None)):
                # До срока осталась одна секунда. Запрос и резервирование преждевременны.
                db.execute.side_effect = [Mock(fetchall=lambda: [(*key[:2], attempt, 1)])]
                self.assertEqual(remediation.refetch(db, "candidates"), 2)
                self.assertEqual(fetch.call_count, attempt)
                db.execute.side_effect = [
                    Mock(fetchall=lambda: [(*key[:2], attempt, 0)]),
                    Mock(fetchone=lambda: (True,)), Mock(fetchone=lambda: (True,)),
                    [key], Mock(fetchone=lambda: (meta,)), Mock(fetchone=lambda: (8 + attempt,)),
                    None, None, None,
                ]
                self.assertEqual(remediation.refetch(db, "candidates"), 2)
                self.assertEqual(db.execute.call_args_list[-2].args[1][0], "error")
            db.execute.side_effect = [Mock(fetchall=lambda: [])]
            self.assertEqual(remediation.refetch(db, "candidates"), 900)
            self.assertIn("attempts<4", db.execute.call_args.args[0])
            self.assertEqual(fetch.call_count, 4)

    def test_resume_from_inventory_skips_committed_form_without_search_index(self):
        """Имитируем только очередь v1. У сборщика нет доступа к таблицам индекса и службе поиска."""
        first, second = card(1), card(2)
        cards = [first, second]
        known, packets, recorded = {}, [], []
        db = Mock(autocommit=True)

        def execute(sql, params):
            self.assertNotRegex(sql, r"(?i)search_|semantic\.|embedding")
            if "from registry_progress" in sql:
                return Mock(fetchone=lambda: (7, 2, 2, True, None, 2))
            if "from registry_card" in sql:
                self.assertEqual(params, (7, 2027))
                return Mock(fetchall=lambda: [(m["number"], 2, m, known.get(m["number"])) for m in cards])
            if "update import_run set current_plan" in sql:
                return None
            if "select current_version from known_plans" in sql:
                return Mock(fetchone=lambda: (known.get(params[0]),))
            if "insert into import_item" in sql:
                recorded.append((params[1], params[4]))
                return None
            if "select submit_intake" in sql:
                packets.append(params[0].obj)
                return None
            if "from intake_state" in sql:
                body = packets[-1]
                self.assertEqual(params, (body["deliveryId"],))
                if body["type"] == "revisionSeen":
                    return Mock(fetchone=lambda: ("observed", ""))
                self.assertEqual(body["type"], "snapshot")
                known[body["planNumber"]] = body["revision"]
                return Mock(fetchone=lambda: ("applied", "added"))
            self.fail(f"Вызов вне протокола импорта — {sql}")

        db.execute.side_effect = execute
        options = SimpleNamespace(mode="discover", deadline=1059)
        with patch("time.time", return_value=1000), patch.object(cli, "cached", return_value=None), \
                patch.object(cli, "snapshot") as save, patch.object(cli, "page_html") as fetch:
            fetch.side_effect = [FORM, TimeoutError("Сеть недоступна"), FORM]
            self.assertTrue(cli.process_cards(None, db, 7, options, cards))
            self.assertEqual(known, {first["number"]: 2})
            self.assertEqual(recorded, [(second["number"], "quarantine")])
            options.recovering = 7
            source, saved = registry.backlog(db, options, 2027)
            self.assertEqual(source, 7)
            self.assertTrue(cli.process_cards(None, db, 8, options, saved))
            self.assertEqual(save.call_count, 2)
            self.assertEqual([(c.args[2], c.args[3]) for c in fetch.call_args_list],
                             [(7, first["url"]), (7, second["url"]), (8, second["url"])])
        self.assertEqual(recorded[-1], (first["number"], "skipped"))
        self.assertEqual(known, {first["number"]: 2, second["number"]: 2})
        versions = [b for b in packets if b["type"] == "snapshot"]
        self.assertEqual([(b["runId"], b["planNumber"]) for b in versions],
                         [(7, first["number"]), (8, second["number"])])
        for body in versions:
            self.assertEqual(body["purpose"], "live")
            self.assertEqual(body["snapshot"]["positions"][0]["amount"], "100.00")
