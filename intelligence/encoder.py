"""Локальный E5. Граница доверия проходит по отпечатку на всю пачку запросов."""
from hashlib import file_digest, sha256
import json
from pathlib import Path
from unicodedata import normalize

import numpy as np
import onnxruntime as rt
from tokenizers import Tokenizer

MANIFEST = {
    "protocol": 1, "model": "intfloat/multilingual-e5-small",
    "revision": "614241f622f53c4eeff9890bdc4f31cfecc418b3",
    "modelHash": "ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665",
    "tokenizerHash": "0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39",
    "dimension": 384, "maxTokens": 512, "normalization": "nfc-space-v1",
    "pooling": "masked-mean-l2-v1",
}
MANIFEST["fingerprint"] = sha256(
    json.dumps(MANIFEST, sort_keys=True, separators=(",", ":")).encode()
).hexdigest()


class InvalidBatch(ValueError):
    """Форма запроса или ожидаемая версия несовместима с этой службой."""


class InvalidModel(RuntimeError):
    """Файлы модели или весь результат пачки непригодны для индекса."""


def _validated(request: dict) -> tuple[list[str], list[str]]:
    """Сохраняем исходный порядок. Пустую строку нельзя заменить одним префиксом."""
    if not isinstance(request, dict) or request.keys() != {"fingerprint", "kind", "items"}:
        raise InvalidBatch
    kind, items = request["kind"], request["items"]
    if request["fingerprint"] != MANIFEST["fingerprint"] or kind not in ("query", "passage"):
        raise InvalidBatch
    if not isinstance(items, list) or not 1 <= len(items) <= (1 if kind == "query" else 16):
        raise InvalidBatch

    keys, texts = [], []
    for item in items:
        if not isinstance(item, dict) or item.keys() != {"key", "text"}:
            raise InvalidBatch
        key, raw = item["key"], item["text"]
        if not isinstance(key, str) or not key.strip() or key in keys or not isinstance(raw, str):
            raise InvalidBatch
        text = " ".join(normalize("NFC", raw).split())
        if not text or (kind == "query" and len(text) > 500):
            raise InvalidBatch
        # JSON допускает непарный суррогат через escape. Rust-токенизатор требует UTF-8.
        try:
            key.encode()
            text.encode()
        except UnicodeError as exc:
            raise InvalidBatch from exc
        keys.append(key)
        texts.append(f"{kind}: {text}")
    return keys, texts


def pool(hidden: np.ndarray, mask: np.ndarray) -> np.ndarray:
    """Среднее по реальным токенам, включая специальные, с нормировкой каждой строки."""
    if hidden.shape != (*mask.shape, MANIFEST["dimension"]) or not np.isfinite(hidden).all():
        raise InvalidModel
    weights = mask.astype(np.float32)[:, :, None]
    counts = weights.sum(axis=1)
    if np.any(counts <= 0):
        raise InvalidModel
    mean = (hidden * weights).sum(axis=1) / counts
    norm = np.linalg.norm(mean, axis=1, keepdims=True)
    if not np.isfinite(norm).all() or np.any(norm <= 0):
        raise InvalidModel
    return mean / norm


class E5:
    """Одна проверенная пара токенизатор/граф на весь срок процесса."""

    def __init__(self, tokenizer: Tokenizer, session: rt.InferenceSession):
        self.tokenizer = tokenizer
        tokenizer.enable_truncation(max_length=MANIFEST["maxTokens"])
        tokenizer.enable_padding(pad_id=tokenizer.token_to_id("<pad>") or 0, pad_token="<pad>")
        self.session = session

    @classmethod
    def load(cls, root: Path) -> "E5":
        """Только локальные файлы оператора. Готовность требует успешного вывода."""
        graph, tokenizer = root / "model.onnx", root / "tokenizer.json"
        for path, key in ((graph, "modelHash"), (tokenizer, "tokenizerHash")):
            if path.is_symlink() or not path.is_file():
                raise InvalidModel
            with path.open("rb") as stream:
                if file_digest(stream, "sha256").hexdigest() != MANIFEST[key]:
                    raise InvalidModel
        rt.disable_telemetry_events()
        options = rt.SessionOptions()
        options.intra_op_num_threads = 2
        options.inter_op_num_threads = 1
        options.add_session_config_entry("session.intra_op.allow_spinning", "0")
        session = rt.InferenceSession(str(graph), sess_options=options, providers=["CPUExecutionProvider"])
        model = cls(Tokenizer.from_file(str(tokenizer)), session)
        model.encode({"fingerprint": MANIFEST["fingerprint"], "kind": "query",
                      "items": [{"key": "probe", "text": "Схема теплоснабжения"}]})
        return model

    def encode(self, request: dict) -> dict:
        """Считаем фактически поданные токены без дополнения и сообщаем об усечении."""
        keys, texts = _validated(request)
        batch = self.tokenizer.encode_batch(texts)
        mask = np.array([row.attention_mask for row in batch], dtype=np.int64)
        ids = np.array([row.ids for row in batch], dtype=np.int64)
        items = []
        # Матрица внимания растёт квадратично с длиной. Для длинных текстов ограничим
        # временные тензоры, даже если пришли все 16 строк по 512 токенов.
        step = max(1, 2048 // ids.shape[1])
        for start in range(0, len(keys), step):
            part = slice(start, start + step)
            inputs = {"input_ids": ids[part], "attention_mask": mask[part],
                      "token_type_ids": np.zeros_like(ids[part])}
            hidden = self.session.run(["last_hidden_state"], inputs)[0]
            vectors = pool(hidden, mask[part])
            for key, row, vector in zip(keys[part], batch[part], vectors, strict=True):
                items.append({"key": key, "vector": vector.tolist(), "tokens": sum(row.attention_mask),
                              "truncated": bool(row.overflowing)})
        return {"fingerprint": MANIFEST["fingerprint"], "items": items}
