package com.trackforge.core.export

import com.trackforge.core.geo.Geo
import com.trackforge.core.osm.OsmFeatures
import com.trackforge.core.osm.Poly
import kotlinx.serialization.json.*
import java.util.Locale
import kotlin.math.*
import kotlin.random.Random

/**
 * Stock BeamNG.drive shapes used for trees and street lamps.
 *
 * Provenance (TrackForge has no access to the game files, so none of these was loaded in-game here):
 * the paths are copied from the open-source BeamNG.Earth mod (trees.lua, PR #1545, "stock shapes"), heights are the
 * ones that file measured. Extension ".dae" follows the official docs ("level files usually reference the source shape path").
 * If a path is missing in your installation, edit `shapeFile` in art/forest/managedItemData.json (trees) or `shapeName`
 * in main/MissionGroup/trackforge_scenery/items.level.json (lamps).
 */
object BeamNgAssets {
    // Since v0.10 these stock paths are NOT used by default (a user reported the scenery missing in-game): TrackForge ships its own
    // models in the level. They stay listed in data/beamng_assets.json as optional replacements.
    class Shape(val name: String, val path: String, val heightM: Double, val conifer: Boolean = false)

    private const val ECA = "/levels/east_coast_usa/art/shapes/"
    private const val WCA = "/levels/west_coast_usa/art/shapes/"

    val TREES = listOf(
        Shape("tf_oak_sml_a", ECA + "trees/trees_oak/tree_oak_sml_a.dae", 8.6),
        Shape("tf_oak_sml_b", ECA + "trees/trees_oak/tree_oak_sml_b.dae", 9.5),
        Shape("tf_aspen_small_a", ECA + "trees/trees_aspen/tree_aspen_small_a.dae", 8.3),
        Shape("tf_beech_small_c", ECA + "trees/trees_beech/tree_beech_small_c.dae", 9.9),
        Shape("tf_oak_large_b", ECA + "trees/trees_oak/tree_oak_large_b.dae", 15.9),
        Shape("tf_beech_large_c", ECA + "trees/trees_beech/tree_beech_large_c.dae", 17.4),
        Shape("tf_douglasfir_small_b", ECA + "trees/trees_douglasfir/tree_douglasfir_small_b.dae", 11.2, conifer = true),
        Shape("tf_douglasfir_large_a", ECA + "trees/trees_douglasfir/tree_douglasfir_large_a.dae", 19.6, conifer = true),
        Shape("tf_pine_radiata_small", WCA + "trees/trees_conifer/pine_radiata_small.dae", 8.6, conifer = true),
        Shape("tf_pine_radiata_forest", WCA + "trees/trees_conifer/pine_radiata_forest.dae", 13.3, conifer = true),
    )

    /** Street lamp: BeamNG.Earth catalogue entry "streetlight_double_arm" (read from a summary of that file, less certain than the trees). */
    val LAMP = Shape("tf_streetlight", "/art/shapes/objects/pole_light_double.dae", 9.0)

    const val SOURCE = "Chemins copiés du mod open source BeamNG.Earth (trees.lua, PR #1545). NON vérifiés dans le jeu par TrackForge."

    /** Picks a stock tree for a wanted height: among the 3 closest heights, seeded so the export is reproducible. */
    fun treeFor(heightM: Double, rnd: Random): Shape {
        val near = TREES.sortedBy { abs(it.heightM - heightM) }.take(3)
        return near[rnd.nextInt(near.size)]
    }
}

