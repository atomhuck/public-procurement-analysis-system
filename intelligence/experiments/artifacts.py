from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import catboost

from intelligence.dataset import read, write, digest
from intelligence.experiments.features import schema
from intelligence.experiments.predict import predict,order


def signature(method):
    return digest(["cat-features-v1",[(name,"str" if i==13 else "number") for i,name in enumerate(schema(method))]])


def load(folder, expected):
    meta = read(folder/"manifest.json")
    file = folder/"model.cbm"
    if (meta != expected or meta["library"] != catboost.__version__ or
            meta["schema"] != signature(meta["method"]) or sha256(file.read_bytes()).hexdigest() != meta["sha256"]):
        raise ValueError("Изменён артефакт")
    model = catboost.CatBoostClassifier().load_model(str(file),format="cbm")
    if (model.feature_names_ != schema(meta["method"]) or list(model.classes_) != [0,1]
            or model.get_cat_feature_indices() != [13] or model.get_all_params()["one_hot_max_size"] != 102):
        raise ValueError("Нарушена схема модели")
    return model


def save(folder, model, identity, data):
    folder.parent.mkdir(parents=True,exist_ok=True)
    with TemporaryDirectory(dir=folder.parent) as tmp:
        stage = Path(tmp)
        file = stage/"model.cbm"
        model.save_model(str(file),format="cbm")
        meta = dict(identity,schema=signature(data.method),library=catboost.__version__,
                    sha256=sha256(file.read_bytes()).hexdigest(),parameters=model.get_all_params())
        write(stage/"manifest.json",meta)
        original = predict(model,data)
        restored = predict(load(stage,meta),data)
        if (order(data.keys,original)!=order(data.keys,restored)
                or max(abs(a-b) for a,b in zip(original,restored))>1e-9):
            raise ValueError("Изменён прогноз")
        if folder.exists():
            if any(folder.iterdir()):
                raise FileExistsError(folder)
            folder.rmdir()
        stage.rename(folder)
    return meta
