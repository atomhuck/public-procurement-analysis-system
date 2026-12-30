"""Контракт E5. Учебные тексты не задают экспертную разметку или порядок выдачи."""
import json
from pathlib import Path
import re
from unittest.mock import Mock, patch

import pytest

from intelligence.encoder import E5, MANIFEST, InvalidBatch, InvalidModel, pool
import numpy as np
from tokenizers import Tokenizer, models, pre_tokenizers

SAMPLE = json.loads((Path(__file__).parents[2] / "tests/intelligence/vectors.json").read_text("utf8"))
QUERY = SAMPLE["query"]


def request(*texts, kind="passage"):
    return {"fingerprint": MANIFEST["fingerprint"], "kind": kind,
            "items": [{"key": str(i), "text": t} for i, t in enumerate(texts)]}


@pytest.fixture
def local():
    """Настоящий токенизатор с учебной лексикой. Никаких файлов модели и сети."""
    tokenizer = Tokenizer(models.WordLevel({"<unk>": 0, "query": 1, "passage": 2, "район": 3},
                                           unk_token="<unk>"))
    tokenizer.pre_tokenizer = pre_tokenizers.Whitespace()
    session = Mock()

    def infer(outputs, inputs):
        # Отличаем префиксы и NFC, оставляя единичную норму на проверку службе.
        ids = inputs["input_ids"]
        states = np.zeros((*ids.shape, 384), dtype=np.float32)
        states[:, :, 0] = 1
        states[:, :, 1] = ids
        return [states]

    session.run.side_effect = infer
    return E5(tokenizer, session)


def test_manifest():
    assert MANIFEST["model"] == "intfloat/multilingual-e5-small"
    for field in ("fingerprint", "modelHash", "tokenizerHash"):
        assert re.fullmatch("[0-9a-f]{64}", MANIFEST[field])
    assert re.fullmatch("[0-9a-f]{40}", MANIFEST["revision"])
    assert (MANIFEST["protocol"], MANIFEST["dimension"], MANIFEST["maxTokens"]) == (1, 384, 512)
    assert MANIFEST["normalization"] and MANIFEST["pooling"]


def test_cyrillic_roles_keys_and_normalization(local):
    first = local.encode(request(QUERY, "раи\u0306он\t ", "район"))
    assert first["fingerprint"] == MANIFEST["fingerprint"]
    assert [row["key"] for row in first["items"]] == ["0", "1", "2"]
    a, b, c = first["items"]
    assert b["vector"] == c["vector"]
    assert b["tokens"] == 3 and not b["truncated"]
    for row in first["items"]:
        assert len(row["vector"]) == 384
        assert np.linalg.norm(row["vector"]) == pytest.approx(1, abs=1e-4)
    q = local.encode(request(QUERY, kind="query"))["items"][0]
    assert q["vector"] != a["vector"]
    assert len(local.encode(request(*([QUERY] * 16)))["items"]) == 16


def test_token_limit_is_not_a_character_limit(local):
    a, b = local.encode(request("район " * 510, "район " * 511))["items"]
    assert a["tokens"] == b["tokens"] == 512
    assert a["truncated"] is False and b["truncated"] is True


@pytest.mark.parametrize("difference", [
    {"kind": "url"}, {"fingerprint": "0"*64}, {"path": "http://example.invalid/"},
    {"items": []}, {"items": [{}]}, {"items": [{"text": QUERY}]},
    {"items": [{"key": "", "text": QUERY}]}, {"items": [{"key": "1", "text": " \t "}]},
    {"items": [{"key": "1", "text": 1}]}, {"items": [{"key": "1", "text": QUERY, "url": ""}]},
    {"items": [{"key": "1", "text": QUERY}] * 2},
])
def test_bad_request(local, difference):
    with pytest.raises(InvalidBatch):
        local.encode(request(QUERY) | difference)


def test_limits(local):
    for body in (request(), request(*([QUERY]*17)), request(QUERY, QUERY, kind="query"),
                 request("ы"*501, kind="query"), None):
        with pytest.raises(InvalidBatch):
            local.encode(body)
    assert local.encode(request("ы"*500, kind="query"))["items"][0]["tokens"] == 3


def test_mean_excludes_padding_then_normalizes():
    case = SAMPLE["padding"]
    hidden = np.zeros((1, 3, 384), dtype=np.float32)
    hidden[0, :, :2] = case["hidden"]
    actual = pool(hidden, np.array([case["mask"]]))
    assert actual[0, :2] == pytest.approx(case["unit"])


@pytest.mark.parametrize("shape,value", [
    ((0, 2, 384), 1), ((1, 1, 384), 1), ((1, 2, 383), 1),
    ((1, 2, 384), 0), ((1, 2, 384), np.inf), ((1, 2, 384), np.nan),
])
def test_bad_output_including_lost_row(shape, value):
    with pytest.raises(InvalidModel):
        pool(np.full(shape, value, dtype=np.float32), np.ones((1, 2)))


def test_no_download_on_missing_or_changed_file(tmp_path):
    with patch("socket.socket.connect") as network, patch("socket.getaddrinfo") as dns:
        for missing in (True, False):
            if not missing:
                for name in ("model.onnx", "tokenizer.json"):
                    (tmp_path / name).write_bytes(b"damaged")
            with pytest.raises(InvalidModel):
                E5.load(tmp_path)
        network.assert_not_called()
        dns.assert_not_called()


def test_zero_mask_and_unpaired_surrogate(local):
    with pytest.raises(InvalidModel):
        pool(np.ones((1, 2, 384), dtype=np.float32), np.zeros((1, 2)))
    with pytest.raises(InvalidBatch):
        local.encode(request("\ud83d"))


def test_several_chunks_keep_keys(local):
    items = local.encode(request(*["район " * 518 for _ in range(16)]))["items"]
    assert [row["key"] for row in items] == list(map(str, range(16)))
    assert local.session.run.call_count == 4
    assert all(row["truncated"] and row["tokens"] == 512 for row in items)


def test_pinned_cpu_without_network():
    """В релизном прогоне оператор указывает каталог весов. Модель не скачивается тестом."""
    import os

    directory = os.environ.get("E5_DIR")
    if not directory:
        pytest.skip("Для проверки настоящей модели задайте E5_DIR")
    with patch("socket.socket.connect", side_effect=AssertionError), patch(
            "socket.getaddrinfo", side_effect=AssertionError):
        encoder = E5.load(Path(directory))
        q = encoder.encode(request(QUERY, kind="query"))["items"][0]
        docs = encoder.encode(request(*SAMPLE["passages"]))["items"]
        assert [x["key"] for x in docs] == list(map(str, range(6)))
        cosine = np.asarray([x["vector"] for x in docs]) @ q["vector"]
        # Сверка замороженного вывода FP32, эти числа не являются экспертными ответами.
        assert cosine == pytest.approx(
            [0.890458, 0.869822, 0.883076, 0.862093, 0.839177, 0.836850], abs=1e-5)
        assert not q["truncated"] and q["tokens"] > 0
