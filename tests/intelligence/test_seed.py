"""Проверка итогового потока psql без БД, сети и подключений к ЕИС."""
import csv
from decimal import Decimal
import io
import json
from pathlib import Path
import subprocess
import sys
import unittest

HERE = Path(__file__).resolve().parent


def generate(dataset="S"):
    return subprocess.run([sys.executable, "-IB", "-X", "utf8", str(HERE / "seed.py"), "--dataset", dataset],
                          capture_output=True, encoding="utf-8")


class SeedTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        result = generate()
        if result.returncode:
            raise AssertionError(result.stderr)
        cls.sql = result.stdout
        data = cls.sql.split("from stdin with (format csv);\n", 1)[1].split("\n\\.\n", 1)[0]
        cls.rows = list(csv.DictReader(io.StringIO(data), fieldnames=(
            "plan", "version", "ikz", "number", "title", "year", "amount", "kind", "cancelled", "code")))
        cls.allowed = [row for row in cls.rows if int(row["plan"]) <= 50 and row["version"] == "1"
                       and row["kind"] == "ordinary" and row["cancelled"] == "false"]

    def test_exact_frozen_titles_and_keys(self):
        titles = json.loads((HERE / "vectors.json").read_text(encoding="utf-8"))["passages"]
        self.assertEqual(len(self.allowed), 1000)
        self.assertEqual([r["title"] for r in self.allowed[:6]], titles)
        for i, row in enumerate(self.allowed, 1):
            self.assertEqual(row["plan"], f"{1 + (i-1)//20:018}")
            self.assertEqual(row["number"], f"{1 + (i-1)%20:04}")
            self.assertEqual(row["ikz"], f"{i:036}")
            if i > 6:
                self.assertEqual(row["title"], f"Поставка канцелярских товаров для учреждения № {i}")

    def test_filters_and_controls(self):
        self.assertEqual(len(self.rows), 1005)
        self.assertTrue(all(int(r["plan"]) <= 51 for r in self.rows))
        self.assertEqual(len({(r["plan"], r["version"], r["ikz"]) for r in self.rows}), 1005)
        self.assertEqual({r["kind"] for r in self.rows}, {"ordinary", "special", "unknown"})
        self.assertTrue(any(r["cancelled"] == "true" for r in self.rows))
        self.assertTrue(any(r["version"] == "0" and r["ikz"] == self.allowed[0]["ikz"] and
                            r["title"] == self.allowed[0]["title"] for r in self.rows))
        self.assertTrue(any(not row["code"] for row in self.allowed))
        self.assertEqual(sum(not row["amount"] for row in self.allowed), 20)
        self.assertTrue(any(row["amount"] == "0.00" for row in self.allowed))
        self.assertEqual(self.allowed[0]["year"], "2027")
        self.assertIn("71.120", {r["code"] for r in self.allowed})
        self.assertIn("71.12.2", self.sql)
        self.assertEqual(sum(Decimal(r["amount"] or 0) for r in self.allowed), Decimal("1468999.95"))

    def test_guard_before_any_write_and_no_side_effects(self):
        sql = self.sql.lower()
        for guard in ("current_database() <> 'procurement_qa30'", "demo_guard.marker", "'synthetic-only'",
                      "pg_try_advisory_xact_lock", "exists (select from plan)", "exists (select from customer)",
                      "exists (select from import_run)", "exists (select from subscription)"):
            self.assertLess(sql.index(guard), sql.index("create temp table"))
        self.assertTrue(sql.startswith("\\set on_error_stop on\nbegin;"))
        self.assertTrue(sql.rstrip().endswith("commit;"))
        for bad in ("insert into subscription", "submit_intake(", "delete from", "truncate ",
                    "insert into notification", "insert into request_log", "https:", "\\connect"):
            self.assertNotIn(bad, sql)
        self.assertIn("insert into quarantine_case", sql)
        self.assertIn("insert into position_track", sql)
        self.assertIn("set local role eis_owner", sql)

    def test_repeat_and_wrong_dataset(self):
        self.assertEqual(generate().stdout, self.sql)
        invalid = generate("real")
        self.assertNotEqual(invalid.returncode, 0)
        self.assertFalse(invalid.stdout)
