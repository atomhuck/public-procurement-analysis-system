"""Объединить собранные UI и сервер в локальную копию JAR, не меняя код или тесты."""
import argparse
from pathlib import Path
import shutil
import zipfile


def assemble(root, target):
    ui = root / "frontend/dist"
    if not (ui / "index.html").is_file():
        raise ValueError("Сначала соберите клиент")
    temp = target.with_suffix(".tmp")
    shutil.copyfile(root / "backend/target/procurement.jar", temp)
    with zipfile.ZipFile(temp, "a") as out:
        for path in sorted(ui.rglob("*")):
            if path.is_file():
                out.write(path, "BOOT-INF/classes/static/" + path.relative_to(ui).as_posix())
    temp.replace(target)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("kind", choices=("base30", "qa30"))
    kind = parser.parse_args().kind
    output = Path("data/qa30")
    assemble(output / "base" if kind == "base30" else Path("."), output / (kind + ".jar"))
