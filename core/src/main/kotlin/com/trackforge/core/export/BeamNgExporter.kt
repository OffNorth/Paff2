package com.trackforge.core.export

import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.Geo
import com.trackforge.core.model.Circuit
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * BeamNG.drive **intermediate** export.
 *
 * What it really produces: a project folder with the track centre-line in the level's local metric
 * frame (CSV + GeoJSON), a DecalRoad item written in BeamNG's level JSON style, a level `info.json`
 * skeleton, and a terrain bounding box + procedure to build the heightmap from an external DEM.
 *
 * What it does NOT produce: a terrain (.ter), materials, a spawn point or a playable level.
 * The DecalRoad node layout follows BeamNG's documented items.level.json but has not been loaded
 * in-game by this project. See README_BEAMNG.txt in the archive.
 */
object BeamNgExporter {
    fun slug(name: String) = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "circuit" }

    /** [terrain] (real elevation data) adds a 16-bit heightmap covering exactly the exported terrain box. */
    fun export(
        c: Circuit, terrain: com.trackforge.core.terrain.HeightField? = null,
        /** Terrain grid size (power of two). 0 = automatic: ≤ 2 m between samples, 256…2048. */
        heightmapSize: Int = 0,
        features: com.trackforge.core.osm.OsmFeatures? = null,
        /** For each scenery kind OSM doesn't provide (buildings, trees, lamps), add a clearly labelled FICTIONAL one. */
        fakeSceneryIfMissing: Boolean = false,
        /** Smooth the road for a game spline (constrained to stay within the carriageway). */
        smoothRoad: Boolean = true,
    ): Map<String, ByteArray> {
        val pts = c.pathForExport()
        require(pts.size >= 3) { "Circuit trop court" }
        val bbox = BBox.of(pts)
        val origin = bbox.center
        val loc = Geo.Local(origin)
        val ele = c.elevationsForExport()?.takeIf { e -> e.all { it != null } }?.map { it!! }
        val zMin = ele?.minOrNull() ?: 0.0
        val id = "trackforge_" + slug(c.name)
        val width = c.config.trackWidth
        val xs = pts.map { loc.x(it) }; val ys = pts.map { loc.y(it) }
        val zs = pts.indices.map { i -> if (ele != null) ele[i] - zMin else 0.0 }
        fun n(d: Double) = String.format(Locale.US, "%.3f", d)
        val margin = 300.0
        val side = maxOf(bbox.widthMeters, bbox.heightMeters) + 2 * margin
        val tb = BBox.around(origin, side / 2)
        val gridSize = if (heightmapSize > 0) heightmapSize else TerrainGrid.sizeFor(side)
        val hm = terrain?.let { com.trackforge.core.terrain.Heightmap.render(it, tb, gridSize, squareM = side) }
        val grid = hm?.let { TerrainGrid.from(it) }
        // Road altitude. With a terrain, ALWAYS the terrain under the road, so road, ground, buildings and trees share one datum
        // (the circuit's own elevations may come from another source and disagree by metres). Else the circuit's elevations, else none.
        val zSource = when { grid != null -> "terrain"; ele != null -> "track"; else -> null }
        val roadZ: List<Double>? = when (zSource) {
            "terrain" -> xs.indices.map { grid!!.sample(xs[it], ys[it]) }
            "track" -> zs
            else -> null
        }
        val sm = if (smoothRoad) RoadSmoother.smooth(xs, ys, roadZ, c.closed, maxDeviationM = minOf(width / 2, 3.0)) else null
        val rx = sm?.xs?.toList() ?: xs; val ry = sm?.ys?.toList() ?: ys
        val rz = sm?.zs?.toList() ?: roadZ ?: List(rx.size) { 0.0 }
        val carved = grid?.carveRoad(rx.toDoubleArray(), ry.toDoubleArray(), rz.toDoubleArray(), width / 2)
        val ground: (Double, Double) -> Double = { x, y -> grid?.sample(x, y) ?: 0.0 }

        val files = LinkedHashMap<String, ByteArray>()
        val root = "${id}_beamng"
        fun addFile(path: String, text: String) { files["$root/$path"] = text.toByteArray(Charsets.UTF_8) }
        fun line(o: JsonObject) = compactJson.encodeToString(JsonObject.serializer(), o) + "\n"
        fun arr(vararg v: Double) = buildJsonArray { v.forEach { add(it) } }

        addFile("data/centerline_local.csv", buildString {
            append("index,x_east_m,y_north_m,z_up_m,width_m\n")
            pts.indices.forEach { append("$it,${n(xs[it])},${n(ys[it])},${n(roadZ?.get(it) ?: 0.0)},${n(width)}\n") }
        })
        addFile("data/centerline.geojson", GeoJsonExporter.export(c))
        if (sm != null) addFile("data/centerline_smooth_local.csv", buildString {
            append("index,x_east_m,y_north_m,z_up_m,width_m\n")
            rx.indices.forEach { append("$it,${n(rx[it])},${n(ry[it])},${n(rz[it])},${n(width)}\n") }
        })
        addFile("data/road_mesh.obj", roadMeshObj(rx, ry, rz.map { it + 0.03 }, width, c.name))
        val nodes = buildJsonArray { rx.indices.forEach { i -> add(buildJsonArray { add(rx[i]); add(ry[i]); add(rz[i]); add(width) }) } }
        val decalRoad = line(buildJsonObject {
            put("name", "trackforge_${slug(c.name)}")
            put("internalName", "trackforge_road")
            put("class", "DecalRoad")
            put("persistentId", UUID.nameUUIDFromBytes(c.id.toByteArray()).toString())
            put("__parent", "trackforge_roads")
            put("position", arr(rx[0], ry[0], rz[0]))
            // TrackForge's own material (defined in art/shapes/trackforge/main.materials.json): no dependency on stock names.
            // The decal lies on the terrain, under the road mesh; it gives BeamNG's AI/navigation a road graph.
            put("material", "tf_asphalt"); put("textureLength", BeamNgLevelScenery.ROAD_TEX_LENGTH_M)
            put("improvedSpline", true)
            put("overObjects", false)
            put("drivability", 1.0)
            put("nodes", nodes)
        })
        addFile("data/terrain_request.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("note", "Emprise (WGS84) du terrain du niveau. Pour un relief plus fin que celui fourni, télécharger un MNT (IGN RGE ALTI, Copernicus GLO-30…) sur cette zone.")
            put("south", tb.south); put("west", tb.west); put("north", tb.north); put("east", tb.east)
            put("origin", buildJsonObject { put("lat", origin.lat); put("lon", origin.lon) })
            put("terrainSizeMeters", side)
        }))

        // ---------------- terrain: real .ter + TerrainBlock + terrain material
        val maxH = grid?.maxHeight()
        if (grid != null && hm != null && maxH != null) {
            files["$root/levels/$id/theTerrain.ter"] = grid.ter(listOf("tf_grass"), maxH)
            files["$root/data/heightmap_16bit.png"] = grid.png(maxH)
            files["$root/levels/$id/art/terrains/tf_grass_b.png"] = grassTexture(512)
            addFile("levels/$id/theTerrain.terrain.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
                put("version", 9); put("datafile", "/levels/$id/theTerrain.ter"); put("size", grid.size)
                put("heightMapSize", grid.size * grid.size); put("heightMapItemSize", 2)
                put("layerMapSize", grid.size * grid.size); put("layerMapItemSize", 1)
                put("materials", buildJsonArray { add("tf_grass") })
            }))
            addFile("levels/$id/art/terrains/main.materials.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
                put("tf_TerrainMaterialTextureSet", buildJsonObject {
                    put("name", "tf_TerrainMaterialTextureSet"); put("class", "TerrainMaterialTextureSet")
                    put("baseTexSize", buildJsonArray { add(512); add(512) }); put("detailTexSize", buildJsonArray { add(512); add(512) }); put("macroTexSize", buildJsonArray { add(512); add(512) })
                })
                put("tf_grass", buildJsonObject {
                    put("name", "tf_grass"); put("internalName", "tf_grass"); put("class", "TerrainMaterial")
                    put("groundmodelName", "GRASS"); put("baseColorBaseTex", "/levels/$id/art/terrains/tf_grass_b.png")
                    put("macroDistances", buildJsonArray { listOf(0, 10, 100, 3000).forEach { add(it) } })
                    put("detailDistances", buildJsonArray { listOf(0, 0, 30, 60).forEach { add(it) } })
                })
            }) + "\n")
            addFile("data/heightmap.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
                put("file", "heightmap_16bit.png"); put("sizePx", grid.size); put("bitDepth", 16); put("rowZero", "nord")
                put("squareSizeM", grid.spacing); put("terrainSideM", grid.sideM); put("maxHeightM", maxH)
                put("baseAltitudeM", hm.minH); put("sourceResolutionMetersPerPixel", hm.sourceMetersPerPixel)
                put("terrainPosition", arr(grid.x0, grid.y0, 0.0))
                put("roadCarveMaxChangeM", carved ?: 0.0)
                put("south", tb.south); put("west", tb.west); put("north", tb.north); put("east", tb.east)
                put("source", "Terrarium (SRTM/…) — lissé, sans ponts ni remblais ; terrain mis à la hauteur de la route lissée sous la chaussée, raccordé sur 12 m")
                put("note", "Altitude réelle = baseAltitudeM + valeur/65536 × maxHeightM (convention BeamNG). Déjà utilisé par levels/$id/theTerrain.ter ; à importer seulement si tu refais le terrain à la main (squareSize = squareSizeM, position = terrainPosition).")
            }))
        }

        // ---------------- scenery: OSM first; per kind, fictional fallback if asked
        val osmB = features?.buildings.orEmpty(); val osmT = features?.trees.orEmpty(); val osmL = features?.lamps.orEmpty()
        val woods = features?.areas.orEmpty().filter { it.kind == com.trackforge.core.osm.AreaKind.WOOD }
        val roadIdx = FakeScenery.SegIndex(rx.toDoubleArray(), ry.toDoubleArray())
        val woodTrees = FakeScenery.fillWoods(woods, loc, roadIdx, width / 2, c.id.hashCode().toLong(), osmB)
        val fake = if (fakeSceneryIfMissing && (osmB.isEmpty() || (osmT.isEmpty() && woodTrees.isEmpty()) || osmL.isEmpty()))
            FakeScenery.generate(rx.toDoubleArray(), ry.toDoubleArray(), c.closed, width, loc, c.id.hashCode().toLong()) else null
        val bSrc = when { osmB.isNotEmpty() -> "OSM"; fake != null && fake.features.buildings.isNotEmpty() -> "FICTIF"; else -> "aucun" }
        val tSrc = when {
            osmT.isNotEmpty() && woodTrees.isNotEmpty() -> "OSM (arbres cartographiés + bois OSM remplis d'arbres à positions générées)"
            osmT.isNotEmpty() -> "OSM"; woodTrees.isNotEmpty() -> "bois OSM remplis d'arbres (positions générées dans les vrais bois)"
            fake != null -> "FICTIF"; else -> "aucun"
        }
        val lSrc = when { osmL.isNotEmpty() -> "OSM"; fake != null -> "FICTIF"; else -> "aucun" }
        val bldgs = if (bSrc == "OSM") osmB else if (bSrc == "FICTIF") fake!!.features.buildings else emptyList()
        val trees = (osmT + woodTrees).ifEmpty {
            fake?.features?.trees.orEmpty().filter { t -> val x = loc.x(t.pos); val y = loc.y(t.pos); osmB.none { b -> FakeScenery.inside(b, loc, x, y, 3.0) } }
        }
        val lamps = osmL.ifEmpty { fake?.features?.lamps.orEmpty() }
        val scenery = com.trackforge.core.osm.OsmFeatures(bldgs, features?.areas.orEmpty(), trees, lamps)
        val anyScenery = bldgs.isNotEmpty() || trees.isNotEmpty() || lamps.isNotEmpty() || scenery.areas.isNotEmpty()
        val allFake = anyScenery && listOf(bSrc, lSrc).all { it != "OSM" } && osmT.isEmpty() && woodTrees.isEmpty() && features?.areas.isNullOrEmpty()
        val sceneryLabel = buildJsonObject { put("buildings", bSrc); put("trees", tSrc); put("streetLamps", lSrc) }
        if (anyScenery) addScenery(files, root, scenery, loc, ground, if (allFake) "FICTIF" else if (fake != null) "MIXTE" else "OSM")
        val lvl = BeamNgLevelScenery.write(files, root, id, scenery, loc, ground, c.id.hashCode().toLong(), fake = bSrc == "FICTIF", road = Triple(rx, ry, rz), roadWidth = width)
        addFile("levels/$id/main/MissionGroup/trackforge_roads/items.level.json", decalRoad + lvl.roadItem)

        // ---------------- level structure
        fun simGroup(name: String, parent: String?) = buildJsonObject { put("class", "SimGroup"); put("name", name); if (parent != null) put("__parent", parent) }
        val h0 = hypot(rx[1] - rx[0], ry[1] - ry[0]).takeIf { it > 1e-9 } ?: 1.0
        val fdx = (rx[1] - rx[0]) / h0; val fdy = (ry[1] - ry[0]) / h0
        addFile("levels/$id/main/items.level.json", line(simGroup("MissionGroup", null)))
        addFile("levels/$id/main/MissionGroup/items.level.json", buildString {
            for (g in listOf("PlayerDropPoints", "Sky", "trackforge_roads")) append(line(simGroup(g, "MissionGroup")))
            if (lvl.sceneryItems.isNotEmpty()) append(line(simGroup("trackforge_scenery", "MissionGroup")))
            lvl.forestObject?.let { append(line(it)) }
            if (grid != null && maxH != null) append(line(buildJsonObject {
                put("class", "TerrainBlock"); put("name", "theTerrain"); put("__parent", "MissionGroup")
                put("terrainFile", "/levels/$id/theTerrain.ter"); put("materialTextureSet", "tf_TerrainMaterialTextureSet")
                put("squareSize", grid.spacing); put("maxHeight", maxH); put("screenError", 16); put("castShadows", true)
                put("position", arr(grid.x0, grid.y0, 0.0))
            }))
        })
        addFile("levels/$id/main/MissionGroup/PlayerDropPoints/items.level.json", line(buildJsonObject {
            put("name", "spawn_default"); put("class", "SpawnSphere"); put("__parent", "PlayerDropPoints")
            put("position", arr(rx[0] + fdx * 10, ry[0] + fdy * 10, ground(rx[0] + fdx * 10, ry[0] + fdy * 10).let { if (grid != null) it else rz[0] } + 0.5))
            // facing along the road: Torque forward is +Y, so the matrix maps (0,1,0) to the road direction
            put("rotationMatrix", arr(fdy, fdx, 0.0, -fdx, fdy, 0.0, 0.0, 0.0, 1.0))
            put("dataBlock", "SpawnSphereMarker"); put("radius", 5); put("enabled", "1")
        }))
        addFile("levels/$id/main/MissionGroup/Sky/items.level.json", buildString {
            append(line(buildJsonObject {
                put("name", "theLevelInfo"); put("class", "LevelInfo"); put("__parent", "Sky")
                put("canvasClearColor", buildJsonArray { add(1); add(1); add(1); add(255) }); put("fogDensity", 4e-05)
                put("globalEnviromentMap", "BNG_Sky_01_cubemap"); put("gravity", -9.81); put("nearClip", 0.1); put("visibleDistance", 8000)
            }))
            append(line(buildJsonObject {
                put("name", "sunsky"); put("class", "ScatterSky"); put("__parent", "Sky"); put("position", arr(0.0, 0.0, 100.0))
                put("azimuth", 57.3); put("elevation", 50); put("skyBrightness", 40); put("flareType", "BNG_Sunflare_3"); put("flareScale", 5)
            }))
            append(line(buildJsonObject {
                put("name", "tod"); put("class", "TimeOfDay"); put("__parent", "Sky"); put("position", arr(0.0, 0.0, 100.0))
                put("axisTilt", 10); put("play", false); put("dayLength", 86400); put("startTime", 0.1); put("time", 0.1)
                put("latitude", origin.lat); put("longitude", origin.lon)
            }))
        })
        if (lvl.sceneryItems.isNotEmpty()) addFile("levels/$id/main/MissionGroup/trackforge_scenery/items.level.json", lvl.sceneryItems)
        addFile("levels/$id/info.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("title", c.name)
            put("description", "Généré par TrackForge depuis OpenStreetMap" + (if (grid != null) " et un relief réel" else "") + ". Niveau expérimental, non testé dans le jeu par TrackForge.")
            put("authors", "TrackForge")
            put("size", buildJsonArray { add(side.roundToInt()); add(side.roundToInt()) })
            put("defaultSpawnPointName", "spawn_default")
            put("spawnPoints", buildJsonArray { add(buildJsonObject { put("objectname", "spawn_default"); put("translationId", "Départ du circuit") }) })
        }))
        addFile("data/beamng_assets.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("used", "Modèles et textures générés par TrackForge, inclus dans le niveau (levels/$id/art/shapes/trackforge/) : route, sapin, feuillu, lampadaire, bâtiments. Aucun nom d'asset du jeu n'est requis.")
            put("forestItems", buildJsonArray { lvl.typesUsed.forEach { add(it) } })
            put("optionalStockTrees", buildJsonObject {
                put("note", "Pour essayer les vrais arbres du jeu : remplacer shapeFile dans levels/$id/art/forest/managedItemData.json par un de ces chemins. " + BeamNgAssets.SOURCE)
                put("paths", buildJsonArray { BeamNgAssets.TREES.forEach { add(it.path) } })
            })
            put("optionalStockStreetLamp", BeamNgAssets.LAMP.path + " (non vérifié)")
            put("counts", buildJsonObject { put("trees", lvl.treeCount); put("streetLamps", lvl.lampCount); put("buildings", lvl.buildingCount) })
            put("sources", sceneryLabel)
        }))
        val missing = buildJsonArray {
            add("validation en jeu : rien n'a été chargé dans BeamNG par TrackForge")
            if (grid == null) add("terrain : aucun relief téléchargé — utiliser « inclure relief » dans l'appli (sinon pas de sol)")
            else add("terrain .ter : format documenté, mais ordre des lignes et codage des noms de matériaux supposés (Torque3D) — si le sol est faux, importer data/heightmap_16bit.png dans le World Editor")
            add("modèles : simples (low-poly) générés par TrackForge ; arbres sans collision")
            add("textures : sol en couleur unie (herbe), pas de textures de détail")
            if (zSource == null) add("altitude de la route")
        }
        addFile("manifest.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("status", if (grid != null) "EXPERIMENTAL_LEVEL_UNTESTED_IN_GAME" else "INTERMEDIATE_EXPORT_NOT_A_PLAYABLE_MAP")
            put("generator", "TrackForge")
            put("circuit", c.name); put("closed", c.closed); put("lengthM", c.lengthM)
            put("localFrame", "x=east, y=north, z=up (metres), origin = bbox centre")
            put("origin", buildJsonObject { put("lat", origin.lat); put("lon", origin.lon) })
            put("elevation", when (zSource) {
                "terrain" -> "road on the real terrain (z relative to baseAltitudeM of data/heightmap.json), smoothed; terrain laid to the road under the carriageway"
                "track" -> "from export (z relative to lowest point); no terrain"
                else -> "UNAVAILABLE: z=0 everywhere, not invented"
            })
            put("scenery", sceneryLabel)
            if (sm != null) put("roadSmoothing", buildJsonObject {
                put("method", "rééchantillonnage ${n(sm.spacingM)} m + lissage contraint (écart max autorisé ${n(minOf(width / 2, 3.0))} m)")
                put("nodes", sm.size); put("maxDeviationM", sm.maxDeviationM)
                put("minRadiusBeforeM", sm.minRadiusBeforeM.takeIf { it.isFinite() } ?: -1.0); put("minRadiusAfterM", sm.minRadiusAfterM.takeIf { it.isFinite() } ?: -1.0)
                sm.maxGradeBeforePct?.let { put("maxGradeBeforePct", it) }; sm.maxGradePct?.let { put("maxGradeAfterPct", it) }
                put("note", "Le lissage arrondit les angles vifs d'OSM sans sortir de la chaussée ; il ne rend pas une route de ville praticable à haute vitesse.")
            })
            put("missingForPlayableMap", missing)
        }))
        addFile("README_BEAMNG.txt", """
            TrackForge - niveau BeamNG.drive EXPERIMENTAL
            =============================================
            Circuit : ${c.name}

            ${if (grid != null) "Niveau complet généré (terrain, route, décor, ciel, point de départ), JAMAIS testé dans le jeu par TrackForge." else "Pas de relief téléchargé : pas de terrain, donc pas jouable. Dans l'appli : Exporter > « inclure relief + bâtiments », puis réexporter."}

            INSTALLATION (Windows) :
              1. Copier le dossier levels/ de cette archive dans le dossier utilisateur de BeamNG :
                 %LOCALAPPDATA%\BeamNG.drive\<version>\levels\   (ou dans un mod : mods/unpacked/trackforge/levels/)
                 => on doit obtenir ...\levels\$id\info.json
              2. Lancer BeamNG > Freeroam > choisir « ${c.name} ».
              3. Si le sol est absent ou faux : World Editor > Terrain > importer data/heightmap_16bit.png
                 (squareSize, maxHeight et position dans data/heightmap.json).

            Contenu :
              levels/$id/theTerrain.ter       terrain (${grid?.size ?: 0}×${grid?.size ?: 0}, ${grid?.spacing?.let { n(it) } ?: "-"} m entre points), herbe unie
              levels/$id/main/...             route (maillage 3D texturé + DecalRoad), décor, ciel, point de départ (spawn_default)
              levels/$id/art/shapes/trackforge/  modèles .dae + textures + main.materials.json générés par TrackForge :
                                              route, sapin, feuillu, lampadaire, bâtiments (aucun asset du jeu requis)
              levels/$id/art/forest/, forest/ la forêt (arbres TrackForge)
              data/centerline_smooth_local.csv  axe lissé ; data/road_mesh.obj ruban de route ; data/centerline_local.csv axe OSM brut
              data/heightmap_16bit.png        le même relief en image (avec la route intégrée)
              data/buildings.obj, data/scenery_placements.json  décor en formats ouverts
              manifest.json                   sources (OSM / FICTIF), lissage, points non vérifiés

            Décor : bâtiments ${bSrc}, arbres ${tSrc}, lampadaires ${lSrc}.
            FICTIF = inventé par TrackForge, ne représente pas le lieu réel.

            EN CAS DE PROBLÈME : ouvrir la console du jeu (touche ² ou ~) ou le fichier beamng.log du dossier utilisateur
            (en général %LOCALAPPDATA%\BeamNG.drive\<version>\beamng.log) et chercher « trackforge » : les lignes
            d'erreur disent quel fichier manque ou ne se charge pas.
        """.trimIndent() + "\n")
        return files
    }

    /**
     * Scenery from OSM: extruded building volumes (OBJ, local metres), exact placements (centroid, footprint, height) and woods/water polygons.
     * BeamNG's own assets (building shapes, trees, road materials) are NOT referenced: their names can't be verified outside the game,
     * The game-ready version (stock trees/lamps, buildings as COLLADA) is written by [BeamNgLevelScenery].
     */
    private fun addScenery(
        files: MutableMap<String, ByteArray>, root: String, f: com.trackforge.core.osm.OsmFeatures, loc: Geo.Local,
        ground: (Double, Double) -> Double, source: String,
    ) {
        val fake = source == "FICTIF"
        fun idKey(id: Long, osm: String) = if (id < 0) "fakeId" else osm
        fun fmt(d: Double) = String.format(Locale.US, "%.3f", d)
        val obj = StringBuilder(if (fake) "# TrackForge — DÉCOR FICTIF (aucun bâtiment OSM ici) : volumes générés, ne représentent pas le lieu réel\n" else "").append("# TrackForge — volumes de bâtiments extrudés (mètres locaux : x=est, y=nord, z=haut)\n# Toits plats ; hauteurs estimées signalées dans placements.json\n")
        var vBase = 1
        val placements = buildJsonArray {
            for (b in f.buildings) {
                val ring = b.footprint.map { loc.x(it) to loc.y(it) }.let { if (com.trackforge.core.osm.Poly.area2(it) < 0) it.reversed() else it }
                if (ring.size < 3 || com.trackforge.core.osm.Poly.absArea(ring) < 4.0) continue
                val gz = ring.map { ground(it.first, it.second) }
                val top = gz.min() + b.heightM
                obj.append("o building_${b.id}\n")
                ring.forEachIndexed { i, p -> obj.append("v ${fmt(p.first)} ${fmt(p.second)} ${fmt(gz[i])}\n") }
                ring.forEach { p -> obj.append("v ${fmt(p.first)} ${fmt(p.second)} ${fmt(top)}\n") }
                val m = ring.size
                for (k in 0 until m) { val k1 = (k + 1) % m; obj.append("f ${vBase + k} ${vBase + k1} ${vBase + m + k1} ${vBase + m + k}\n") }
                for (t in com.trackforge.core.osm.Poly.triangulate(ring)) obj.append("f ${vBase + m + t[0]} ${vBase + m + t[1]} ${vBase + m + t[2]}\n")
                vBase += 2 * m
                add(buildJsonObject {
                    put(idKey(b.id, "osmWayId"), b.id); put("kind", b.kind)
                    put("centroid", buildJsonArray { add(ring.map { it.first }.average()); add(ring.map { it.second }.average()); add(gz.average()) })
                    put("heightM", b.heightM); put("heightKnown", b.heightKnown)
                    put("footprint", buildJsonArray { ring.forEach { add(buildJsonArray { add(it.first); add(it.second) }) } })
                })
            }
        }
        files["$root/data/buildings.obj"] = obj.toString().toByteArray(Charsets.UTF_8)
        fun polys(kind: com.trackforge.core.osm.AreaKind) = buildJsonArray {
            f.areas.filter { it.kind == kind }.forEach { a -> add(buildJsonArray { a.ring.forEach { add(buildJsonArray { add(loc.x(it)); add(loc.y(it)) }) } }) }
        }
        files["$root/data/scenery_placements.json"] = prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("source", source)
            if (source != "OSM") put("warning", "Les éléments à identifiant négatif (fakeId) sont générés par TrackForge : décor FICTIF (stands, tribune, maisons, arbres, lampadaires inventés hors de la route) ou arbres placés dans les vrais bois OSM. Ils ne correspondent à aucun objet réel.")
            put("note", "Source OSM. Hauteur 'heightKnown=false' = estimée (6 m), jamais mesurée. Relations multipolygones (grands lacs/forêts, cours intérieures) absentes.")
            fun pointList(l: List<com.trackforge.core.osm.PointFeature>) = buildJsonArray {
                for (t in l) add(buildJsonObject {
                    val x = loc.x(t.pos); val y = loc.y(t.pos)
                    put(idKey(t.id, "osmNodeId"), t.id); put("pos", buildJsonArray { add(x); add(y); add(ground(x, y)) })
                    put("heightM", t.heightM); put("heightKnown", t.heightKnown)
                })
            }
            put("trees", pointList(f.trees)); put("streetLamps", pointList(f.lamps))
            put("buildings", placements); put("woods", polys(com.trackforge.core.osm.AreaKind.WOOD)); put("water", polys(com.trackforge.core.osm.AreaKind.WATER))
        }).toByteArray(Charsets.UTF_8)
    }

    /** Flat road ribbon following the smoothed line (2 vertices per node, quads), in the same local frame as the CSV. */
    private fun roadMeshObj(x: List<Double>, y: List<Double>, z: List<Double>, width: Double, name: String): String {
        fun f(d: Double) = String.format(Locale.US, "%.3f", d)
        val sb = StringBuilder("# TrackForge — ruban de route lissé « $name » (mètres locaux : x=est, y=nord, z=haut), largeur ${f(width)} m\no road\n")
        val n = x.size; val h = width / 2
        for (i in 0 until n) {
            val a = maxOf(0, i - 1); val b = minOf(n - 1, i + 1)
            var tx = x[b] - x[a]; var ty = y[b] - y[a]; val l = Math.hypot(tx, ty).takeIf { it > 1e-9 } ?: 1.0
            tx /= l; ty /= l
            sb.append("v ${f(x[i] - ty * h)} ${f(y[i] + tx * h)} ${f(z[i])}\n").append("v ${f(x[i] + ty * h)} ${f(y[i] - tx * h)} ${f(z[i])}\n")
        }
        for (i in 0 until n - 1) { val l0 = 2 * i + 1; sb.append("f $l0 ${l0 + 1} ${l0 + 3} ${l0 + 2}\n") }
        return sb.toString()
    }

    /** Plain grass base colour with a little noise (512 px, power of two as BeamNG requires). */
    private fun grassTexture(size: Int): ByteArray {
        val rnd = java.util.Random(7)
        val px = IntArray(size * size) {
            val k = rnd.nextInt(21) - 10
            val r = (78 + k).coerceIn(0, 255); val g = (104 + k).coerceIn(0, 255); val b = (52 + k / 2).coerceIn(0, 255)
            (r shl 16) or (g shl 8) or b
        }
        return PngWriter.rgb8(size, size, px)
    }

    fun zip(files: Map<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((p, b) in files) { z.putNextEntry(ZipEntry(p)); z.write(b); z.closeEntry() }
        }
        return bos.toByteArray()
    }
}