/** Minimal COLLADA 1.4.1 writer (Z up, metres): positions, normals and UVs, one triangle list per material. */
internal class DaeMesh {
    private val pos = StringBuilder(); private val nor = StringBuilder(); private val uv = StringBuilder()
    private var vc = 0; private var nc = 0; private var tc = 0
    private val lists = LinkedHashMap<String, StringBuilder>(); private val counts = HashMap<String, Int>()
    val isEmpty get() = lists.isEmpty()
    private fun f(d: Double) = String.format(Locale.US, "%.4f", d)
    fun v(x: Double, y: Double, z: Double): Int { pos.append(f(x)).append(' ').append(f(y)).append(' ').append(f(z)).append(' '); return vc++ }
    fun n(x: Double, y: Double, z: Double): Int { val l = sqrt(x * x + y * y + z * z).takeIf { it > 1e-12 } ?: 1.0; nor.append(f(x / l)).append(' ').append(f(y / l)).append(' ').append(f(z / l)).append(' '); return nc++ }
    fun t(u: Double, w: Double): Int { uv.append(f(u)).append(' ').append(f(w)).append(' '); return tc++ }
    /** Triangle (counter-clockwise seen from the front): each corner = vertex, normal, uv indices. */
    fun tri(mat: String, a: IntArray, b: IntArray, c: IntArray) {
        val sb = lists.getOrPut(mat) { StringBuilder() }
        for (k in arrayOf(a, b, c)) sb.append(k[0]).append(' ').append(k[1]).append(' ').append(k[2]).append(' ')
        counts[mat] = (counts[mat] ?: 0) + 1
    }
    /** Quad a-b-c-d counter-clockwise, flat normal, UVs given per corner. */
    fun quad(mat: String, p: List<Triple<Double, Double, Double>>, uvs: List<Pair<Double, Double>>) {
        val (a, b, c) = Triple(p[0], p[1], p[2])
        val ux = b.first - a.first; val uy = b.second - a.second; val uz = b.third - a.third
        val wx = c.first - a.first; val wy = c.second - a.second; val wz = c.third - a.third
        val ni = n(uy * wz - uz * wy, uz * wx - ux * wz, ux * wy - uy * wx)
        val idx = p.indices.map { intArrayOf(v(p[it].first, p[it].second, p[it].third), ni, t(uvs[it].first, uvs[it].second)) }
        tri(mat, idx[0], idx[1], idx[2]); tri(mat, idx[0], idx[2], idx[3])
    }

    fun build(name: String, comment: String): String = buildString {
        append("""<?xml version="1.0" encoding="utf-8"?>
<COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
  <asset><contributor><authoring_tool>TrackForge</authoring_tool><comments>$comment</comments></contributor><unit name="meter" meter="1"/><up_axis>Z_UP</up_axis></asset>
  <library_effects>
""")
        for (m in lists.keys) append("""    <effect id="$m-effect"><profile_COMMON><technique sid="common"><lambert><diffuse><color>0.8 0.8 0.8 1</color></diffuse></lambert></technique></profile_COMMON></effect>
""")
        append("  </library_effects>\n  <library_materials>\n")
        for (m in lists.keys) append("""    <material id="$m" name="$m"><instance_effect url="#$m-effect"/></material>
""")
        append("""  </library_materials>
  <library_geometries>
    <geometry id="$name-mesh" name="$name">
      <mesh>
        <source id="$name-pos"><float_array id="$name-pos-array" count="${vc * 3}">${pos.toString().trim()}</float_array>
          <technique_common><accessor source="#$name-pos-array" count="$vc" stride="3"><param name="X" type="float"/><param name="Y" type="float"/><param name="Z" type="float"/></accessor></technique_common></source>
        <source id="$name-nor"><float_array id="$name-nor-array" count="${nc * 3}">${nor.toString().trim()}</float_array>
          <technique_common><accessor source="#$name-nor-array" count="$nc" stride="3"><param name="X" type="float"/><param name="Y" type="float"/><param name="Z" type="float"/></accessor></technique_common></source>
        <source id="$name-uv"><float_array id="$name-uv-array" count="${tc * 2}">${uv.toString().trim()}</float_array>
          <technique_common><accessor source="#$name-uv-array" count="$tc" stride="2"><param name="S" type="float"/><param name="T" type="float"/></accessor></technique_common></source>
        <vertices id="$name-vtx"><input semantic="POSITION" source="#$name-pos"/></vertices>
""")
        for ((m, sb) in lists) append("""        <triangles material="$m" count="${counts[m]}"><input semantic="VERTEX" source="#$name-vtx" offset="0"/><input semantic="NORMAL" source="#$name-nor" offset="1"/><input semantic="TEXCOORD" source="#$name-uv" offset="2" set="0"/><p>${sb.toString().trim()}</p></triangles>
""")
        append("""      </mesh>
    </geometry>
  </library_geometries>
  <library_visual_scenes>
    <visual_scene id="Scene" name="Scene">
      <node id="$name" name="$name" type="NODE">
        <instance_geometry url="#$name-mesh" name="$name"><bind_material><technique_common>
""")
        for (m in lists.keys) append("""          <instance_material symbol="$m" target="#$m"><bind_vertex_input semantic="UVMap" input_semantic="TEXCOORD" input_set="0"/></instance_material>
""")
        append("""        </technique_common></bind_material></instance_geometry>
      </node>
    </visual_scene>
  </library_visual_scenes>
  <scene><instance_visual_scene url="#Scene"/></scene>
</COLLADA>
""")
    }
}

