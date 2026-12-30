from itertools import product
from catboost import CatBoostClassifier, Pool

from intelligence.experiments.features import schema
from intelligence.split import Insufficient

GRID = tuple(product((4,6),(100,250)))


def settings(depth, iterations):
    if (depth,iterations) not in GRID:
        raise ValueError("Вне сетки")
    return dict(depth=depth, iterations=iterations, task_type="CPU", loss_function="Logloss",
                thread_count=1, random_seed=30, learning_rate=.05, allow_writing_files=False,
                use_best_model=False, one_hot_max_size=102, verbose=False)


def pool(data):
    return Pool(data.values, label=data.labels or None, weight=data.weights, thread_count=1,
                feature_names=schema(data.method),cat_features=["okpd_group"])


def fit(data, params):
    counts = [len({key[3] for key,y in zip(data.keys,data.labels,strict=True) if y==c}) for c in (1,0)]
    if min(counts)<10:
        raise Insufficient(f"Мало позиций {counts}")
    model = CatBoostClassifier(**params)
    model.fit(pool(data))
    if list(model.classes_) != [0,1] or model.get_all_params()["one_hot_max_size"] != 102:
        raise ValueError("Параметры модели")
    return model


def select(scores):
    return min(scores,key=lambda k:(-scores[k][0],-scores[k][1],*k))
