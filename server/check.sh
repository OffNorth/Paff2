#!/usr/bin/env bash
# Vérifie un serveur Overpass : ./check.sh https://overpass.exemple.fr [lat lon]
# Teste le statut, puis une requête réelle de routes (même forme que celle de TrackForge) autour d'un point.
set -euo pipefail
BASE="${1:?usage: check.sh https://domaine [lat lon]}"; LAT="${2:-48.4}"; LON="${3:--4.55}"
echo "== statut"; curl -sS --max-time 20 "$BASE/api/status" | head -5
Q="[out:json][timeout:45];way[\"highway\"~\"^(primary|secondary|tertiary|residential|unclassified)\$\"]($(python3 -c "print(f'{$LAT-0.01},{$LON-0.015},{$LAT+0.01},{$LON+0.015}')"));out geom;"
echo "== requête routes autour de $LAT,$LON"
T0=$(date +%s.%N)
N=$(curl -sS --max-time 90 --data-urlencode "data=$Q" "$BASE/api/interpreter" | python3 -c "import sys,json; print(len(json.load(sys.stdin)['elements']))")
echo "$N routes en $(python3 -c "import time;print(round(time.time()-$T0,1))") s"
[ "$N" -gt 0 ] && echo "OK" || { echo "ÉCHEC : 0 route (import terminé ? zone couverte par l'extrait ?)"; exit 1; }