/**
 * Writes the road and the scenery as BeamNG level content, using ONLY models and textures TrackForge generates inside the level
 * (art/shapes/trackforge/): nothing depends on asset names of the user's game version.
 *  - road → TSStatic of a ribbon mesh (asphalt texture with edge lines and dashed centre line), 4 cm above the terrain, with collision;
 *  - trees → Forest (art/forest/managedItemData.json + forest/<type>.forest4.json) of two low-poly tree models;
 *  - street lamps → TSStatic of a lamp model; buildings → one TSStatic of all extruded footprints.
 * Formats: documentation.beamng.com (level_formats/forest, items, tsstatic, file_formats/materials).
 */
internal object BeamNgLevelScenery {
    private fun line(o: JsonObject) = Json.encodeToString(JsonObject.serializer(), o) + "\n"
    private fun rotZ(a: Double) = buildJsonArray { val c = cos(a); val s = sin(a); listOf(c, -s, 0.0, s, c, 0.0, 0.0, 0.0, 1.0).forEach { add((it * 1e6).roundToLong() / 1e6) } }
    private val ident = buildJsonArray { listOf(1, 0, 0, 0, 1, 0, 0, 0, 1).forEach { add(it) } }
    private fun round3(d: Double) = (d * 1000).roundToLong() / 1000.0
    private val one = buildJsonArray { add(1); add(1); add(1) }
    private val zero = buildJsonArray { add(0); add(0); add(0) }

    const val ROAD_TEX_LENGTH_M = 12.0
    const val CONIFER = "tf_tree_conifer"; const val BROADLEAF = "tf_tree_broadleaf"
    private const val CONIFER_H = 10.0; private const val BROADLEAF_H = 9.0

    class Out(val sceneryItems: String, val roadItem: String, val forestObject: JsonObject?, val treeCount: Int, val lampCount: Int, val buildingCount: Int, val typesUsed: List<String>)

