import json

import httpx
import pytest
from fastapi.testclient import TestClient

from app import main


@pytest.fixture()
def client(tmp_path, monkeypatch):
    monkeypatch.setattr(main, "CACHE_DIR", tmp_path)
    main._hits.clear()
    calls = {"overpass": 0, "elev": 0}

    def handler(request: httpx.Request) -> httpx.Response:
        if "interpreter" in request.url.path:
            calls["overpass"] += 1
            return httpx.Response(200, text=json.dumps({"elements": [{"type": "way", "id": 1}]}))
        if "elevation" in request.url.path:
            calls["elev"] += 1
            n = len(request.url.params["latitude"].split(","))
            return httpx.Response(200, json={"elevation": [100.0 + i for i in range(n)]})
        return httpx.Response(404)

    transport = httpx.MockTransport(handler)
    main.app.state.client_factory = lambda: httpx.AsyncClient(transport=transport)
    c = TestClient(main.app)
    c.calls = calls
    yield c
    main.app.state.client_factory = main._client


def test_health(client):
    assert client.get("/health").json() == {"status": "ok"}


def test_roads_cached_and_limited(client):
    q = dict(south=45.0, west=6.0, north=45.02, east=6.03)
    assert client.get("/api/roads", params=q).status_code == 200
    assert client.get("/api/roads", params=q).status_code == 200
    assert client.calls["overpass"] == 1  # second call served from cache
    big = dict(south=45.0, west=6.0, north=45.5, east=6.5)
    assert client.get("/api/roads", params=big).status_code == 413
    assert client.get("/api/roads", params=dict(q, classes="footway")).status_code == 400
    assert client.get("/api/roads", params=dict(south=45.1, west=6.0, north=45.0, east=6.1)).status_code == 400


def test_query_excludes_private_and_area():
    qy = main.build_query(45, 6, 45.1, 6.1, {"primary", "service"})
    assert '"access"!~"^(no|private)$"' in qy and '"area"!="yes"' in qy and "primary_link" in qy


def test_elevation_batches_of_100(client):
    pts = [[45.0 + i * 1e-4, 6.0] for i in range(250)]
    r = client.post("/api/elevation", json={"points": pts})
    assert r.status_code == 200
    assert len(r.json()["elevation"]) == 250
    assert client.calls["elev"] == 3


def test_rate_limit(client, monkeypatch):
    monkeypatch.setattr(main, "RATE_LIMIT_PER_MIN", 3)
    q = dict(south=45.0, west=6.0, north=45.02, east=6.03)
    codes = [client.get("/api/roads", params=q).status_code for _ in range(5)]
    assert codes[:3] == [200, 200, 200] and codes[3] == 429
