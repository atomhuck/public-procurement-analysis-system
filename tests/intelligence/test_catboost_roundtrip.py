from shutil import copytree
from intelligence.experiments import scoring
from intelligence import evaluate
import pytest

from intelligence import train
from intelligence.dataset import TOPICS, digest, write, read
from intelligence.experiments import select
from intelligence.split import assign


def setup(folder):
    for sub in ("dev","trained","out","scoring","scored","sealed"):
        (folder/sub).mkdir()
    parts = {}
    for part,plans in (("train",range(10)),("validation",[10]),("test",[11])):
        parts[part] = [dict(key=f"{i}-{j}",group=str(i),plan=str(i),customer="one",
                         split=part,profile=p,task=p,grade=j%2,origin="synthetic",codes=["01" if j%2 else "02"],
                         s=float(j%2),l=None,d=None,o=None,amount="0",year=None,planYear=2027,
                         baseline=50,semantic=j%2*100,ruleMatch=False,withoutSemantic=None,
                         vector=[float(j%2),float(1-j%2)]+[0.]*382)
                       for p in TOPICS for i in plans for j in range(6)]
        write(folder/("sealed" if part=="test" else "dev")/(part+".json"),parts[part])
    positions = [{k:v for k,v in row.items() if k!="grade"} for row in parts["test"]]
    write(folder/"scoring/positions.json",positions)
    manifest = dict(run="demo",origin="synthetic",controls=["11"],scoring=digest(positions),
                    pointers=[dict(profile=p,revision=0,candidate=None) for p in TOPICS],
                    folds=assign(parts["train"]),hashes={p:digest(rows) for p,rows in parts.items()})
    write(folder/"manifest.json",dict(manifest=manifest))
    write(folder/"dev/manifest.json",manifest)
    train.run(folder/"dev",folder/"trained","demo",digest(manifest))
    return manifest


@pytest.fixture(scope="module")
def experience(tmp_path_factory):
    root = tmp_path_factory.mktemp("offline")
    manifest = setup(root)
    select.run(root/"dev",root/"trained",root/"out","demo",digest(manifest))
    return root,manifest


def test_five_profiles(experience):
    root,manifest = experience
    protocol = read(root/"out/selection.json")["protocol"]
    for p in TOPICS:
        result = protocol["results"][p]
        for m in ("M5","M6"):
            assert result[m]["state"]=="draft", result[m]
            assert len(result[m]["variants"])==4
        assert (root/"out"/p/"M6/folds.json").is_file()
    assert len(protocol["frozen"]["nomination"])==5
    with pytest.raises(ValueError):
        select.run(root/"dev",root/"trained",root/"out","wrong",digest(manifest))


def test_injected_leak(tmp_path):
    manifest = setup(tmp_path)
    (tmp_path/"dev/train.json").write_text("[]")
    with pytest.raises(ValueError):
        select.run(tmp_path/"dev",tmp_path/"trained",tmp_path/"out","demo",digest(manifest))


def test_local_failure(tmp_path,monkeypatch):
    setup(tmp_path)
    def fail(*args):
        raise MemoryError("budget")
    monkeypatch.setattr(select,"fit",fail)
    rows = read(tmp_path/"dev/train.json")[:60]
    valid = read(tmp_path/"dev/validation.json")[:6]
    result = select.topic(tmp_path/"out",rows,valid,dict(state="insufficient",reason="few"),{})
    assert result["M5"]["state"]=="failed" and result["M6"]["state"]=="insufficient"
    assert not list(tmp_path.rglob("*.cbm"))
    assert select.nominate(result) is None
    with pytest.raises(ValueError):
        select.validation(valid[:-1]+[dict(valid[-1],grade=None)],[0.]*6)
    with pytest.raises(ValueError):
        select.validation(valid[:1],[1.])

def test_sealed_report(experience,tmp_path):
    original,manifest = experience
    root = copytree(original,tmp_path/"copy")
    out = root/"out"
    (out/"scored").mkdir()
    scoring.run(root/"scoring",root/"trained",out,out/"scored","demo",digest(manifest))
    evaluate.evaluate(root,out)
    result = evaluate.report(root,out)
    assert len(result["rows"])==30 and result["macro"]["M6"]["mrr"]==1
    assert not any(v["gate"]["approved"] for v in result["details"].values())
    with pytest.raises(FileExistsError):
        evaluate.evaluate(root,out)
    with pytest.raises(ValueError):
        scoring.run(root/"scoring",root/"trained",out,out/"scored","other",digest(manifest))
    payload = out/"scored/predictions.json"
    payload.write_text('{"payload":{}}')
    with pytest.raises(ValueError):
        evaluate.report(root,out)


