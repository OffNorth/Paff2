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
        c: Circuit, terrain: com.trackforge.core.terrain.HeightField? = null, heightmapSize: Int = 1024,
        features: com.trackforge.core.osm.OsmFeatures? = null,
        /** When OSM gives no scenery (or none was fetched), add a clearly labelled FICTIONAL set (stands, trees, lamps, houses). */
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
        val tb = BBox.around(origin, maxOf(bbox.widthMeters, bbox.heightMeters) / 2 + margin)
        val hm = terrain?.let { com.trackforge.core.terrain.Heightmap.render(it, tb, heightmapSize) }
        // road altitude: the circuit's own elevations, else the real terrain under the road (relative to the heightmap minimum), else none
        val zSource = when {
            ele != null -> "track"
            hm != null && terrain != null -> "terrain"
            else -> null
        }
        val roadZ: List<Double>? = when (zSource) {
            "track" -> zs
            "terrain" -> pts.map { (terrain!!.sample(it.lat, it.lon) ?: hm!!.minH) - hm!!.minH }
            else -> null
        }
        val sm = if (smoothRoad) RoadSmoother.smooth(xs, ys, roadZ, c.closed, maxDeviationM = minOf(width / 2, 3.0)) else null
        val rx = sm?.xs?.toList() ?: xs; val ry = sm?.ys?.toList() ?: ys
        val rz = sm?.zs?.toList() ?: roadZ ?: List(rx.size) { 0.0 }

        val files = LinkedHashMap<String, ByteArray>()
        val root = "${id}_beamng"
        fun addFile(path: String, text: String) { files["$root/$path"] = text.toByteArray(Charsets.UTF_8) }

        addFile("data/centerline_local.csv", buildString {
            append("index,x_east_m,y_north_m,z_up_m,width_m\n")
            pts.indices.forEach { append("$it,${n(xs[it])},${n(ys[it])},${n(zs[it])},${n(width)}\n") }
        })
        addFile("data/centerline.geojson", GeoJsonExporter.export(c))
        if (sm != null) addFile("data/centerline_smooth_local.csv", buildString {
            append("index,x_east_m,y_north_m,z_up_m,width_m\n")
            rx.indices.forEach { append("$it,${n(rx[it])},${n(ry[it])},${n(rz[it])},${n(width)}\n") }
        })
        addFile("data/road_mesh.obj", roadMeshObj(rx, ry, rz, width, c.name))
        val nodes = buildJsonArray { rx.indices.forEach { i -> add(buildJsonArray { add(rx[i]); add(ry[i]); add(rz[i]); add(width) }) } }
        val road = buildJsonObject {
            put("name", "trackforge_${slug(c.name)}")
            put("internalName", "trackforge_road")
            put("class", "DecalRoad")
            put("persistentId", UUID.nameUUIDFromBytes(c.id.toByteArray()).toString())
            put("__parent", "trackforge_roads")
            put("position", buildJsonArray { add(rx[0]); add(ry[0]); add(rz[0]) })
            put("material", "road_asphalt_2lane")
            put("improvedSpline", true)
            put("overObjects", true)
            put("drivability", 1.0)
            put("nodes", nodes)
        }
        addFile("levels/$id/main/MissionGroup/trackforge_roads/items.level.json", compactJson.encodeToString(JsonObject.serializer(), road) + "\n")
        addFile("levels/$id/info.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("title", c.name)
            put("description", "Généré par TrackForge (export intermédiaire). Terrain non généré.")
            put("authors", "TrackForge")
            put("size", buildJsonArray { add(2048); add(2048) })
        }))
        addFile("data/terrain_request.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("note", "Bounding box (WGS84) à télécharger auprès d'un MNT (SRTM, IGN RGE ALTI, Copernicus GLO-30…) pour fabriquer le heightmap.")
            put("south", tb.south); put("west", tb.west); put("north", tb.north); put("east", tb.east)
            put("origin", buildJsonObject { put("lat", origin.lat); put("lon", origin.lon) })
            put("terrainSizeMeters", Math.ceil(maxOf(tb.widthMeters, tb.heightMeters)))
        }))
        if (hm != null) {
            files["$root/data/heightmap_16bit.png"] = hm.png
            addFile("data/heightmap.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
                put("file", "heightmap_16bit.png"); put("sizePx", hm.size); put("bitDepth", 16)
                put("minHeightM", hm.minH); put("maxHeightM", hm.maxH); put("heightScaleM", hm.heightScale)
                put("metersPerPixel", hm.metersPerPixel); put("sourceResolutionMetersPerPixel", hm.sourceMetersPerPixel)
                put("south", tb.south); put("west", tb.west); put("north", tb.north); put("east", tb.east)
                put("rowZero", "nord"); put("source", "Terrarium (SRTM/…) — lissé, sans ponts ni remblais")
                put("note", "Hauteur = minHeightM + valeur/65535 × heightScaleM. Résolution réelle des données = sourceResolutionMetersPerPixel ; le ré-échantillonnage ne crée pas de détail.")
            }))
        }
        val osmHas = features != null && (features.buildings.isNotEmpty() || features.areas.isNotEmpty() || features.trees.isNotEmpty() || features.lamps.isNotEmpty())
        val fake = if (!osmHas && fakeSceneryIfMissing)
            FakeScenery.generate(rx.toDoubleArray(), ry.toDoubleArray(), c.closed, width, loc, c.id.hashCode().toLong()) else null
        val sceneryLabel = when {
            osmHas -> "OSM"
            fake != null -> "FICTIF (généré par TrackForge, ne représente pas le lieu réel)"
            else -> "aucun"
        }
        val sceneryFeatures = if (osmHas) features!! else fake?.features
        if (sceneryFeatures != null) addScenery(files, root, sceneryFeatures, loc, terrain, hm?.minH, fake = !osmHas)
        val groundFn: (Double, Double) -> Double = { x, y -> val ll = loc.toLatLon(x, y); terrain?.sample(ll.lat, ll.lon)?.let { it - (hm?.minH ?: 0.0) } ?: 0.0 }
        val lvl = sceneryFeatures?.let { BeamNgLevelScenery.write(files, root, id, it, loc, groundFn, c.id.hashCode().toLong(), fake = !osmHas) }
        fun simGroup(name: String, parent: String?) = buildJsonObject { put("class", "SimGroup"); put("name", name); if (parent != null) put("__parent", parent) }
        addFile("levels/$id/main/items.level.json", compactJson.encodeToString(JsonObject.serializer(), simGroup("MissionGroup", null)) + "\n")
        addFile("levels/$id/main/MissionGroup/items.level.json", buildString {
            append(compactJson.encodeToString(JsonObject.serializer(), simGroup("trackforge_roads", "MissionGroup"))).append("\n")
            if (lvl != null && lvl.sceneryItems.isNotEmpty()) append(compactJson.encodeToString(JsonObject.serializer(), simGroup("trackforge_scenery", "MissionGroup"))).append("\n")
            lvl?.forestObject?.let { append(compactJson.encodeToString(JsonObject.serializer(), it)).append("\n") }
        })
        if (lvl != null && lvl.sceneryItems.isNotEmpty()) addFile("levels/$id/main/MissionGroup/trackforge_scenery/items.level.json", lvl.sceneryItems)
        if (lvl != null) addFile("data/beamng_assets.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("warning", BeamNgAssets.SOURCE + " Si un modèle manque dans ta version du jeu : modifier shapeFile dans levels/$id/art/forest/managedItemData.json (arbres) ou shapeName dans main/MissionGroup/trackforge_scenery/items.level.json (lampadaires).")
            put("trees", buildJsonArray { BeamNgAssets.TREES.filter { it.name in lvl.typesUsed }.forEach { t -> add(buildJsonObject { put("forestItem", t.name); put("shapeFile", t.path); put("refHeightM", t.heightM) }) } })
            put("streetLamp", BeamNgAssets.LAMP.path)
            put("buildings", "Pas de bâtiment générique de base identifié de façon fiable : modèle COLLADA généré par TrackForge (art/shapes/trackforge/buildings.dae, toits plats, matériaux tf_wall / tf_roof)")
            put("counts", buildJsonObject { put("trees", lvl.treeCount); put("streetLamps", lvl.lampCount); put("buildings", lvl.buildingCount) })
        }))
        val missing = buildJsonArray {
            if (osmHas || fake != null) add("décor : arbres (Forest) et lampadaires (TSStatic) utilisent des modèles de base BeamNG dont les chemins n'ont pas été vérifiés dans le jeu (voir data/beamng_assets.json) ; bâtiments = modèle .dae généré, toits plats")
            if (hm == null) add("terrain (.ter) / heightmap") else add("terrain (.ter) : importer data/heightmap_16bit.png dans le World Editor (non fait ici)"); add("materials & textures"); add("spawn point / playable level validation")
            if (ele == null) add("elevation of the track")
        }
        addFile("manifest.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("status", "INTERMEDIATE_EXPORT_NOT_A_PLAYABLE_MAP")
            put("generator", "TrackForge")
            put("circuit", c.name); put("closed", c.closed); put("lengthM", c.lengthM)
            put("localFrame", "x=east, y=north, z=up (metres), origin = bbox centre")
            put("origin", buildJsonObject { put("lat", origin.lat); put("lon", origin.lon) })
            put("elevation", when (zSource) {
                "track" -> "from export (z relative to lowest point)"
                "terrain" -> "sampled from the real terrain heightmap under the road (z relative to heightmap minHeightM)"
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
            TrackForge - export BeamNG.drive INTERMEDIAIRE
            ===============================================
            Circuit : ${c.name}

            Ce n'est PAS une map jouable. Contenu :
              data/centerline_local.csv     axe de piste brut OSM en mètres (x=est, y=nord, z=haut) + largeur
              data/centerline_smooth_local.csv  axe LISSÉ (points tous les ~5 m, sans angles vifs) : c'est lui qui sert au DecalRoad
              data/road_mesh.obj            ruban de route lissé (largeur réelle du réglage) à importer comme mesh si besoin
              data/centerline.geojson       géométrie complète (WGS84) avec métadonnées
              data/terrain_request.json     emprise à télécharger dans un MNT pour fabriquer le heightmap
              data/buildings.obj            (si présent) bâtiments extrudés + scenery_placements.json (positions, hauteurs, bois, eau)
                                            Décor : $sceneryLabel
              data/heightmap_16bit.png      (si présent) heightmap 16 bits réel + data/heightmap.json (échelle, emprise)
              levels/$id/                   squelette de niveau : info.json + DecalRoad (items.level.json)
                                            + décor : forêt (art/forest/managedItemData.json, forest/*.forest4.json) avec des arbres
                                              de base du jeu, lampadaires TSStatic, bâtiments en .dae (art/shapes/trackforge/)
              data/beamng_assets.json       modèles BeamNG utilisés et leur provenance (chemins NON vérifiés dans le jeu)
              manifest.json                 état de l'export et éléments manquants

            Non généré : terrain (.ter), matériaux, point d'apparition, validation en jeu.
            Le format du DecalRoad suit la structure des items.level.json de BeamNG mais n'a pas été
            chargé dans le jeu par TrackForge : vérifiez-le dans le World Editor.

            Procédure suggérée :
              1. Télécharger le MNT sur l'emprise de data/terrain_request.json.
              2. Créer un nouveau niveau dans le World Editor (heightmap 16 bits importé).
              3. Copier levels/$id/ dans le dossier de mods/levels de BeamNG, ouvrir le niveau.
              4. Recaler le DecalRoad sur le terrain (z du CSV est relatif) ou le reconstruire avec Road Architect
                 à partir de data/centerline_local.csv.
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
        terrain: com.trackforge.core.terrain.HeightField?, hmMin: Double?, fake: Boolean,
    ) {
        val idKey = if (fake) "fakeId" else "osmWayId"; val nodeKey = if (fake) "fakeId" else "osmNodeId"
        fun fmt(d: Double) = String.format(Locale.US, "%.3f", d)
        fun ground(x: Double, y: Double): Double {
            val ll = loc.toLatLon(x, y)
            return (terrain?.sample(ll.lat, ll.lon) ?: return 0.0) - (hmMin ?: 0.0)
        }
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
                    put(idKey, b.id); put("kind", b.kind)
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
            put("source", if (fake) "FICTIF" else "OSM")
            if (fake) put("warning", "Décor FICTIF généré par TrackForge parce qu'OSM ne fournit aucun décor ici : stands, tribune, maisons, arbres et lampadaires sont inventés, placés hors de la route. Ne représente pas le lieu réel.")
            put("note", "Source OSM. Hauteur 'heightKnown=false' = estimée (6 m), jamais mesurée. Relations multipolygones (grands lacs/forêts, cours intérieures) absentes.")
            fun pointList(l: List<com.trackforge.core.osm.PointFeature>) = buildJsonArray {
                for (t in l) add(buildJsonObject {
                    val x = loc.x(t.pos); val y = loc.y(t.pos)
                    put(nodeKey, t.id); put("pos", buildJsonArray { add(x); add(y); add(ground(x, y)) })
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

    fun zip(files: Map<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((p, b) in files) { z.putNextEntry(ZipEntry(p)); z.write(b); z.closeEntry() }
        }
        return bos.toByteArray()
    }
}
