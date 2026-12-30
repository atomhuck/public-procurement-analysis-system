"""Проверка изоляции установки весов от офлайн-поиска."""
import json
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import fetch_e5


class Installation(unittest.TestCase):
    def test_frozen_corpus(self):
        def read(name):
            return json.loads(Path(__file__).with_name(name).read_text("utf8"))

        sample = read("synthetic.json")
        vectors = read("vectors.json")
        self.assertEqual(len(vectors["passages"]), 6)
        self.assertEqual(sample["queries"]["schemes"], vectors["query"])
        self.assertEqual(set(sample["queries"]), {"schemes", "geo", "eco", "design", "gis"})
        plans = set()
        for start, end in [sample["demo"]["planRange"], *(
                sample["experiment"][k] for k in ("train", "validation", "test"))]:
            group = set(range(start, end + 1))
            self.assertTrue(group and plans.isdisjoint(group))
            plans.update(group)
        self.assertEqual(len(plans), 150)

    def test_require_explicit_download_and_trusted_bytes(self):
        with tempfile.TemporaryDirectory() as work, patch("fetch_e5.urlopen") as network:
            path = Path(work) / "model.onnx"
            checksum = sha256(b"model").hexdigest()
            with self.assertRaises(ValueError):
                fetch_e5.prepare(path, "onnx/model.onnx", checksum, False)
            network.assert_not_called()
            network.return_value = BytesIO(b"damaged")
            with self.assertRaises(ValueError):
                fetch_e5.prepare(path, "onnx/model.onnx", checksum, True)
            self.assertFalse(path.exists())
            network.return_value = BytesIO(b"model")
            fetch_e5.prepare(path, "onnx/model.onnx", checksum, True)
            fetch_e5.prepare(path, "onnx/model.onnx", checksum, False)
            self.assertEqual(network.call_count, 2)
            path.write_bytes(b"changed")
            with self.assertRaises(ValueError):
                fetch_e5.prepare(path, "onnx/model.onnx", checksum, True)
            self.assertEqual(path.read_bytes(), b"changed")
