# TrackForge

Application Android (Kotlin + Jetpack Compose + MapLibre) qui transforme de **vraies routes OpenStreetMap** en circuits automobiles : exploration, éditeur manuel, générateur automatique de boucles, analyse (virages, rayons, dénivelé), personnalisation de la piste et exports GPX / GeoJSON / KML / BeamNG (intermédiaire).

> **Statut honnête (v0.1.0)** — lisez la section [Ce qui est vérifié, et ce qui ne l'est pas](#ce-qui-est-vérifié-et-ce-qui-ne-lest-pas) avant de compter sur quoi que ce soit.

## Installer l'APK

`dist/TrackForge-0.10.0.apk` (≈ 32 Mo, arm64 + armv7, Android 8.0+).
Autorisez l'installation depuis une source inconnue, puis installez. L'APK est signé avec la clé de debug Android : suffisant pour l'installer, pas pour publier sur le Play Store (voir [Signer pour publier](#signer-pour-publier)).

## Compiler

Prérequis : JDK 17+ (testé avec 21), SDK Android (platform 34, build-tools 34.0.0). Renseignez `sdk.dir` dans `local.properties`.

```bash
./gradlew :core:test                 # moteur géographique (32 tests)
./gradlew :app:testDebugUnitTest     # style de carte + GeoJSON
./gradlew :app:assembleDebug         # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease       # app/build/outputs/apk/release/app-release.apk
```

Par défaut seuls `arm64-v8a` et `armeabi-v7a` sont embarqués ; ajoutez `x86_64` dans `app/build.gradle.kts` (`abiFilters`) pour un émulateur.

## Architecture

```
core/      Kotlin/JVM pur (aucune dépendance Android) — tout le moteur, testable sans appareil
  geo/        haversine, projections locales, ré-échantillonnage, simplification
  osm/        requête + parsing Overpass, filtre « routes carrossables »
  graph/      graphe topologique (jonctions = nœuds OSM partagés), Dijkstra, sens uniques
  generator/  recherche de boucles, scoring par type de circuit, dédoublonnage
  editor/     CircuitBuilder (suite de tronçons réels), PolylineEditor (points), fusion
  analysis/   virages, rayons, épingles, lignes droites, dénivelé, difficulté
  model/      Circuit, TrackConfig, géométrie de piste (ruban, barrières, stands)
  export/     GPX, GeoJSON, KML, BeamNG (intermédiaire)
  io/         import GPX/GeoJSON, bibliothèque locale (JSON, écritures atomiques)
app/       Android : Compose (5 onglets), MapLibre, clients réseau (Overpass, Nominatim, altitude), cache disque
backend/   FastAPI optionnel : passerelle Overpass/altitude/géocodage avec cache et limitation de débit
demo/      3 circuits de démonstration (GPX, GeoJSON, KML)
```

Interface, moteur géographique et exports sont séparés : `core` ne dépend pas d'Android, et `app` ne contient aucun algorithme géographique.

## Les cinq onglets

| Onglet | Ce qu'il fait |
|---|---|
| **Explorer** | Carte sombre OSM, recherche de lieux ou de coordonnées (`45.1, 6.2`), géolocalisation (avec autorisation), chargement des routes de la vue, filtre par catégorie (motorway → service, + track), infos de la route touchée (nom, classe, revêtement, vitesse max, sens), mesure de distance, satellite si une source est configurée. |
| **Éditeur** | Touchez une route pour démarrer, puis les suivantes. Un tronçon non adjacent est relié par le **plus court chemin sur les routes réelles** ; s'il n'existe pas, l'action est refusée — jamais de segment artificiel. Annuler/rétablir, retirer le dernier tronçon, fermer la boucle (plus court retour réel), inverser (refusé en sens unique), mode « points » (déplacer, ajouter, supprimer des points de contrôle), départ/arrivée, chronométrage, stands, largeur de piste, accotements, bordures, dégagements, barrières. |
| **Générateur** | Rayon, longueur min/max, type (technique, rapide, montagneux, sinueux, urbain, rallye, mixte), nombre de virages, difficulté, dénivelé. Récupère le réseau, construit le graphe, cherche des boucles, les note, supprime les doublons, affiche le classement avec le détail du score. |
| **Mes circuits** | Sauvegarde locale (hors ligne), renommer, dupliquer, supprimer, modifier, statistiques, export/partage, import GPX/GeoJSON, fusion de deux tracés ouverts dont les extrémités se touchent. |
| **Réglages** | Serveurs Overpass / Nominatim / tuiles / satellite / altitude / relief, durée du cache, vidage du cache. |

## Le moteur

### Graphe
Les routes OSM sont découpées en tronçons entre **jonctions** (nœuds partagés par plusieurs ways, ou extrémités). Deux routes ne sont connectées que si elles partagent un nœud OSM : un pont ou un tunnel qui en croise une autre n'est jamais relié (testé). Les sens uniques et les ronds-points sont respectés.

### Générateur de boucles
Pour chaque point de départ (jonctions, par degré décroissant), une recherche en profondeur randomisée et bornée construit des boucles **sans jonction ni tronçon répété**, avec élagage `longueur + distance à vol d'oiseau au départ ≤ max`, interdiction des demi-tours, budget de temps et annulation. Les arêtes sont tirées avec un poids selon le type demandé (courbure, classe de route, revêtement). Les boucles sont évaluées avec l'analyseur, notées, puis dédoublonnées (recouvrement > 50 % de la longueur commune ⇒ rejet). Le résultat est **déterministe pour une graine donnée**.

**Score (0–100)** : longueur, densité de virages (trapèze selon le type), lignes droites, intérêt technique (épingles, rayons), variété des courbures, continuité (angles aux jonctions, même route), revêtement, dénivelé (si l'altitude est connue), nombre de virages et difficulté souhaités. Les poids dépendent du type.

> Ce sont des **boucles routières candidates**, pas des circuits homologués. Elles empruntent des routes ouvertes à la circulation : respectez le code de la route.

### Analyse
Le tracé est ré-échantillonné tous les 5 m ; la courbure est estimée sur une fenêtre de ±15 m. Un virage = courbure > 1/250 m regroupée (≥ 15° cumulés). Classes : **épingle** (≥ 120° et rayon ≤ 45 m), **serré** (< 50 m), **moyen** (< 100 m), **rapide** (≥ 100 m). Ligne droite = rayon > 600 m sur ≥ 100 m. La vitesse affichée est `√(µ·g·R)` avec µ = 0,8 : **indicative** (route plane et sèche), pas une vitesse de course. Dénivelé : lissage + hystérésis de 3 m. Difficulté : score 0–100 (densité, épingles, rayons médians, pente) — une heuristique documentée dans `TrackAnalyzer`, pas une norme.

**Données manquantes** : sans altitude, aucun dénivelé n'est affiché ni inventé ; un avertissement l'indique et un bouton propose de les récupérer. Les circuits de démo n'ont pas d'altitude.

## Configuration des API

Tout est dans l'onglet **Réglages** (et surchargeable par `Prefs`).

| Service | Défaut | Pour un usage sérieux |
|---|---|---|
| Overpass | 4 miroirs publics essayés à tour de rôle ; zones > 10 km² découpées en tuiles mises en cache séparément | Votre propre instance Overpass, ou le backend ci-dessous |
| Tuiles | `tile.openstreetmap.org` | Un fournisseur de tuiles ou un serveur auto-hébergé : la [politique d'usage OSM](https://operations.osmfoundation.org/policies/tiles/) interdit l'usage intensif |
| Nominatim | `nominatim.openstreetmap.org` (1 requête/s respectée) | Instance dédiée |
| Altitude | API compatible Open-Meteo (Copernicus DEM, ≈ 90 m) | Instance auto-hébergée ou MNT local |
| Satellite | vide (désactivé) | Une source d'imagerie **que vous avez le droit d'utiliser** |
| Relief 3D | vide | Tuiles `raster-dem` encodage *terrarium* |

Limites : zone ≤ 60 km² par requête Overpass (message clair au-delà), cache disque 7 jours (réglable) réutilisable hors connexion, reprise sur le cache périmé si le réseau échoue, 429/504 gérés avec repli sur le miroir suivant.

### Backend optionnel (FastAPI)

```bash
cd backend && python -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt && python -m pytest -q       # 5 tests
uvicorn app.main:app --host 0.0.0.0 --port 8000
```
`GET /api/roads` (cache + limite de surface + limitation de débit), `POST /api/elevation`, `GET /api/geocode`. Variables : `TF_OVERPASS_URLS`, `TF_CACHE_DIR`, `TF_MAX_AREA_KM2`, `TF_RATE_LIMIT_PER_MIN`… L'application **n'en dépend pas** ; l'utiliser demande d'adapter les URL dans les réglages (le backend renvoie du JSON Overpass brut). **PostGIS n'est pas utilisé** : le besoin ne s'est pas présenté (graphe en mémoire, cache fichier).

## Exports

| Format | Contenu |
|---|---|
| GPX 1.1 | Trace (altitudes seulement si connues), waypoints départ/chronos, extension `tf:circuit` (largeur, bordures, barrières…) |
| GeoJSON | Axe + métadonnées/stats, **surface de piste** (polygone), barrières, stands, points départ/chronos |
| KML | Axe, surface, barrières, repères, `ExtendedData` |
| BeamNG | **Export intermédiaire** — voir ci-dessous |

### BeamNG.drive — ce que fait vraiment l'export
Une archive `.zip` contenant : l'axe en mètres locaux (`centerline_local.csv`), le GeoJSON, un objet **DecalRoad** au style des `items.level.json`, un `info.json` de niveau, l'emprise du terrain à télécharger (`terrain_request.json`), un `manifest.json` marqué `INTERMEDIATE_EXPORT_NOT_A_PLAYABLE_MAP` et un `README_BEAMNG.txt`.
**Non généré** : terrain (`.ter`/heightmap), matériaux, point d'apparition, validation en jeu. Le format du DecalRoad suit la structure documentée mais **n'a pas été chargé dans BeamNG** par ce projet. Sans altitude, z = 0 (indiqué, pas inventé). Un vrai export de niveau (terrain depuis MNT, routes ancrées) est la prochaine étape logique.

## Ce qui est vérifié, et ce qui ne l'est pas

**Vérifié (exécuté ici) :**
- 32 tests du moteur (`core`) : filtrage des routes, topologie (pas de fausse connexion), sens uniques, virages/épingles/rayons sur formes connues, dénivelé, générateur (boucles fermées, bornes de longueur et de rayon, aucune répétition, déterminisme, absence de boucle dans un arbre), éditeur (annuler/rétablir, fermeture, refus des routes non connectées, sens unique), fusion, round-trips GPX/GeoJSON, KML bien formé, archive BeamNG, bibliothèque locale.
- 5 tests du backend (cache, limite de surface, lots de 100 pour l'altitude, limitation de débit).
- Le style de carte généré est conforme à la spécification MapLibre (validateur officiel `gl-style-validate`, 3 variantes) ; les GeoJSON produits sont valides.
- L'APK se compile, est installable (signature debug) et déclare les bonnes permissions.

**Non vérifié :**
- **Essais sur appareil limités** : l'app a été lancée par l'utilisateur sur un Xiaomi (Android 17). Vu fonctionner : démarrage, carte, géolocalisation, chargement du réseau routier réel, génération de circuits sur de vraies routes, fiche d'un circuit. **Pas encore testés** : éditeur (tracé, points, départ/chronos/stands), export/partage/import, fusion, 3D, mesure, recherche de lieux. Attendez-vous à des défauts.
- **Tests automatisés sur réseaux synthétiques** : l'environnement de build ne joignait pas Overpass ; les tests du moteur utilisent des réseaux OSM synthétiques au format Overpass. Sur appareil, Overpass et la génération ont fonctionné sur de vraies routes. Les performances sur de grandes zones denses (≈ 60 km² de ville) restent à mesurer.
- Le générateur ne garantit pas de trouver une boucle : cela dépend du réseau (le message l'explique).

**Écarts avec le cahier des charges :**
- **Satellite** : disponible seulement si vous configurez une source d'imagerie licenciée.
- **Mode 3D** (phase 8) : vue inclinée + rotation automatique du circuit. Le **relief réel** n'est actif que si une source `raster-dem` est configurée, et n'a pas été testé.
- **« Fusionner plusieurs segments »** : le tracé se construit déjà comme une suite fusionnée ; la fusion explicite existe entre deux circuits sauvegardés.
- **« Déplacer les points de contrôle »** : par sélection puis toucher de la nouvelle position (pas de glisser-déposer). Le tracé en mode points est réduit à des points de contrôle (≤ 1,5 m d'écart) et marqué *modifié manuellement*.
- Pas de glissé, pas de ligne de temps, pas de partage « lien » : le partage passe par la feuille de partage Android (fichier).
- La vitesse théorique en virage est une estimation grossière (voir plus haut).

## Signer pour publier

```bash
keytool -genkey -v -keystore trackforge.jks -alias trackforge -keyalg RSA -keysize 2048 -validity 10000
```
Puis déclarez un `signingConfig` de release dans `app/build.gradle.kts`. La minification R8 est désactivée à dessein tant que l'app n'a pas été testée sur appareil (JNI MapLibre, sérialisation).

## Données et licences

Données routières © contributeurs OpenStreetMap, sous licence ODbL ; l'attribution est affichée sur la carte. Altitudes : Copernicus DEM via l'API configurée (≈ 90 m, précision limitée : les pentes sont lissées). Ce logiciel ne vous autorise pas à rouler sur route ouverte comme sur circuit.

## Feuille de route

1. Premiers essais sur appareil, correction des défauts d'ergonomie.
2. Mesures sur de vraies zones (temps de génération, mémoire), tuilage des grandes zones.
3. Export BeamNG complet : terrain depuis MNT, routes ancrées, niveau chargeable.
4. Relief 3D validé, glisser-déposer des points, profil de vitesse plus réaliste.


## Relief 3D réel (v0.1.6)

Bouton « Relief 3D réel » dans le détail d'un circuit : télécharge les tuiles d'altitude Terrarium (AWS Open Data, SRTM/…, sans clé), construit un maillage 80×80 et le rend en 3D (orbite au doigt, pincer pour zoomer, exagération verticale réglable). Le tracé est plaqué sur le terrain. Limites assumées : résolution réelle affichée (≈ 5–40 m/px selon le zoom), pas de ponts/remblais, et si des tuiles manquent le relief est refusé plutôt qu'inventé. Ce n'est **pas** encore une map jouable BeamNG (export intermédiaire seulement). Non testé sur appareil ; le rendu a été vérifié sur une image générée par les tests (`TF_RENDER=fichier.png`).

Depuis v0.1.7 : « Simuler 3D » sur chaque circuit candidat du générateur ouvre ce relief avant enregistrement (bouton « Enregistrer ce circuit » inclus).

## Back-test (v0.1.10)

`StressTests` (core) : 420 circuits générés (3 tailles de réseau × 7 types × 4 graines) vérifiés un par un (boucle fermée, arcs enchaînés sur routes réelles, sens uniques respectés, pas de tronçon répété, bornes de longueur/rayon, jamais de pont, aucun saut artificiel) ; 400 tracés aléatoires dans l'analyseur (doublons, NaN, altitudes partielles) ; 60 circuits aléatoires exportés puis relus (GPX/KML via parseur XML, GeoJSON, ZIP BeamNG sans chemin dangereux) ; 2000 cas géodésiques. Ce back-test a révélé un vrai bug (tri avec clé aléatoire → crash « Comparison method violates its general contract » du générateur), corrigé. Lint Android : 0 erreur. Non couvert : exécution sur appareil et réseau Overpass réel.

## Serveur Overpass auto-hébergé

Voir `server/README.md` (docker-compose + HTTPS Caddy + script `check.sh`). Non exécuté en environnement de dev : à valider au premier démarrage.

## Nouveautés v0.2.0

- **Hors ligne** : bouton « Enregistrer cette zone hors ligne » (Explorer) : routes OSM + tuiles de relief gardées dans le stockage de l'app (non purgé par le système) → générateur, relief 3D et export fonctionnent sans réseau sur cette zone.
- **Générateur** : aperçu en direct des meilleures boucles pendant la recherche ; « Arrêter et garder » conserve les boucles déjà trouvées ; filtres : éviter les rues résidentielles, exclure les routes limitées à ≤ X km/h, exclure des noms de rues, pente max (appliquée une fois les altitudes connues).
- **Relief 3D** : survol animé du circuit (caméra qui suit le tracé, ×1/×2/×4, vitesse constante : repérage, pas un profil réel).
- **Tour estimé** et **temps par secteur** (modèle simple d'adhérence et d'accélération/freinage ; indicatif).
- **BeamNG** : option « heightmap réel » : PNG 16 bits (relief Terrarium) calé sur l'emprise du terrain + `heightmap.json` (échelle, emprise, résolution réelle des données). Toujours un export intermédiaire : pas de .ter ni de map jouable.
- **CI** (`.github/workflows/ci.yml`) : tests, lint, APK, validation du style, backend, démarrage sur émulateur.

Non réalisé (honnêtement) : texture satellite sur le relief 3D, moteur 3D OpenGL, déplacement de points depuis la 3D, partage par QR code / lien, thème clair, anglais, mise en page tablette, et surtout le test sur appareil réel (à faire par l'utilisateur).

## Nouveautés v0.3.0

- **Moteur 3D refait** : rendu GPU (`drawVertices`, rastérisé par le GPU d'Android) avec un parcours des cellules du relief dans l'ordre arrière → avant (plus aucun tri), sommets projetés une seule fois par image, maillage 128×128. Ce n'est pas un pipeline OpenGL ES « brut » (non testable sans appareil) : le gain visé est CPU.
- **Texture** sur le relief : carte OSM, ou satellite si une URL de tuiles est renseignée dans Réglages (respecter les conditions du fournisseur).
- **Déplacer des points depuis la 3D** : mode « Déplacer des points » (toucher un point, puis l'endroit du relief) → « Ouvrir dans l'éditeur ». Le tracé est alors marqué modifié manuellement.
- **Partage par lien / QR** : `trackforge://c/…` (polyline compressée ; simplification annoncée si nécessaire, sans altitude ni réglages). Ouvre l'app depuis un QR scanné avec l'appareil photo (si le lecteur accepte les liens personnalisés), ou « Importer un lien » depuis le presse-papiers.
- **Thème** sombre / clair / système (fond de carte adapté en mode clair) ; panneaux limités à 640 dp de large sur tablette.

Non réalisé : traduction anglaise (toutes les chaînes sont écrites en dur en français dans le code : une traduction propre demande une extraction complète vers `strings.xml`), pipeline OpenGL ES natif, test sur appareil réel.

## Nouveautés v0.4.0 — bâtiments, eau, forêts

- **Vue 3D** : bâtiments extrudés depuis les empreintes OSM (hauteur `height` ou `building:levels`×3 m ; sinon **6 m estimés**, signalés en gris-bleu et comptés), lacs/rivières et forêts teintés sur le relief. Limites : toits plats, pas de relations multipolygones (grands lacs/forêts, cours intérieures), arbres individuels non générés, max 4000 bâtiments les plus proches, zone limitée à ~12 km².
- **Export BeamNG** : `data/buildings.obj` (volumes extrudés posés sur le heightmap), `data/scenery_placements.json` (positions, hauteurs, bois, eau) et `data/asset_mapping.template.json`. Les assets du jeu (bâtiments, arbres, matériaux de route) **ne sont pas utilisés** : leurs noms ne sont pas vérifiables hors du jeu ; le fichier de mapping est à compléter depuis votre installation.

## Nouveautés v0.5.0 — arbres et lampadaires

- **Vue 3D** : arbres (`natural=tree` : tronc + couronne conique ; hauteur OSM sinon 8 m **par défaut**) et lampadaires (`highway=street_lamp` : mât + lanterne ; hauteur OSM sinon 5 m **par défaut**), max 3000 / 1500 les plus proches. Seuls les éléments individuellement cartographiés dans OSM existent : une forêt ou un parc non détaillé n'a pas d'arbres générés (la forêt apparaît comme zone verte).
- **Export BeamNG** : `scenery_placements.json` contient aussi `trees` et `streetLamps` (position locale, altitude, hauteur, hauteur connue ou non) pour les instancier avec les assets du jeu (à nommer dans `asset_mapping.template.json`, non devinés).
- Cache OSM : nouveau format (les anciens fichiers « bâtiments » sont ignorés et retéléchargés).

## Nouveautés v0.6.0 — vraie route en 3D

Dans « Relief 3D réel », le tracé orange est remplacé par une route : bitume sombre, lignes de rive blanches, ligne centrale en pointillés et ligne d'arrivée à damier. Le chip « Route réaliste » permet de revenir au tracé surligné. De loin, la route est élargie pour rester visible. Les triangles qui passent derrière la caméra sont désormais découpés au lieu d'être supprimés (plus de trous au sol en vue de survol).

Limites : la largeur vient du réglage du circuit (pas de la largeur OSM), les lignes sont dessinées de façon uniforme (pas de marquages réels OSM), et le rendu n'a été vérifié ici que sur des images de synthèse, pas sur téléphone.

## Nouveautés v0.7.0 — route lissée et décor fictif pour BeamNG

- **Route lissée** : l'axe OSM (segments droits, angles vifs) est rééchantillonné tous les ~5 m puis lissé (relaxation puis « fairing » bi-laplacien). Aucun point ne s'écarte de plus de min(largeur/2, 3 m) de la route réelle : on reste sur la chaussée. L'altitude est lissée sur 40 m (supprime les marches du MNT, n'ajoute jamais de relief). Si le circuit n'a pas d'altitude mais que le relief réel a été téléchargé, la route prend l'altitude du terrain sous elle. Le DecalRoad utilise cet axe lissé. Nouveaux fichiers : `data/centerline_smooth_local.csv` et `data/road_mesh.obj` (ruban de route à importer comme mesh). Le `manifest.json` donne l'écart max, le rayon mini avant/après et la pente max avant/après.
- **Décor fictif** (case cochée par défaut dans l'export) : si OSM n'a aucun décor ou n'a pas été interrogé, l'export ajoute des stands et une tribune près de la ligne de départ, des maisons, des arbres et des lampadaires, tous placés hors de la route. C'est marqué **FICTIF** partout : `source: "FICTIF"`, identifiants négatifs `fakeId`, types `fictif_*`, hauteurs `heightKnown: false`, avertissement dans le manifest et dans le README de l'archive. Ce décor ne représente pas le lieu réel.

Limites : le lissage arrondit les angles d'une route de ville sans la rendre praticable à haute vitesse ; l'archive reste un export intermédiaire, pas une map jouable, et elle n'a pas été chargée dans BeamNG ici.

## Nouveautés v0.8.0 — décor BeamNG avec les modèles du jeu

L'export BeamNG écrit maintenant le décor (OSM ou fictif) dans les formats de niveau BeamNG documentés sur documentation.beamng.com :

- **Arbres → Forest** avec des arbres de base du jeu (chênes, hêtres, trembles, douglas d'East Coast USA ; pins radiata de West Coast USA). `levels/<id>/art/forest/managedItemData.json` (ForestItemData) + `levels/<id>/forest/<type>.forest4.json` (une ligne par arbre, rotation aléatoire, échelle ajustée à la hauteur voulue).
- **Lampadaires → TSStatic** d'un modèle de base du jeu (`/art/shapes/objects/pole_light_double.dae`).
- **Bâtiments → modèle COLLADA généré** (`art/shapes/trackforge/buildings.dae` + `main.materials.json`, toits plats, collision sur le maillage visible), placé par un TSStatic. Aucun bâtiment générique de base n'a pu être identifié de façon fiable, donc pas de faux nom.
- Hiérarchie de SimGroup complète : `main/items.level.json` → `MissionGroup` → `trackforge_roads`, `trackforge_scenery`, `theForest`.
- `data/beamng_assets.json` liste les modèles utilisés et leur provenance.

**Important :** TrackForge n'a pas accès aux fichiers du jeu. Les chemins des arbres et du lampadaire sont repris du mod open source BeamNG.Earth et **n'ont pas été vérifiés dans BeamNG ici**. Si un modèle manque dans ta version, modifie `shapeFile` dans `managedItemData.json` (arbres) ou `shapeName` dans `trackforge_scenery/items.level.json` (lampadaires). Le `.dae` des bâtiments a été validé avec un lecteur COLLADA (pycollada), pas dans le jeu. L'archive reste un export intermédiaire (pas de terrain `.ter`).

## v0.8.1 — correctif localisation

- « Position introuvable » : avant, seul le GPS était interrogé, et en intérieur il abandonne souvent au bout d'environ 30 s. Maintenant, l'appli affiche tout de suite la dernière position connue de toutes les sources (GPS, réseau, fused, passive). En parallèle, elle demande une position fraîche au fused (Android 12+), au réseau et au GPS : la première réponse gagne. Le message d'échec n'apparaît que si toutes les sources ont échoué et qu'aucune position n'est connue.
- Libellés de la barre du bas raccourcis (« Générer », « Circuits ») pour ne plus être coupés.

## Nouveautés v0.9.0 — vrai niveau BeamNG (expérimental)

Bug trouvé dans un export réel (« Circuit mixte 5 ») : la route était en moyenne **13,5 m sous le terrain** (de 5 à 17 m). Les altitudes du circuit et le relief venaient de deux sources différentes, avec deux zéros différents. C'est corrigé : avec un relief téléchargé, la route prend toujours l'altitude du terrain sous elle, et route, sol, bâtiments et arbres partagent la même référence.

Avec « inclure relief », l'archive contient maintenant un **niveau complet** :
- **Terrain `theTerrain.ter`** (format documenté par BeamNG, version 9) + `TerrainBlock`, avec 2 m maximum entre deux points (grille 256 à 2048). Le sol est d'une seule couleur (herbe).
- **Route posée sur le terrain** : sous la chaussée (+1 m), le sol est mis à la hauteur de la route lissée, puis raccordé au relief réel sur 12 m. Le reste du relief n'est pas modifié.
- **Arbres dans les bois OSM** : les bois cartographiés sont remplis d'arbres tous les ~9 m. Le bois est réel, mais les positions des arbres sont générées (identifiants négatifs).
- **Décor fictif par catégorie** : s'il manque seulement les lampadaires ou seulement les arbres, seule cette catégorie est complétée, et elle est marquée FICTIF.
- **Ciel et départ** : soleil, heure du jour, et point de départ `spawn_default` au début de la route, dans le sens de la course. `info.json` est complété.
- **Installation** : la procédure est dans `README_BEAMNG.txt`.

Points **non vérifiés** (TrackForge n'a pas le jeu) : rien n'a été chargé dans BeamNG. Deux détails du `.ter` ne sont pas donnés par la documentation et sont repris de Torque3D, le moteur d'origine : l'ordre des lignes (du sud au nord) et le codage des noms de matériaux. Si le sol apparaît faux, il suffit d'importer `data/heightmap_16bit.png` dans le World Editor ; les réglages sont dans `data/heightmap.json`.

L'export se prépare maintenant en arrière-plan, avec un indicateur dans la fenêtre « Exporter ». Un niveau avec terrain prend environ 0,7 s sur PC et plusieurs secondes sur téléphone ; avant, l'appli se figeait pendant ce temps.

## Nouveautés v0.10.0 — route et décor visibles dans BeamNG

Retour de test dans BeamNG : la route ne s'affichait pas et il manquait du décor. Les causes les plus probables, puisque TrackForge ne peut pas lancer le jeu :
- Le DecalRoad utilisait un matériau du jeu au nom deviné (`road_asphalt_2lane`).
- Les arbres et le lampadaire pointaient vers des modèles du jeu repris d'un mod, non vérifiés.
- Les matériaux des bâtiments utilisaient un champ (`diffuseColor`) absent de la documentation actuelle.

Désormais, **tout ce que le niveau affiche est généré par TrackForge et inclus dans l'archive** (`levels/<id>/art/shapes/trackforge/`) :
- **Route = maillage 3D** (`road.dae`) : bitume texturé avec lignes de rive blanches et ligne centrale pointillée, 4 cm au-dessus du terrain, avec collision et bords descendant de 0,6 m pour qu'aucun trou n'apparaisse. Le DecalRoad reste en dessous, pour la navigation de l'IA, avec ce même matériau.
- **Arbres** : un sapin et un feuillu simples (`tf_tree_conifer.dae`, `tf_tree_broadleaf.dae`), placés en forêt BeamNG. Ils n'ont pas de collision.
- **Lampadaires** : un modèle de 8 m dont le bras est tourné vers la route.
- **Bâtiments** : murs et toits texturés.
- **Matériaux** au format v1.5 documenté (`main.materials.json`, `Stages[0].baseColorMap`), avec des textures PNG générées.
- Les chemins des arbres du jeu restent listés dans `data/beamng_assets.json`, pour qui veut les essayer.
- `README_BEAMNG.txt` explique où lire les erreurs (console, `beamng.log`).

Vérifié ici : tous les fichiers référencés existent dans l'archive, et les `.dae` se lisent avec pycollada (UV présentes, faces orientées vers l'extérieur). **Toujours pas vérifié dans le jeu.**
