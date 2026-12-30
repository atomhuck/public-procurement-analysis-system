from uuid import uuid4
import pytest
from intelligence.dataset import write,read,digest
from intelligence.experiments.worker import scan,perform


def sample(tmp_path):
    for sub in ("requests","datasets","results","drafts"):
        (tmp_path/sub).mkdir()
    dataset = str(uuid4())
    root = tmp_path/"datasets"/dataset
    root.mkdir()
    manifest = dict(run=dataset,hashes={p:digest([]) for p in ("train","validation")},controls=[],folds={})
    write(root/"manifest.json",manifest)
    for p in manifest["hashes"]:
        write(root/(p+".json"),[])
    return dict(id=str(uuid4()),lease=str(uuid4()),dataset=dataset,profile="eco",method="M4",digest=digest(manifest))


def test_durable(tmp_path):
    job = sample(tmp_path)
    write(tmp_path/"requests/other.json",{})
    def request(command):
        filename = command["lease"]+".json"
        write(tmp_path/"requests"/filename,command)
        scan(*(tmp_path/d for d in ("requests","datasets","results","drafts")))
        return read(tmp_path/"results"/filename)
    assert request(job)["stage"]=="insufficient"
    copy = dict(job,lease=str(uuid4()))
    assert request(copy)["job"]==copy
    assert request(dict(copy,lease=str(uuid4()),profile="geo"))["stage"]=="failed"
    for change in (dict(profile="untrusted"),dict(method="other"),dict(digest="wrong")):
        bad = dict(job|change,id=str(uuid4()),lease=str(uuid4()))
        assert request(bad)["stage"]=="failed"
    path = tmp_path/"datasets"/job["dataset"]/"train.json"
    path.write_text("[{}]")
    with pytest.raises(ValueError):
        perform(job,tmp_path/"datasets",tmp_path)
    foreign = dict(job,lease=str(uuid4()))
    write(tmp_path/"requests"/(str(uuid4())+".json"),foreign)
    scan(*(tmp_path/d for d in ("requests","datasets","results","drafts")))
    assert not (tmp_path/"results"/(foreign["lease"]+".json")).exists()


def test_all_and_conflicting_group(tmp_path):
    job = sample(tmp_path)
    root = tmp_path/"datasets"/job["dataset"]
    fresh = tmp_path/"new"
    fresh.mkdir()
    assert perform(job|{"method":"all"},tmp_path/"datasets",fresh)["stage"]=="insufficient"
    m5 = tmp_path/"m5"
    m5.mkdir()
    assert perform(job|{"method":"M5"},tmp_path/"datasets",m5)["models"]=={"M5":"insufficient"}
    manifest = read(root/"manifest.json")
    data = [dict(group="collision",profile="eco",split="train")]
    manifest["controls"]=["collision"]
    manifest["hashes"]["train"]=digest(data)
    for name,value in (("train",data),("manifest",manifest)):
        file = root/(name+".json")
        file.unlink()
        write(file,value)
    with pytest.raises(ValueError):
        perform(job|{"digest":digest(manifest)},tmp_path/"datasets",tmp_path)
