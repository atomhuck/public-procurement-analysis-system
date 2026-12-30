import unittest

from intelligence.manifest import verify_report
from intelligence.dataset import digest


class OfflineReportTest(unittest.TestCase):
    def test_require_exact_product_and_consistency(self):
        rows=[{"profile":p,"method":f"M{i}","status":"insufficient","reason":"no labels"}
              for p in ("design","schemes","geo","gis","eco") for i in range(1,7)]
        verify_report(rows,digest(rows))
        for bad in [rows[:-1],rows[:-1]+rows[:1],[dict(rows[0],profile="other")]+rows[1:]]:
            with self.assertRaises(ValueError):
                verify_report(bad,digest(bad))
        with self.assertRaises(ValueError):
            verify_report(rows,"changed")
