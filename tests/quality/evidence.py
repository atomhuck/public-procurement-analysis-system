"""Сводка отдельных испытаний. Идентификаторы опытов не взаимозаменяемы."""
import json
from pathlib import Path
import sys
from uuid import UUID


def collect(root,run):
    run=UUID(run).hex
    summary=json.loads((root/"experiments"/run/"complete.json").read_text(encoding="utf-8"))
    report=dict(experiment=run,digests=summary,trials=[],load=[],recovery=[],ux={},lag=[],approval=False)
    for path in sorted((root/"trials").glob("*/M?.json")):
        row=json.loads(path.read_text(encoding="utf-8"))
        if row["run"]==run:
            report["trials"].append(dict(trial=path.parent.name,method=row["method"],profile=row["profile"],
                artifact=row["artifactHash"],order=row["sameOrder"],positions=row["positions"],
                moved=row["moved"],maxRawError=row.get("maxRawReplayError")))
    # Отдельные испытания всего стенда. Их наличие само по себе не доказывает допуск пакета.
    for path in sorted((root/"load").glob("*/*/M?.log")):
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.startswith("TIMING "):
                data=json.loads(line[7:])
                report["load"].append(dict(trial=path.parent.name,method=data["method"],
                    p95Ms=data["p95Ms"],withinBudget=data["success"]))
    for path in sorted((root/"trials").glob("*/lag.json")):
        rows=json.loads(path.read_text(encoding="utf-8"))
        if len(rows)==20:
            report["lag"].append(dict(trial=path.parent.name,
                **{k:sorted(r[k] for r in rows)[18] for k in ("notifyMs","searchMs")}))
    for path in sorted((root/"recovery").glob("*/report.json")):
        row=json.loads(path.read_text(encoding="utf-8"))
        report["recovery"].append(dict(trial=path.parent.name,sha=row["sha"],complete=row["complete"]))
    for path in sorted((root/"ux/access30").glob("*/*/report.json")):
        row=json.loads(path.read_text(encoding="utf-8"))
        report["ux"][str(row["width"])+"-"+row["reducedMotion"]]=row["ok"]
    return report


if __name__=="__main__":
    print(json.dumps(collect(Path("data/qa30"),sys.argv[1]),ensure_ascii=False,indent=2))
