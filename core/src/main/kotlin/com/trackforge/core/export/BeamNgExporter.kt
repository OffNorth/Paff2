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

        val files = LinkedHashMap<String, ByteArray>()
        val root = "${id}_beamng"
        fun addFile(path: String, text: String) { files["$root/$path"] = text.toByteArray(Charsets.UTF_8) }

        addFile("data/centerline_local.csv", buildString {
            append("index,x_east_m,y_north_m,z_up_m,width_m\n")
            pts.indices.forEach { append("$it,${n(xs[it])},${n(ys[it])},${n(zs[it])},${n(width)}\n") }
        })
        addFile("data/centerline.geojson", GeoJsonExporter.export(c))
        val nodes = buildJsonArray { pts.indices.forEach { i -> add(buildJsonArray { add(xs[i]); add(ys[i]); add(zs[i]); add(width) }) } }
        val road = buildJsonObject {
            put("name", "trackforge_${slug(c.name)}")
            put("internalName", "trackforge_road")
            put("class", "DecalRoad")
            put("persistentId", UUID.nameUUIDFromBytes(c.id.toByteArray()).toString())
            put("__parent", "trackforge_roads")
            put("position", buildJsonArray { add(xs[0]); add(ys[0]); add(zs[0]) })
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
        val margin = 300.0
        val tb = BBox.around(origin, maxOf(bbox.widthMeters, bbox.heightMeters) / 2 + margin)
        addFile("data/terrain_request.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("note", "Bounding box (WGS84) à télécharger auprès d'un MNT (SRTM, IGN RGE ALTI, Copernicus GLO-30…) pour fabriquer le heightmap.")
            put("south", tb.south); put("west", tb.west); put("north", tb.north); put("east", tb.east)
            put("origin", buildJsonObject { put("lat", origin.lat); put("lon", origin.lon) })
            put("terrainSizeMeters", Math.ceil(maxOf(tb.widthMeters, tb.heightMeters)))
        }))
        val hm = terrain?.let { com.trackforge.core.terrain.Heightmap.render(it, tb, heightmapSize) }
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
        if (features != null) addScenery(files, root, features, loc, terrain, hm?.minH)
        val missing = buildJsonArray {
            if (features != null) add("décor : remplacer les volumes data/buildings.obj par les assets du jeu (noms à renseigner dans data/asset_mapping.template.json) ; arbres et lampadaires : positions seulement (scenery_placements.json), à instancier avec les assets du jeu")
            if (hm == null) add("terrain (.ter) / heightmap") else add("terrain (.ter) : importer data/heightmap_16bit.png dans le World Editor (non fait ici)"); add("materials & textures"); add("spawn point / playable level validation")
            if (ele == null) add("elevation of the track")
        }
        addFile("manifest.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("status", "INTERMEDIATE_EXPORT_NOT_A_PLAYABLE_MAP")
            put("generator", "TrackForge")
            put("circuit", c.name); put("closed", c.closed); put("lengthM", c.lengthM)
            put("localFrame", "x=east, y=north, z=up (metres), origin = bbox centre")
            put("origin", buildJsonObject { put("lat", origin.lat); put("lon", origin.lon) })
            put("elevation", if (ele != null) "from export (z relative to lowest point)" else "UNAVAILABLE: z=0 everywhere, not invented")
            put("missingForPlayableMap", missing)
        }))
        addFile("README_BEAMNG.txt", """
            TrackForge - export BeamNG.drive INTERMEDIAIRE
            ===============================================
            Circuit : ${c.name}

            Ce n'est PAS une map jouable. Contenu :
              data/centerline_local.csv     axe de piste en mètres (x=est, y=nord, z=haut) + largeur
              data/centerline.geojson       géométrie complète (WGS84) avec métadonnées
              data/terrain_request.json     emprise à télécharger dans un MNT pour fabriquer le heightmap
              data/buildings.obj            (si présent) bâtiments extrudés OSM + scenery_placements.json (positions, hauteurs, bois, eau)
              data/asset_mapping.template.json  à compléter avec les noms d'assets de votre BeamNG (non devinés)
              data/heightmap_16bit.png      (si présent) heightmap 16 bits réel + data/heightmap.json (échelle, emprise)
              levels/$id/                   squelette de niveau : info.json + DecalRoad (items.level.json)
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
     * so [asset_mapping.template.json] is left for the user to fill from their installation.
     */
    private fun addScenery(
        files: MutableMap<String, ByteArray>, root: String, f: com.trackforge.core.osm.OsmFeatures, loc: Geo.Local,
        terrain: com.trackforge.core.terrain.HeightField?, hmMin: Double?,
    ) {
        fun fmt(d: Double) = String.format(Locale.US, "%.3f", d)
        fun ground(x: Double, y: Double): Double {
            val ll = loc.toLatLon(x, y)
            return (terrain?.sample(ll.lat, ll.lon) ?: return 0.0) - (hmMin ?: 0.0)
        }
        val obj = StringBuilder("# TrackForge — volumes de bâtiments extrudés depuis OSM (mètres locaux : x=est, y=nord, z=haut)\n# Toits plats ; hauteurs estimées signalées dans placements.json\n")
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
                    put("osmWayId", b.id); put("kind", b.kind)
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
            put("note", "Source OSM. Hauteur 'heightKnown=false' = estimée (6 m), jamais mesurée. Relations multipolygones (grands lacs/forêts, cours intérieures) absentes.")
            fun pointList(l: List<com.trackforge.core.osm.PointFeature>) = buildJsonArray {
                for (t in l) add(buildJsonObject {
                    val x = loc.x(t.pos); val y = loc.y(t.pos)
                    put("osmNodeId", t.id); put("pos", buildJsonArray { add(x); add(y); add(ground(x, y)) })
                    put("heightM", t.heightM); put("heightKnown", t.heightKnown)
                })
            }
            put("trees", pointList(f.trees)); put("streetLamps", pointList(f.lamps))
            put("buildings", placements); put("woods", polys(com.trackforge.core.osm.AreaKind.WOOD)); put("water", polys(com.trackforge.core.osm.AreaKind.WATER))
        }).toByteArray(Charsets.UTF_8)
        files["$root/data/asset_mapping.template.json"] = prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("README", "À COMPLÉTER avec les noms réels des assets de TON installation BeamNG (TrackForge n'y a pas accès et ne les devine pas). Servira à remplacer les volumes OBJ par les bâtiments/arbres du jeu.")
            put("building_shape", JsonNull); put("tree_forest_item", JsonNull); put("street_lamp_shape", JsonNull); put("road_material", "road_asphalt_2lane (nom non vérifié)")
        }).toByteArray(Charsets.UTF_8)
    }

    fun zip(files: Map<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((p, b) in files) { z.putNextEntry(ZipEntry(p)); z.write(b); z.closeEntry() }
        }
        return bos.toByteArray()
    }
}
