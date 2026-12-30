"""Исполнитель без сети и доступа к контрольным ответам или каталогу приложения."""
from pathlib import Path
import time
from uuid import UUID,uuid4

from intelligence import train
from intelligence.dataset import TOPICS,read,write,digest
from intelligence.experiments.select import topic
from intelligence.split import assign


def perform(job, source, output):
    dataset = source/str(UUID(job["dataset"]))
    profile,method = job["profile"],job["method"]
    manifest = read(dataset/"manifest.json")
    if (profile not in TOPICS or method not in ("all","M4","M5","M6") or
            digest(manifest)!=job["digest"] or UUID(manifest["run"])!=UUID(job["dataset"])):
        raise ValueError("Нарушена привязка")
    parts = []
    for name in ("train","validation"):
        rows = read(dataset/(name+".json"))
        if digest(rows)!=manifest["hashes"][name] or any(r["split"]!=name for r in rows):
            raise ValueError("Расхождение выборок")
        parts.append([r for r in rows if r["profile"]==profile])
    a,b = parts
    x,y = ({r["group"] for r in rows} for rows in parts)
    if x & y or (x|y) & set(manifest["controls"]) or manifest["folds"] and assign(a)!=manifest["folds"]:
        raise ValueError("Пересечение планов")
    candidate = train.train(a,b) if method!="M5" else dict(state="insufficient",reason="not_requested")
    write(output/"m4.json",candidate)
    selected = {"M5","M6"} if method=="all" else {method}
    results = topic(output,a,b,candidate,dict(run=job["id"],profile=profile,dataset=job["digest"]),selected)
    if method!="all":
        results = {method:results[method]}
    write(output/"models.json",results)
    states = {m:v["state"] for m,v in results.items()}
    stage = "validating" if "draft" in states.values() else "failed" if "failed" in states.values() else "insufficient"
    return dict(job=job,stage=stage,models=states,manifest=digest(results))


def process(path,source,results,local):
    lease = str(UUID(path.stem))
    done = results/(lease+".json")
    if done.exists():
        return
    job = read(path)
    if job["lease"]!=lease:
        raise ValueError("Другая аренда")
    folder = local/str(UUID(job["id"]))
    complete = folder/"complete.json"
    try:
        if complete.is_file():
            previous = read(complete)
            if (previous["job"]|{"lease":lease}!=job or
                    digest(read(folder/"models.json"))!=previous["manifest"]):
                raise ValueError("Нарушена контрольная точка")
            reply = previous|{"job":job}
        else:
            stage = local/str(uuid4())
            stage.mkdir()
            reply = perform(job,source,stage)
            write(stage/"complete.json",reply)
            stage.rename(folder)
    except Exception:
        reply = dict(job=job,stage="failed",models={})
    temporary = results/(lease+".partial")
    temporary.unlink(missing_ok=True)
    write(temporary,reply)
    temporary.rename(done)


def scan(requests,source,results,local):
    for path in sorted(requests.glob("*.json")):
        try:
            process(path,source,results,local)
        except (ValueError,OSError,KeyError,TypeError):
            continue


if __name__=="__main__":
    while True:
        scan(Path("/requests"),Path("/datasets"),Path("/results"),Path("/drafts"))
        time.sleep(2)
