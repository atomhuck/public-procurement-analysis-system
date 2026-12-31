"""Контрольные мутации стендовой сверки. Настоящую сессию копии принимает verify_catalog."""
from uuid import uuid4

import pytest

from intelligence.dataset import digest
from intelligence.experiments.boost import fit, settings
from intelligence.experiments.features import matrix
from intelligence.tests.test_boost import examples
import lifecycle
from lifecycle import ParityError, verify_catalog


RUN = "1" * 32
CANDIDATE = str(uuid4())


@pytest.fixture
def stand(monkeypatch, request):
    """Маленький классификатор в памяти. Внешние файлы опыта, test и БД не подключаются."""
    method = getattr(request, "param", "M6")
    corpus = list(lifecycle.corpus())
    queries = {"schemes": "Учебный запрос"}
    manifest = dict(run=RUN, origin="synthetic", release=str(uuid4()), sequence=0, encoder="v1",
                    dictionary="1", preferences="synthetic-1", schema="17", queries=digest(queries))
    pos, neg = [1., 0.] + [0.]*382, [0., 1.] + [0.]*382
    centers = dict(alpha=.1, positive=pos, negative=neg)
    package = dict(run=RUN, dataset=digest(manifest), models={"schemes": centers})
    choice = dict(state="draft", artifact=digest(centers))
    if method != "M4":
        rows = examples()
        train = matrix(rows, {r["key"]: [1., 0.] for r in rows} if method == "M6" else None)
        model = fit(train, settings(4, 100))
        meta = dict(run=RUN, profile="schemes", method=method, dataset=digest(manifest), sha256="a"*64,
                    centers=digest(centers) if method == "M6" else None)
        choice.update(best="4-100", variants={"4-100": dict(artifact=meta)})
        monkeypatch.setattr(lifecycle, "load", lambda folder, expected: model)
    protocol = dict(manifest=manifest, centers=digest(package), results={"schemes": {method: choice}})
    signals = [dict(key=r["key"], vector=pos, profiles={"schemes": dict(
        s=34/45 if method == 'M4' else float(i % 2), l=None, d=1., o=0., baseline=70.)})
        for i, r in enumerate(corpus)]
    files = {"m4.json": dict(package=package, digest=digest(package)),
             "selection.json": dict(protocol=protocol, digest=digest(protocol)),
             "input.json": dict(run=RUN, origin="synthetic", positions=corpus, queries=queries),
             "features.json": dict(manifest, positions=signals)}
    monkeypatch.setattr(lifecycle, "read", lambda path: files[path.name])
    return lifecycle.reference(RUN, method), files


