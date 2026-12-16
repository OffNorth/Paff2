"""TrackForge optional backend.

The Android app works standalone. This service is for teams that want to protect public OSM servers:
a caching/rate-limited gateway for Overpass, elevation and Nominatim.
"""
from __future__ import annotations

import hashlib
import json
import math
import os
import time
from collections import defaultdict, deque
from pathlib import Path
from typing import Optional

import httpx
from fastapi import FastAPI, HTTPException, Query, Request
from pydantic import BaseModel, Field

CACHE_DIR = Path(os.environ.get("TF_CACHE_DIR", "./cache"))
OVERPASS_URLS = [u for u in os.environ.get("TF_OVERPASS_URLS", "https://overpass-api.de/api/interpreter,https://overpass.kumi.systems/api/interpreter").split(",") if u]
NOMINATIM_URL = os.environ.get("TF_NOMINATIM_URL", "https://nominatim.openstreetmap.org/search")
ELEVATION_URL = os.environ.get("TF_ELEVATION_URL", "https://api.open-meteo.com/v1/elevation")
MAX_AREA_KM2 = float(os.environ.get("TF_MAX_AREA_KM2", "60"))
CACHE_TTL_S = int(os.environ.get("TF_CACHE_TTL_DAYS", "7")) * 86400
RATE_LIMIT_PER_MIN = int(os.environ.get("TF_RATE_LIMIT_PER_MIN", "30"))
USER_AGENT = "TrackForge-backend/0.1 (OpenStreetMap data consumer)"

ROAD_CLASSES = {"motorway", "trunk", "primary", "secondary", "tertiary", "residential", "unclassified", "service", "track"}

app = FastAPI(title="TrackForge backend", version="0.1.0")
_hits: dict[str, deque] = defaultdict(deque)
_last_nominatim = 0.0


def _client() -> httpx.AsyncClient:
    """Overridable in tests."""
    return httpx.AsyncClient(timeout=90, headers={"User-Agent": USER_AGENT})


app.state.client_factory = _client


def rate_limit(request: Request) -> None:
    ip = request.client.host if request.client else "?"
    now = time.time()
    q = _hits[ip]
    while q and now - q[0] > 60:
        q.popleft()
    if len(q) >= RATE_LIMIT_PER_MIN:
        raise HTTPException(429, "Trop de requêtes : réessayez dans une minute.")
    q.append(now)


def area_km2(s: float, w: float, n: float, e: float) -> float:
    lat = math.radians((s + n) / 2)
    return abs(n - s) * 111.32 * abs(e - w) * 111.32 * math.cos(lat)


def build_query(s: float, w: float, n: float, e: float, classes: set[str]) -> str:
    alt = "|".join(sorted(c + "|" + c + "_link" for c in classes))
    return (
        "[out:json][timeout:60];\n"
        f'way["highway"~"^({alt})$"]["area"!="yes"]["access"!~"^(no|private)$"]({s},{w},{n},{e});\n'
        "out geom;"
    )


def _cache_get(key: str) -> Optional[bytes]:
    f = CACHE_DIR / key
    if f.exists() and time.time() - f.stat().st_mtime < CACHE_TTL_S:
        return f.read_bytes()
    return None


def _cache_put(key: str, data: bytes) -> None:
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    (CACHE_DIR / key).write_bytes(data)


@app.get("/health")
async def health() -> dict:
    return {"status": "ok"}


@app.get("/api/roads")
async def roads(
    request: Request,
    south: float = Query(..., ge=-90, le=90), west: float = Query(..., ge=-180, le=180),
    north: float = Query(..., ge=-90, le=90), east: float = Query(..., ge=-180, le=180),
    classes: str = "motorway,trunk,primary,secondary,tertiary,residential,unclassified",
):
    rate_limit(request)
    if north <= south or east <= west:
        raise HTTPException(400, "Emprise invalide")
    a = area_km2(south, west, north, east)
    if a > MAX_AREA_KM2:
        raise HTTPException(413, f"Zone trop grande ({a:.1f} km², max {MAX_AREA_KM2:.0f} km²)")
    cls = {c.strip() for c in classes.split(",")} & ROAD_CLASSES
    if not cls:
        raise HTTPException(400, "Aucune catégorie de route valide")
    # snap to ~100 m so that small pans share the cache
    key_src = f"{south:.3f}|{west:.3f}|{north:.3f}|{east:.3f}|{sorted(cls)}"
    key = "roads_" + hashlib.sha1(key_src.encode()).hexdigest() + ".json"
    cached = _cache_get(key)
    if cached:
        return json.loads(cached)
    query = build_query(south, west, north, east, cls)
    last_err = "inconnue"
    async with app.state.client_factory() as c:
        for url in OVERPASS_URLS:
            try:
                r = await c.post(url, data={"data": query})
                if r.status_code == 200 and r.text.lstrip().startswith("{"):
                    _cache_put(key, r.content)
                    return r.json()
                last_err = f"HTTP {r.status_code}"
            except httpx.HTTPError as ex:
                last_err = str(ex)
    stale = (CACHE_DIR / key)
    if stale.exists():
        return json.loads(stale.read_bytes())
    raise HTTPException(502, f"Overpass indisponible ({last_err})")


class ElevationRequest(BaseModel):
    points: list[tuple[float, float]] = Field(..., description="[[lat, lon], ...]", max_length=2000)


@app.post("/api/elevation")
async def elevation(req: ElevationRequest, request: Request):
    rate_limit(request)
    out: list[Optional[float]] = [None] * len(req.points)
    async with app.state.client_factory() as c:
        for i in range(0, len(req.points), 100):
            chunk = req.points[i : i + 100]
            params = {"latitude": ",".join(f"{p[0]:.5f}" for p in chunk), "longitude": ",".join(f"{p[1]:.5f}" for p in chunk)}
            r = await c.get(ELEVATION_URL, params=params)
            if r.status_code != 200:
                raise HTTPException(502, f"Service d'altitude indisponible (HTTP {r.status_code})")
            vals = r.json().get("elevation")
            if not isinstance(vals, list) or len(vals) != len(chunk):
                raise HTTPException(502, "Réponse d'altitude invalide")
            out[i : i + len(chunk)] = vals
    return {"elevation": out, "source": "Copernicus DEM via configured API (~90 m)"}


@app.get("/api/geocode")
async def geocode(request: Request, q: str = Query(..., min_length=2)):
    global _last_nominatim
    rate_limit(request)
    key = "geo_" + hashlib.sha1(q.lower().encode()).hexdigest() + ".json"
    cached = _cache_get(key)
    if cached:
        return json.loads(cached)
    wait = 1.1 - (time.time() - _last_nominatim)
    if wait > 0:
        import asyncio
        await asyncio.sleep(wait)
    _last_nominatim = time.time()
    async with app.state.client_factory() as c:
        r = await c.get(NOMINATIM_URL, params={"format": "jsonv2", "limit": 6, "q": q})
    if r.status_code != 200:
        raise HTTPException(502, f"Nominatim indisponible (HTTP {r.status_code})")
    _cache_put(key, r.content)
    return r.json()
