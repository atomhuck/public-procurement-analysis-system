"""Неверное окружение не должно получить даже команду заполнения."""
from unittest import TestCase
import scale


class Guard(TestCase):
    def test_isolation(self):
        for invalid in ("procurement-live", "procurement-qa21", "db", ""):
            with self.assertRaises(ValueError):
                scale.verify(invalid, "procurement_demo", "synthetic-only", True, True)
        for args in [("postgres", "synthetic-only", True, True),
                     ("procurement_demo", "", True, True),
                     ("procurement_demo", "synthetic-only", False, True),
                     ("procurement_demo", "synthetic-only", True, False)]:
            with self.assertRaises(ValueError):
                scale.verify(scale.HOST, *args)
        scale.verify(scale.HOST, "procurement_demo", "synthetic-only", True, True)
