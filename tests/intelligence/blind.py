"""Локальное учебное задание без эталона и результатов методов."""
import csv
from hashlib import sha256
import json
from pathlib import Path
import sys


def create(source, target):
    packet=json.loads(source.read_text(encoding="utf-8"))
    assignments=[]
    for profile, task in packet["queries"].items():
        for position in packet["positions"]:
            if position["split"] != "test":
                continue
            key=position["key"]
            assignment=sha256(f"{packet['run']}|{profile}|{key}".encode()).hexdigest()
            assignments.append((assignment,profile,task,key,position["title"],position["planYear"],
                                position["year"],position["amount"]," ".join(position["codes"])))
    with target.open("x",encoding="utf-8",newline="") as file:
        writer=csv.writer(file)
        writer.writerow("assignment_id profile task position_key title plan_year year amount codes".split())
        writer.writerows(sorted(assignments))


if __name__=="__main__":
    root=Path(sys.argv[1])
    create(root/"input.json",root/"blind.csv")