def test_hidden_answer_mutation(experience,tmp_path):
    original,manifest = experience
    root = copytree(original,tmp_path/"copy")
    out = root/"out"
    (out/"scored").mkdir()
    def score(dest):
        scoring.run(root/"scoring",root/"trained",out,dest,"demo",digest(manifest))
        return read(dest/"predictions.json")["payload"]["predictions"]
    before = score(out/"scored")
    (root/"sealed/test.json").write_text("[]")
    after = score(root/"scored")
    for profile in TOPICS:
        for method in before[profile]:
            assert before[profile][method]["order"]==after[profile][method]["order"]
    with pytest.raises(ValueError):
        evaluate.evaluate(root,out)
    with pytest.raises(ValueError):
        evaluate.profile_report("eco",[],{},{})


def test_variant_and_bad_selection(experience,tmp_path):
    root,manifest = experience
    protocol = read(root/"out/selection.json")["protocol"]
    rows = [r for r in read(root/"scoring/positions.json") if r["profile"]=="eco"]
    for row in rows:
        row["withoutSemantic"]=0
    chosen = protocol["results"]["eco"]
    chosen["M6"]["control"]="6-250"
    model = read(root/"trained/m4.json")["package"]["models"]["eco"]
    result = scoring.rank(rows,model,chosen,root/"out/eco")
    assert set(result)>={"sharedSettings","withoutSemantic"}
    chosen["M6"]["variants"]["6-250"]["artifact"]["profile"]="gis"
    with pytest.raises(ValueError):
        scoring.rank(rows,model,chosen,root/"out/eco")


def test_command(experience,tmp_path,monkeypatch):
    import sys
    root,manifest = experience
    monkeypatch.chdir(tmp_path)
    run = "1"*32
    copytree(root,"data/qa30/runs/"+run)
    out = copytree(root/"out",tmp_path/"data/qa30/experiments"/run)
    (out/"scored").mkdir()
    scoring.run(root/"scoring",root/"trained",out,out/"scored","demo",digest(manifest))
    for step in ("evaluate","report"):
        monkeypatch.setattr(sys,"argv",["test",step,run])
        evaluate.main()
    monkeypatch.setattr(sys,"argv",["test","report","bad"])
    with pytest.raises(ValueError):
        evaluate.main()
    selection = read(out/"selection.json")
    protocol = selection["protocol"]
    payload = read(out/"scored/predictions.json")["payload"]
    protocol["manifest"]["pointers"][0]["candidate"]="unavailable"
    protocol.pop("frozen")
    data = read(root/"sealed/test.json")
    partial = evaluate.summarize(data,protocol,payload)
    assert partial["details"]["design"]["gate"]["reason"]=="active_unavailable"
    assert not partial["details"]["eco"]["gate"]["quality"]
    (out/"selection.json").unlink()
    write(out/"selection.json",selection)
    with pytest.raises(ValueError):
        evaluate.evaluate(root,out)


def test_no_available_model(experience,tmp_path,monkeypatch):
    original,manifest = experience
    root = copytree(original,tmp_path/"copy")
    out = root/"missing"
    out.mkdir()
    def unavailable(*args):
        return {k:dict(state="insufficient",reason="few") for k in ("M4","M5","M6")}
    monkeypatch.setattr(select,"topic",unavailable)
    select.run(root/"dev",root/"trained",out,"demo",digest(manifest))
    scoring.run(root/"scoring",root/"trained",out,root/"scored","demo",digest(manifest))
    bundle = read(out/"selection.json")
    assert "frozen" not in bundle["protocol"]
    bundle["protocol"]["results"]["eco"]["M4"].update(state="draft",metrics=[1,1])
    bundle["digest"]=digest(bundle["protocol"])
    (out/"selection.json").unlink()
    write(out/"selection.json",bundle)
    with pytest.raises(ValueError):
        scoring.run(root/"scoring",root/"trained",out,root/"scored","demo",digest(manifest))


def test_invalid_centers(experience,tmp_path):
    root,manifest = experience
    model = read(root/"trained/m4.json")["package"]["models"]["design"]
    model["positive"][0]=0
    rows = read(root/"dev/train.json")[:60]
    valid = read(root/"dev/validation.json")[:6]
    result = select.topic(tmp_path,rows,valid,model,dict(profile="design",run="demo"))
    assert result["M5"]["state"]=="draft"
    assert result["M6"]["state"]=="failed"


def test_only_m5(experience,tmp_path):
    root,manifest = experience
    result = select.topic(tmp_path,read(root/"dev/train.json")[:60],read(root/"dev/validation.json")[:6],
                          {"state":"insufficient","reason":"skipped"},dict(profile="design",run="demo"),{"M5"})
    assert result["M5"]["state"]=="draft" and "M6" not in result


def test_shared_variant_preserved(experience,tmp_path,monkeypatch):
    root,manifest = experience
    model = read(root/"trained/m4.json")["package"]["models"]["design"]
    monkeypatch.setattr(select,"grid",lambda *args:dict(best="4-100" if args[1].method=="M5" else "6-250"))
    result = select.topic(tmp_path,read(root/"dev/train.json")[:60],read(root/"dev/validation.json")[:6],model,{})
    assert result["M6"]["control"]=="4-100"