    fun write(
        files: MutableMap<String, ByteArray>, root: String, id: String, f0: OsmFeatures, loc: Geo.Local,
        ground: (Double, Double) -> Double, seed: Long, fake: Boolean,
        road: Triple<List<Double>, List<Double>, List<Double>>, roadWidth: Double,
    ): Out {
        fun putText(path: String, text: String) { files["$root/levels/$id/$path"] = text.toByteArray(Charsets.UTF_8) }
        fun putBytes(path: String, b: ByteArray) { files["$root/levels/$id/$path"] = b }
        val shapes = "/levels/$id/art/shapes/trackforge"
        val rnd = Random(seed)
        val usedMats = LinkedHashSet<String>()

        // ---- road mesh
        val (rx, ry, rz) = road
        val roadDae = DaeMesh().also { roadMesh(it, rx, ry, rz, roadWidth) }
        putText("art/shapes/trackforge/road.dae", roadDae.build("road", "Route lissee TrackForge"))
        usedMats += "tf_asphalt"
        val roadItem = line(buildJsonObject {
            put("class", "TSStatic"); put("name", "tf_road_mesh"); put("__parent", "trackforge_roads")
            put("shapeName", "$shapes/road.dae"); put("position", zero); put("rotationMatrix", ident); put("scale", one)
            put("collisionType", "Visible Mesh"); put("decalType", "Visible Mesh"); put("isRenderEnabled", true)
        })

        // ---- trees → Forest with TrackForge's own models
        val byType = LinkedHashMap<String, StringBuilder>()
        for (t in f0.trees) {
            val x = loc.x(t.pos); val y = loc.y(t.pos)
            val conifer = rnd.nextDouble() < 0.35
            val type = if (conifer) CONIFER else BROADLEAF
            val scale = (t.heightM / (if (conifer) CONIFER_H else BROADLEAF_H)).coerceIn(0.5, 2.0)
            byType.getOrPut(type) { StringBuilder() }.append(line(buildJsonObject {
                put("type", type); put("pos", buildJsonArray { add(round3(x)); add(round3(y)); add(round3(ground(x, y) - 0.2)) })
                put("rotationMatrix", rotZ(rnd.nextDouble() * 2 * PI)); put("scale", round3(scale))
            }))
        }
        if (byType.isNotEmpty()) {
            if (CONIFER in byType) putText("art/shapes/trackforge/$CONIFER.dae", DaeMesh().also { coniferModel(it) }.build(CONIFER, "Sapin low-poly TrackForge"))
            if (BROADLEAF in byType) putText("art/shapes/trackforge/$BROADLEAF.dae", DaeMesh().also { broadleafModel(it) }.build(BROADLEAF, "Feuillu low-poly TrackForge"))
            usedMats += listOf("tf_bark", "tf_leaves")
            putText("art/forest/managedItemData.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
                for (type in byType.keys) put(type, buildJsonObject { put("class", "ForestItemData"); put("internalName", type); put("shapeFile", "$shapes/$type.dae") })
            }) + "\n")
            for ((type, sb) in byType) putText("forest/$type.forest4.json", sb.toString())
        }
        val forest = if (byType.isEmpty()) null else buildJsonObject {
            put("class", "Forest"); put("name", "theForest"); put("__parent", "MissionGroup")
            put("position", zero); put("rotationMatrix", ident); put("scale", one); put("lodReflectScalar", 2)
        }

        // ---- lamps + buildings → TSStatic
        val items = StringBuilder()
        if (f0.lamps.isNotEmpty()) {
            putText("art/shapes/trackforge/tf_lamp.dae", DaeMesh().also { lampModel(it) }.build("tf_lamp", "Lampadaire low-poly TrackForge"))
            usedMats += listOf("tf_metal", "tf_lamp_glass")
        }
        f0.lamps.forEachIndexed { i, l ->
            val x = loc.x(l.pos); val y = loc.y(l.pos)
            // arm points towards the nearest road side: face the closest road node
            var best = 0; var bd = Double.MAX_VALUE
            for (k in rx.indices step 2) { val d = (rx[k] - x).pow(2) + (ry[k] - y).pow(2); if (d < bd) { bd = d; best = k } }
            val ang = atan2(ry[best] - y, rx[best] - x)   // model arm points along +X
            items.append(line(buildJsonObject {
                put("class", "TSStatic"); put("name", "tf_lamp_$i"); put("__parent", "trackforge_scenery")
                put("shapeName", "$shapes/tf_lamp.dae")
                put("position", buildJsonArray { add(round3(x)); add(round3(y)); add(round3(ground(x, y))) })
                put("rotationMatrix", rotZ(ang)); put("scale", one)
                put("collisionType", "Visible Mesh"); put("decalType", "Visible Mesh"); put("isRenderEnabled", true)
            }))
        }
        val bd = DaeMesh(); val bCount = buildingsModel(bd, f0, loc, ground)
        if (bCount > 0) {
            putText("art/shapes/trackforge/buildings.dae", bd.build("buildings", if (fake) "DECOR FICTIF - ne represente pas le lieu reel" else "Batiments OSM extrudes (toits plats)"))
            usedMats += listOf("tf_wall", "tf_roof")
            items.append(line(buildJsonObject {
                put("class", "TSStatic"); put("name", "tf_buildings"); put("__parent", "trackforge_scenery")
                put("shapeName", "$shapes/buildings.dae"); put("position", zero); put("rotationMatrix", ident); put("scale", one)
                put("collisionType", "Visible Mesh"); put("decalType", "Visible Mesh"); put("isRenderEnabled", true)
            }))
        }

        // ---- textures + materials (Material v1.5, base colour map in stage 0)
        for (m in usedMats) putBytes("art/shapes/trackforge/$m.color.png", Textures.make(m))
        putText("art/shapes/trackforge/main.materials.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            for (m in usedMats) put(m, buildJsonObject {
                put("name", m); put("mapTo", m); put("class", "Material"); put("version", 1.5)
                put("Stages", buildJsonArray {
                    add(buildJsonObject { put("baseColorMap", "$shapes/$m.color.png"); put("roughnessFactor", if (m == "tf_metal") 0.4 else 0.9) })
                    repeat(3) { add(buildJsonObject {}) }
                })
                if (m == "tf_leaves") put("doubleSided", true)
            })
        }) + "\n")
        return Out(items.toString(), roadItem, forest, f0.trees.size, f0.lamps.size, bCount, byType.keys.toList())
    }

    /** Ribbon following the smoothed line, UV u across (0..1), v along (one tile per 12 m), plus 0.6 m skirts hiding terrain gaps. */
    private fun roadMesh(m: DaeMesh, x: List<Double>, y: List<Double>, z: List<Double>, width: Double) {
        val n = x.size; val h = width / 2; val lift = 0.04
        var s = 0.0
        val lx = DoubleArray(n); val ly = DoubleArray(n); val qx = DoubleArray(n); val qy = DoubleArray(n); val vv = DoubleArray(n)
        for (i in 0 until n) {
            if (i > 0) s += hypot(x[i] - x[i - 1], y[i] - y[i - 1])
            val a = max(0, i - 1); val b = min(n - 1, i + 1)
            var tx = x[b] - x[a]; var ty = y[b] - y[a]; val l = hypot(tx, ty).takeIf { it > 1e-9 } ?: 1.0
            tx /= l; ty /= l
            lx[i] = x[i] - ty * h; ly[i] = y[i] + tx * h   // left edge
            qx[i] = x[i] + ty * h; qy[i] = y[i] - tx * h   // right edge
            vv[i] = s / ROAD_TEX_LENGTH_M
        }
        for (i in 0 until n - 1) {
            val z0 = z[i] + lift; val z1 = z[i + 1] + lift
            // top: right(i) → right(i+1) → left(i+1) → left(i) is counter-clockwise seen from above
            m.quad("tf_asphalt", listOf(Triple(qx[i], qy[i], z0), Triple(qx[i + 1], qy[i + 1], z1), Triple(lx[i + 1], ly[i + 1], z1), Triple(lx[i], ly[i], z0)),
                listOf(1.0 to vv[i], 1.0 to vv[i + 1], 0.0 to vv[i + 1], 0.0 to vv[i]))
            // skirts (outward-facing) so no gap shows where the terrain grid is coarser than the road
            m.quad("tf_asphalt", listOf(Triple(qx[i], qy[i], z0 - 0.6), Triple(qx[i + 1], qy[i + 1], z1 - 0.6), Triple(qx[i + 1], qy[i + 1], z1), Triple(qx[i], qy[i], z0)),
                listOf(0.99 to vv[i], 0.99 to vv[i + 1], 0.99 to vv[i + 1], 0.99 to vv[i]))
            m.quad("tf_asphalt", listOf(Triple(lx[i + 1], ly[i + 1], z1 - 0.6), Triple(lx[i], ly[i], z0 - 0.6), Triple(lx[i], ly[i], z0), Triple(lx[i + 1], ly[i + 1], z1)),
                listOf(0.01 to vv[i + 1], 0.01 to vv[i], 0.01 to vv[i], 0.01 to vv[i + 1]))
        }
    }

    /** Vertical prism (k sides) from z0 to z1 with optional cap. */
    private fun prism(m: DaeMesh, mat: String, cx: Double, cy: Double, r0: Double, r1: Double, z0: Double, z1: Double, k: Int, cap: Boolean) {
        for (i in 0 until k) {
            val a0 = 2 * PI * i / k; val a1 = 2 * PI * (i + 1) / k
            m.quad(mat, listOf(Triple(cx + r0 * cos(a0), cy + r0 * sin(a0), z0), Triple(cx + r0 * cos(a1), cy + r0 * sin(a1), z0),
                Triple(cx + r1 * cos(a1), cy + r1 * sin(a1), z1), Triple(cx + r1 * cos(a0), cy + r1 * sin(a0), z1)),
                listOf(i.toDouble() / k to 0.0, (i + 1.0) / k to 0.0, (i + 1.0) / k to 1.0, i.toDouble() / k to 1.0))
        }
        if (cap && r1 > 0) {
            val up = m.n(0.0, 0.0, 1.0); val c = intArrayOf(m.v(cx, cy, z1), up, m.t(0.5, 0.5))
            for (i in 0 until k) {
                val a0 = 2 * PI * i / k; val a1 = 2 * PI * (i + 1) / k
                m.tri(mat, c, intArrayOf(m.v(cx + r1 * cos(a0), cy + r1 * sin(a0), z1), up, m.t(0.5 + cos(a0) / 2, 0.5 + sin(a0) / 2)),
                    intArrayOf(m.v(cx + r1 * cos(a1), cy + r1 * sin(a1), z1), up, m.t(0.5 + cos(a1) / 2, 0.5 + sin(a1) / 2)))
            }
        }
    }

    /** Cone from radius r at z0 to an apex at z1 (smooth-ish normals). */
    private fun cone(m: DaeMesh, mat: String, r: Double, z0: Double, z1: Double, k: Int) {
        val apexN = m.n(0.0, 0.0, 1.0); val apex = m.v(0.0, 0.0, z1); val ta = m.t(0.5, 1.0)
        for (i in 0 until k) {
            val a0 = 2 * PI * i / k; val a1 = 2 * PI * (i + 1) / k
            val slope = r / (z1 - z0)
            val n0 = m.n(cos(a0), sin(a0), slope); val n1 = m.n(cos(a1), sin(a1), slope)
            m.tri(mat, intArrayOf(m.v(r * cos(a0), r * sin(a0), z0), n0, m.t(i.toDouble() / k, 0.0)),
                intArrayOf(m.v(r * cos(a1), r * sin(a1), z0), n1, m.t((i + 1.0) / k, 0.0)), intArrayOf(apex, apexN, ta))
            // underside
            val dn = m.n(0.0, 0.0, -1.0); val c = m.v(0.0, 0.0, z0)
            m.tri(mat, intArrayOf(c, dn, m.t(0.5, 0.5)), intArrayOf(m.v(r * cos(a1), r * sin(a1), z0), dn, m.t(0.0, 0.0)), intArrayOf(m.v(r * cos(a0), r * sin(a0), z0), dn, m.t(1.0, 0.0)))
        }
    }

    private fun coniferModel(m: DaeMesh) {
        prism(m, "tf_bark", 0.0, 0.0, 0.25, 0.18, 0.0, 2.6, 6, false)
        cone(m, "tf_leaves", 2.4, 1.6, 6.0, 8); cone(m, "tf_leaves", 1.8, 4.2, 8.2, 8); cone(m, "tf_leaves", 1.1, 6.4, CONIFER_H, 8)
    }

    private fun broadleafModel(m: DaeMesh) {
        prism(m, "tf_bark", 0.0, 0.0, 0.3, 0.22, 0.0, 3.6, 6, false)
        // crown: two stacked truncated cones (wide in the middle) + caps → rounded silhouette
        prism(m, "tf_leaves", 0.0, 0.0, 1.6, 3.2, 2.8, 5.4, 9, false)
        prism(m, "tf_leaves", 0.0, 0.0, 3.2, 1.4, 5.4, BROADLEAF_H, 9, true)
        val dn = m.n(0.0, 0.0, -1.0); val c = intArrayOf(m.v(0.0, 0.0, 2.8), dn, m.t(0.5, 0.5))
        for (i in 0 until 9) {
            val a0 = 2 * PI * i / 9; val a1 = 2 * PI * (i + 1) / 9
            m.tri("tf_leaves", c, intArrayOf(m.v(1.6 * cos(a1), 1.6 * sin(a1), 2.8), dn, m.t(0.0, 0.0)), intArrayOf(m.v(1.6 * cos(a0), 1.6 * sin(a0), 2.8), dn, m.t(1.0, 0.0)))
        }
    }

    /** 8 m pole with a 1.6 m arm along +X and a lamp head. */
    private fun lampModel(m: DaeMesh) {
        prism(m, "tf_metal", 0.0, 0.0, 0.11, 0.07, 0.0, 8.0, 8, true)
        fun box(mat: String, x0: Double, x1: Double, y0: Double, y1: Double, z0: Double, z1: Double) {
            val c = listOf(Triple(x0, y0, z0), Triple(x1, y0, z0), Triple(x1, y1, z0), Triple(x0, y1, z0), Triple(x0, y0, z1), Triple(x1, y0, z1), Triple(x1, y1, z1), Triple(x0, y1, z1))
            val faces = listOf(listOf(0, 3, 2, 1), listOf(4, 5, 6, 7), listOf(0, 1, 5, 4), listOf(1, 2, 6, 5), listOf(2, 3, 7, 6), listOf(3, 0, 4, 7))
            for (f in faces) m.quad(mat, f.map { c[it] }, listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0))
        }
        box("tf_metal", 0.0, 1.6, -0.05, 0.05, 7.75, 7.85)
        box("tf_metal", 1.3, 1.9, -0.15, 0.15, 7.6, 7.8)
        box("tf_lamp_glass", 1.35, 1.85, -0.12, 0.12, 7.55, 7.6)
    }

    /** All buildings in one mesh: walls (tf_wall, texture tiles every 3 m) and flat roofs (tf_roof). Returns the building count. */
    private fun buildingsModel(m: DaeMesh, f0: OsmFeatures, loc: Geo.Local, ground: (Double, Double) -> Double): Int {
        var count = 0
        for (b in f0.buildings) {
            val ring = b.footprint.map { loc.x(it) to loc.y(it) }.let { if (Poly.area2(it) < 0) it.reversed() else it }
            if (ring.size < 3 || Poly.absArea(ring) < 4.0) continue
            val gz = ring.map { ground(it.first, it.second) }
            val base = gz.min() - 0.5; val top = gz.min() + b.heightM
            var u = 0.0
            for (k in ring.indices) {
                val (ax, ay) = ring[k]; val (bx, by) = ring[(k + 1) % ring.size]
                val l = hypot(bx - ax, by - ay); if (l < 1e-6) continue
                m.quad("tf_wall", listOf(Triple(ax, ay, base), Triple(bx, by, base), Triple(bx, by, top), Triple(ax, ay, top)),
                    listOf(u / 3 to 0.0, (u + l) / 3 to 0.0, (u + l) / 3 to (top - base) / 3, u / 3 to (top - base) / 3))
                u += l
            }
            val up = m.n(0.0, 0.0, 1.0)
            val idx = ring.map { intArrayOf(m.v(it.first, it.second, top), up, m.t(it.first / 4, it.second / 4)) }
            for (t in Poly.triangulate(ring)) m.tri("tf_roof", idx[t[0]], idx[t[1]], idx[t[2]])
            count++
        }
        return count
    }
}

