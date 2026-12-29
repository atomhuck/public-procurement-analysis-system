"""Границы допуска и ошибки в первичных отчётах."""
import json
from pathlib import Path
import tempfile
import unittest

import check


class Gates(unittest.TestCase):
    def test_exact(self):
        for critical, lines, branches in [(False, 85, 75), (True, 90, 85)]:
            check.gate([lines, 100, branches, 100], critical)
            check.gate([lines, 100, 0, 0], critical)
            for bad in ([lines - 1, 100, branches, 100], [100, 100, branches - 1, 100]):
                with self.assertRaises(ValueError):
                    check.gate(bad, critical)
        with self.assertRaises(ValueError):
            check.no_drop([1, 2, 1, 3], [1, 2, 1, 2])

    def test_diff(self):
        patch = """--- a/x.py
+++ b/renamed.py
@@ -8,0 +9,2 @@
@@ -45 +47 @@
--- a/y.py
+++ /dev/null
@@ -2 +1,0 @@"""
        self.assertEqual(check.changes(patch), {"renamed.py": {9, 10, 47}})

    def test_integrity(self):
        with self.assertRaises(ValueError):
            check.verify_base({"sha": "latest"})
        for bad in ({}, {"x": {}}, {"other": {1: [1, 1, 1, 1]}}):
            with self.assertRaises(ValueError):
                check.require_files(bad, {"x"})
        with self.assertRaises(FileNotFoundError):
            check.report("backend", Path("missing.xml"))

    def test_tampered_counters(self):
        data = {"sha": check.BASE, "config": check.config(), "layers": {
            "backend": [746, 833, 548, 726], "ops": [48, 169, 8, 52],
            "frontend": [16, 507, 16, 665], "collector": [758, 1143, 297, 488]}}
        data["checksum"] = check.fingerprint(data["layers"])
        check.verify_base(data)
        data["layers"]["backend"][0] -= 1
        with self.assertRaises(ValueError):
            check.verify_base(data)

    def test_reports(self):
        with tempfile.TemporaryDirectory() as work:
            f = Path(work) / "report"
            f.write_text('<report><package name="p"><sourcefile name="A.java">'
                         '<line nr="2" ci="2" cb="1" mb="3"/></sourcefile></package></report>')
            self.assertEqual(check.report("backend", f)["backend/src/main/java/p/A.java"][2], [1, 1, 1, 4])
            f.write_text("SF:src\\a.ts\nDA:5,3\nBRDA:5,0,1,-\nBRDA:5,0,2,6\nend_of_record\n")
            self.assertEqual(check.report("frontend", f)["frontend/src/a.ts"][5], [1, 1, 1, 2])
            f.write_text(json.dumps({"meta": {"branch_coverage": True}, "files": {"ops\\a.py": {
                "executed_lines": [2], "missing_lines": [3], "executed_branches": [[2, 3]],
                "missing_branches": [[2, -1]]}}}))
            rows = check.report("ops", f)["ops/a.py"]
            self.assertEqual(check.total(rows.values()), [1, 2, 1, 2])
            self.assertEqual(rows[3], [0, 1, 0, 0])
