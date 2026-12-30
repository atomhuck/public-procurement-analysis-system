"""Однократная подготовка на машине с сетью. Сервис E5 не содержит этот инструмент."""
import argparse
from hashlib import file_digest
from pathlib import Path
from shutil import copyfileobj
from tempfile import NamedTemporaryFile
from urllib.request import urlopen


DIRECTORY = Path(__file__).resolve().parents[2] / "data/qa30/e5"
REVISION = "614241f622f53c4eeff9890bdc4f31cfecc418b3"
FILES = {
    "onnx/model.onnx": "ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665",
    "tokenizer.json": "0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39",
}


def verify(path, checksum):
    """Повреждённую копию пользователь разбирает отдельно, автоматической замены нет."""
    if path.is_file() and not path.is_symlink():
        with path.open("rb") as source:
            if file_digest(source, "sha256").hexdigest() == checksum:
                return
    raise ValueError(f"Файл отсутствует или контрольная сумма не совпала: {path.name}")


def prepare(path, remote, checksum, download):
    if path.exists() or not download:
        return verify(path, checksum)
    url = f"https://huggingface.co/intfloat/multilingual-e5-small/resolve/{REVISION}/{remote}"
    path.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=path.parent, delete=False) as f:
        temp = Path(f.name)
    try:
        with urlopen(url, timeout=120) as response, temp.open("wb") as target:
            copyfileobj(response, target, 1024 * 1024)
        verify(temp, checksum)
        # Ссылка появляется лишь после сверки, существующий файл при гонке остаётся целым.
        path.hardlink_to(temp)
    finally:
        temp.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--download", action="store_true")
    mode.add_argument("--verify", action="store_true")
    for_remote = parser.parse_args().download
    for name, digest in FILES.items():
        prepare(DIRECTORY / Path(name).name, name, digest, for_remote)
        print(name, digest)