/** Generated power-of-two textures for TrackForge's own materials. */
internal object Textures {
    fun make(name: String): ByteArray = when (name) {
        "tf_asphalt" -> asphalt()
        "tf_wall" -> noise(128, 0xC8BDA8, 14)
        "tf_roof" -> noise(128, 0x7A4A3A, 16)
        "tf_leaves" -> noise(128, 0x3F6B2E, 26)
        "tf_bark" -> noise(64, 0x5A4232, 18)
        "tf_metal" -> noise(64, 0x8A8E93, 8)
        "tf_lamp_glass" -> noise(32, 0xFFF2C8, 4)
        else -> noise(64, 0x808080, 10)
    }

    private fun noise(size: Int, base: Int, amp: Int): ByteArray {
        val rnd = java.util.Random(base.toLong())
        val px = IntArray(size * size) {
            val k = rnd.nextInt(2 * amp + 1) - amp
            val r = ((base shr 16 and 0xff) + k).coerceIn(0, 255); val g = ((base shr 8 and 0xff) + k).coerceIn(0, 255); val b = ((base and 0xff) + k).coerceIn(0, 255)
            (r shl 16) or (g shl 8) or b
        }
        return PngWriter.rgb8(size, size, px)
    }

    /** 256 × 512: u across the road, v along one 12 m tile — white edge lines, dashed centre line (4 m paint, 8 m gap). */
    private fun asphalt(): ByteArray {
        val w = 256; val h = 512; val rnd = java.util.Random(11)
        val px = IntArray(w * h)
        for (j in 0 until h) for (i in 0 until w) {
            val u = (i + 0.5) / w; val v = (j + 0.5) / h
            val k = rnd.nextInt(17) - 8
            var c = 0x3A3C40 + (k shl 16) + (k shl 8) + k
            val edge = u in 0.035..0.065 || u in 0.935..0.965
            val centre = abs(u - 0.5) < 0.012 && v < 1.0 / 3
            if (edge || centre) c = 0xE8E8E4 + ((k / 2) shl 16) + ((k / 2) shl 8) + k / 2
            px[j * w + i] = c
        }
        return PngWriter.rgb8(w, h, px)
    }
}