def response(ref, body):
    f, page = body["filters"], body["page"]
    assert set(body) == {"query", "profile", "filters", "mode", "page"} | ({"snapshot"} if page > 1 else set())
    assert body["mode"] == "hybrid" and body["query"] == ref.query and body["profile"] == ref.profile
    snapshot = digest(f)
    if page > 1:
        assert body["snapshot"] == snapshot
    if "customerId" in f:
        assert f["customerId"] == "101"
        ids = range(1, 21)
        totals = 20, 1, 0, "20211.00"
    elif "okpdPrefix" in f:
        ids, totals = (1, 2, 4), (3, 1, 0, "3007.15")
    elif "exclude" in f:
        ids = {i for i in range(2, 99) if (i-1)//20 % 2 == 0 and i % 3 and i not in (4, 49, 50)}
        totals = 35, 3, 0, "36777.75"
    elif "year" in f:
        ids, totals = (), (0, 0, 0, "0.00")
    elif f:
        ids, totals = (49,), (1, 1, 0, "0.00")
    else:
        ids, totals = range(1, 1001), (1000, 10, 20, "1468999.95")
    keys = [k for k in ref.ranked if int(k.split(":")[-1]) in ids]
    items = []
    start = (page-1)*25
    for rank, key in enumerate(keys[start:start+25], start+1):
        row = ref.rows[key]
        _, _, plan, _, ikz = key.split(":")
        card = dict(planNumber=plan, version=1, ikz=ikz, title=row["title"], planYear=row["planYear"],
                    plannedYear=row["year"], codes=dict.fromkeys(row["codes"]), amount=row["amount"],
                    customerId=str(101+(int(plan)-1)%10))
        factors = [dict(code=code, explanation=code, fragments=[], applicable=code != "L",
                        version=version, contribution=None)
                   for code, version in zip("SLDO", ("hybrid-1", "hybrid-1", "1", "synthetic-1"))]
        factors[-1]["actualCode"] = None
        item = dict(key=key, rank=rank, position=card, factors=factors, contextToken=str(rank), feedback={}, score=None)
        if ref.method == "M4":
            item["score"] = 71
            for part, value in zip(factors, (40, None, 20, 0)):
                part["contribution"] = value
            factors.append(dict(code="F", applicable=True, explanation="F", fragments=[],
                                version=CANDIDATE, contribution=11))
        else:
            item["features"] = ref.features[key].copy()
        items.append(item)
    index = dict(eligible=1000, indexed=1000, failed=0, pending=0, state="ready", localSequence="0",
                 version=ref.manifest["release"], years=[dict(planYear=y) for y in (2026, 2027)])
    versions = dict(candidateId=CANDIDATE, profileRevision=5, encoder="v1", dictionary="1",
                    preferences="synthetic-1", normalization="nfc-space-v1",
                    scoring="hybrid-1" if ref.method == "M4" else ref.method)
    return dict(items=items, snapshot=snapshot, page=page, pageSize=25, hasNext=start+25 < len(keys),
                summary=dict(zip(("positions", "customers", "missing", "total"), totals)), warnings=[],
                coverage=dict(index, index=index, eligible=len(keys), indexed=len(keys)), capabilities={"feedback": True},
                versions=versions, requestedMode="hybrid", configuredMethod=ref.method, effectiveMode=ref.method,
                fallbackReason=None)


@pytest.mark.parametrize("stand", ["M4", "M5", "M6"], indirect=True)
def test_complete_catalog(stand):
    ref, _ = stand
    result = verify_catalog(lambda body: response(ref, body), RUN, ref.method, CANDIDATE, 5)
    assert result["sameOrder"] and result["positions"] == 1000 and result["pages"] == 40
    assert result["columns"] == {"M4": 0, "M5": 14, "M6": 16}[ref.method]
    assert result["filters"]["combined"]["positions"] == 35 and result["filters"]["empty"]["positions"] == 0
    if ref.method != "M4":
        assert result["sameFeatures"] and result["maxRawReplayError"] == 0


def test_reject_foreign_data_before_request(stand):
    ref, files = stand
    files["features.json"]["positions"][-1]["key"] = ref.ranked[0]
    with pytest.raises(ValueError, match="ключа"):
        verify_catalog(lambda _: pytest.fail("Запрос до сверки S"), RUN, ref.method, CANDIDATE, 5)


def test_structural_errors_and_fallback(stand):
    ref, _ = stand
    for change in (lambda p: p.update(effectiveMode="M3"),
                   lambda p: p["versions"].update(profileRevision=6),
                   lambda p: p["versions"].update(candidateId=str(uuid4())),
                   lambda p: p["summary"].update(total="1468999.94"),
                   lambda p: p["coverage"].update(pending=1),
                   lambda p: p.update(hasNext=False),
                   lambda p: p.update(snapshot="0"*64),
                   lambda p: p["items"][-1].update(score=1),
                   lambda p: p["items"][-1]["factors"].pop(),
                   lambda p: p["items"][-1]["factors"][0].update(contribution=0),
                   lambda p: p["items"][-1].update(key=p["items"][0]["key"]),
                   lambda p: p["items"][-1]["features"].pop()):
        def search(body):
            page = response(ref, body)
            if body["page"] == 2:
                change(page)
            return page
        with pytest.raises(ValueError):
            verify_catalog(search, RUN, ref.method, CANDIDATE, 5)


def test_last_page_changes_order_and_features(stand):
    ref, _ = stand

    def search(body):
        page = response(ref, body)
        if body["page"] == 40:
            items = page["items"]
            items[-2], items[-1] = items[-1], items[-2]
            items[-2]["rank"], items[-1]["rank"] = 999, 1000
            items[-1]["features"][14:] = [0., 1.]
            items[-1]["features"][0] = 1.
        return page

    with pytest.raises(ParityError) as exc:
        verify_catalog(search, RUN, ref.method, CANDIDATE, 5)
    report = exc.value.report
    assert report["firstMoves"] == [(999, 1000), (1000, 999)]
    assert report["differentColumns"] == ["semantic", "cos_positive", "cos_negative"]
    assert report["maxRawReplayError"] > 1e-9
