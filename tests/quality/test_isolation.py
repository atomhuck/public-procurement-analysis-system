"""Неверная конфигурация должна прервать запуск до первой записи."""
from pathlib import Path
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[2]


class Isolation(unittest.TestCase):
    def invoke(self, change="", expected=0):
        # Подменяем только операции записи. Даже при регрессии Docker не будет запущен.
        script = """
        $ErrorActionPreference='Stop'
        . ./ops/qa30.ps1 -Action check -DefinitionOnly
        $c = Read-QaConfig qa30
        """ + change + """
        try { Assert-QaConfig $c qa30; 'would-write' }
        catch { 'blocked'; exit 11 }
        """
        p = subprocess.run(["pwsh", "-NoProfile", "-Command", script], cwd=ROOT,
                           capture_output=True, text=True, encoding="utf-8")
        self.assertEqual(p.returncode, expected, p.stderr)
        self.assertEqual("would-write" in p.stdout, expected == 0)

    def test_allowed(self):
        self.invoke()

    def test_refuse_before_write(self):
        for change in (
            "$c.services.db.environment.POSTGRES_PASSWORD=''",
            "$c.volumes.pgdata.name='procurement-live_pgdata'",
            "$c.services.app.environment.DB_URL='jdbc:postgresql://db:5432/procurement'",
            "$c.services.migrate.environment.DB_URL='jdbc:postgresql://other/procurement_qa30'",
            "$c.services.app.ports[0].published='18128'",
            "$c.services.app.ports[0].host_ip='0.0.0.0'",
            "$c.services.db.environment.POSTGRES_DB='procurement_preview'",
            "$c.networks.default.internal=$false",
            "$c.networks.ui.name='foreign'",
            "$c.services.db.networks=$c.services.app.networks",
            "$c.name='procurement-live'",
            "$c.services.db.volumes[0].source='other'",
        ):
            with self.subTest(change=change):
                self.invoke(change, 11)
