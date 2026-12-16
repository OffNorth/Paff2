# Serveur Overpass auto-hébergé (TrackForge)

## Option A — Sur ton réseau local (sans VPS, sans domaine) ← la plus simple
Il te faut un ordinateur qui reste allumé quand tu utilises l'app (PC Windows/Mac/Linux avec **Docker Desktop**, ou un Raspberry Pi 4/5 en 64 bits), connecté au **même Wi-Fi** que le téléphone.

1. Installe Docker (Windows/Mac : Docker Desktop ; Linux : `docker` + `docker compose`).
2. Dans ce dossier `server/` : `cp .env.example .env` (Windows : copie le fichier et renomme-le en `.env`). Ignore `DOMAIN` ; garde la Bretagne ou change l'extrait (voir plus bas).
3. `docker compose -f docker-compose.local.yml up -d` puis suis l'import : `docker compose -f docker-compose.local.yml logs -f overpass` (Bretagne : 10–40 min ; attends « healthy » dans `docker ps`).
4. Trouve l'IP locale de l'ordinateur (Windows : `ipconfig`, Mac/Linux : `ip addr` / `ifconfig`), p. ex. `192.168.1.42`. Réserve cette IP dans ta box (« bail DHCP statique ») pour qu'elle ne change pas.
5. Teste : `./check.sh http://192.168.1.42:8080 48.4 -4.55` (ou ouvre `http://192.168.1.42:8080/api/status` dans le navigateur du téléphone). Sous Windows, autorise Docker dans le pare-feu quand il le demande.
6. Dans l'app, Réglages → Serveurs Overpass, en **première ligne** : `http://192.168.1.42:8080/api/interpreter`, en dessous les miroirs publics (secours). Hors de chez toi, le serveur local est injoignable : l'app bascule en ~3 s sur les miroirs publics.

Limites : disponible seulement sur ton Wi-Fi ; le HTTP clair est autorisé dans l'app (v0.1.11) pour cela, uniquement utile pour ce cas ; ne redirige jamais le port 8080 vers Internet (pas d'authentification). Pour l'utiliser partout, il faudrait un VPN (ex. Tailscale) ou le VPS de l'option B.

## Option B — Sur un VPS avec domaine et HTTPS

Remplace les serveurs publics Overpass (saturés, 504/429) par **ton** serveur : réponses rapides, aucune limite partagée.
Il héberge un **extrait régional** d'OpenStreetMap (pas la planète), mis à jour toutes les heures par les diffs Geofabrik.

> Statut honnête : ces fichiers n'ont **pas** pu être exécutés dans l'environnement de développement (pas de Docker daemon ni de réseau Overpass). Ils suivent la documentation de l'image `wiktorn/overpass-api` et de Caddy ; la première mise en route est à valider avec `check.sh`.

## Prérequis
- Un serveur Linux (VPS) avec Docker + Docker Compose, ports 80/443 ouverts.
- Un nom de domaine pointant dessus (**HTTPS obligatoire** : Android bloque le HTTP clair). Caddy obtient le certificat tout seul.
- Ressources indicatives pour une région comme la Bretagne : ~2 Go de RAM, ~10 Go de disque, import de 10–40 min. Un pays entier : 16+ Go de RAM, 100+ Go de disque, plusieurs heures.

## Installation
```bash
cd server
cp .env.example .env     # renseigner DOMAIN et l'extrait Geofabrik voulu
docker compose up -d
docker compose logs -f overpass   # suivre l'import initial
```
Quand l'import est fini (le healthcheck passe à `healthy`) :
```bash
./check.sh https://overpass.exemple.fr 48.4 -4.55   # doit afficher « N routes … OK »
```

## Brancher l'app
Réglages → Serveurs Overpass : mets ton URL **en premier** :
```
https://overpass.exemple.fr/api/interpreter
```
(les miroirs publics peuvent rester en dessous comme secours).

## Choisir une autre région
Dans `.env`, change les deux URL (liste : https://download.geofabrik.de). Ex. Île-de-France :
`.../europe/france/ile-de-france-latest.osm.pbf` et `.../ile-de-france-updates/`.
Si tu changes de région : `docker compose down -v` puis `up -d` (réimport complet).

## Sécurité / exploitation
- Seuls `/api/interpreter` et `/api/status` sont exposés ; Overpass lui-même n'a aucun port public.
- Il n'y a pas d'authentification : n'importe qui connaissant l'URL peut l'interroger. Pour le restreindre, ajoute du `basic_auth` dans le Caddyfile (l'app ne le gère pas encore) ou limite par IP/pare-feu/VPN.
- Données © contributeurs OpenStreetMap (ODbL) ; respecte les conditions de Geofabrik pour les téléchargements.
