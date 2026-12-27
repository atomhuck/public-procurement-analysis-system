"""Проверки замены планировщика на управляемых часах без запуска Docker."""
from contextlib import nullcontext
from datetime import datetime, timedelta
from unittest import TestCase
from unittest.mock import patch, call
import collector_window as window


class WindowTest(TestCase):
    def setUp(self):
        self.start = datetime(2026, 12, 28, 1, 55, tzinfo=window.MSK)
        self.config = dict(run=26, candidate="new", previous="old")
        for key in ("log", "now", "idle", "verify", "deploy"):
            mock = patch.object(window, key)
            setattr(self, key, mock.start())
            self.addCleanup(mock.stop)
        self.now.return_value = self.start

    def test_outside_window(self):
        for delta in (-1, 200, 300, 86400):
            self.now.return_value = self.start + timedelta(seconds=delta)
            self.assertFalse(window.switch(self.config, self.start))
        self.deploy.assert_not_called()

    def test_no_interruption(self):
        self.idle.return_value = nullcontext(False)
        with patch.object(window.time, "sleep", side_effect=lambda _: setattr(
                self.now, "return_value", self.start + timedelta(minutes=4))):
            self.assertFalse(window.switch(self.config, self.start))
        self.deploy.assert_not_called()

    def test_wait_then_replace(self):
        self.idle.side_effect = [nullcontext(False), nullcontext(True)]
        with patch.object(window.time, "sleep"):
            self.assertTrue(window.switch(self.config, self.start))
        self.deploy.assert_called_once_with("new")

    def test_restore(self):
        self.idle.return_value = nullcontext(True)
        self.deploy.side_effect = [RuntimeError(), None]
        with self.assertRaises(RuntimeError):
            window.switch(self.config, self.start)
        self.assertEqual(self.deploy.call_args_list, [call("new"), call("old")])
