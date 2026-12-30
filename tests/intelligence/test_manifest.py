import unittest

from intelligence.dataset import digest
from intelligence.manifest import verify, freeze


class ManifestTest(unittest.TestCase):
    def test_require_same_corpus_and_versions(self):
        manifest = {"run":"one","encoder":"v1","split":"plans","controls":["a","b"]}
        frozen = freeze(manifest, ["44:61:1","44:61:2"], {"schemes":"M4"})
        verify(frozen, manifest, ["44:61:2","44:61:1"], set())
        for wrong in (["44:61:1"],["44:61:1","44:61:1"]):
            with self.assertRaises(ValueError):
                verify(frozen,manifest,wrong,set())
        with self.assertRaises(ValueError):
            verify(frozen,manifest,["44:61:1","44:61:2"],{"a"})
        with self.assertRaises(ValueError):
            verify(frozen,dict(manifest,encoder="v2"),["44:61:1","44:61:2"],set())
        frozen["nomination"]["schemes"]="M5"
        with self.assertRaises(ValueError):
            verify(frozen,manifest,["44:61:1","44:61:2"],set())

    def test_no_partial_nomination(self):
        for choices in ({},{"eco":"M3"}):
            with self.assertRaises(ValueError):
                freeze({"controls":["g"]},["a"],choices)
