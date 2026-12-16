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

/**
 * Writes the scenery as real BeamNG level content (formats from documentation.beamng.com, level_formats/forest, items, tsstatic):
 *  - trees → Forest: art/forest/managedItemData.json (ForestItemData per stock shape) + forest/<type>.forest4.json instances;
 *  - street lamps → TSStatic of a stock shape;
 *  - buildings → BeamNG has no generic stock building we could name reliably, so TrackForge writes its own COLLADA model
 *    (art/shapes/trackforge/buildings.dae + materials.json) and places it with one TSStatic.
 */
internal object BeamNgLevelScenery {
    private fun f(d: Double) = String.format(Locale.US, "%.3f", d)
    private fun line(o: JsonObject) = Json.encodeToString(JsonObject.serializer(), o) + "\n"
    private fun rotZ(a: Double) = buildJsonArray { val c = cos(a); val s = sin(a); listOf(c, -s, 0.0, s, c, 0.0, 0.0, 0.0, 1.0).forEach { add((it * 1e6).roundToLong() / 1e6) } }
    private val ident = buildJsonArray { listOf(1, 0, 0, 0, 1, 0, 0, 0, 1).forEach { add(it) } }

    class Out(val sceneryItems: String, val forestObject: JsonObject?, val treeCount: Int, val lampCount: Int, val buildingCount: Int, val typesUsed: List<String>)

    fun write(
        files: MutableMap<String, ByteArray>, root: String, id: String, f0: OsmFeatures, loc: Geo.Local,
        ground: (Double, Double) -> Double, seed: Long, fake: Boolean,
    ): Out {
        fun putFile(path: String, text: String) { files["$root/levels/$id/$path"] = text.toByteArray(Charsets.UTF_8) }
        val rnd = Random(seed)
        // ---- trees → Forest
        val byType = LinkedHashMap<BeamNgAssets.Shape, StringBuilder>()
        for (t in f0.trees) {
            val x = loc.x(t.pos); val y = loc.y(t.pos)
            val sh = BeamNgAssets.treeFor(t.heightM, rnd)
            val scale = (t.heightM / sh.heightM).coerceIn(0.7, 1.4)
            byType.getOrPut(sh) { StringBuilder() }.append(line(buildJsonObject {
                put("type", sh.name); put("pos", buildJsonArray { add(round3(x)); add(round3(y)); add(round3(ground(x, y))) })
                put("rotationMatrix", rotZ(rnd.nextDouble() * 2 * PI)); put("scale", round3(scale))
            }))
        }
        if (byType.isNotEmpty()) {
            putFile("art/forest/managedItemData.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
                for (sh in byType.keys) put(sh.name, buildJsonObject {
                    put("class", "ForestItemData"); put("internalName", sh.name); put("shapeFile", sh.path)
                })
            }) + "\n")
            for ((sh, sb) in byType) putFile("forest/${sh.name}.forest4.json", sb.toString())
        }
        val forest = if (byType.isEmpty()) null else buildJsonObject {
            put("class", "Forest"); put("name", "theForest"); put("__parent", "MissionGroup")
            put("position", buildJsonArray { add(0); add(0); add(0) }); put("rotationMatrix", ident)
            put("scale", buildJsonArray { add(1); add(1); add(1) }); put("lodReflectScalar", 2)
        }
        // ---- lamps + buildings → TSStatic
        val items = StringBuilder()
        f0.lamps.forEachIndexed { i, l ->
            val x = loc.x(l.pos); val y = loc.y(l.pos)
            items.append(line(buildJsonObject {
                put("class", "TSStatic"); put("name", "tf_lamp_$i"); put("__parent", "trackforge_scenery")
                put("shapeName", BeamNgAssets.LAMP.path)
                put("position", buildJsonArray { add(round3(x)); add(round3(y)); add(round3(ground(x, y))) })
                put("rotationMatrix", rotZ(rnd.nextDouble() * 2 * PI)); put("scale", buildJsonArray { add(1); add(1); add(1) })
                put("collisionType", "Collision Mesh"); put("decalType", "Collision Mesh"); put("isRenderEnabled", true)
            }))
        }
        val dae = buildingsDae(f0, loc, ground, fake)
        if (dae.second > 0) {
            putFile("art/shapes/trackforge/buildings.dae", dae.first)
            putFile("art/shapes/trackforge/main.materials.json", prettyJson.encodeToString(JsonObject.serializer(), buildJsonObject {
                fun mat(name: String, r: Double, g: Double, b: Double) = put(name, buildJsonObject {
                    put("name", name); put("mapTo", name); put("class", "Material")
                    put("Stages", buildJsonArray {
                        add(buildJsonObject { put("diffuseColor", buildJsonArray { add(r); add(g); add(b); add(1.0) }) })
                        repeat(3) { add(buildJsonObject {}) }
                    })
                })
                mat("tf_wall", 0.78, 0.74, 0.66); mat("tf_roof", 0.45, 0.28, 0.22)
            }) + "\n")
            items.append(line(buildJsonObject {
                put("class", "TSStatic"); put("name", "tf_buildings"); put("__parent", "trackforge_scenery")
                put("shapeName", "/levels/$id/art/shapes/trackforge/buildings.dae")
                put("position", buildJsonArray { add(0); add(0); add(0) }); put("rotationMatrix", ident); put("scale", buildJsonArray { add(1); add(1); add(1) })
                put("collisionType", "Visible Mesh"); put("decalType", "Visible Mesh"); put("isRenderEnabled", true)
            }))
        }
        return Out(items.toString(), forest, f0.trees.size, f0.lamps.size, dae.second, byType.keys.map { it.name })
    }

    private fun round3(d: Double) = (d * 1000).roundToLong() / 1000.0

    /** COLLADA 1.4.1, Z up, metres: walls (material tf_wall) and flat roofs (tf_roof), flat-shaded normals. */
    private fun buildingsDae(f0: OsmFeatures, loc: Geo.Local, ground: (Double, Double) -> Double, fake: Boolean): Pair<String, Int> {
        val pos = StringBuilder(); val nor = StringBuilder(); var vCount = 0; var nCount = 0
        val wall = StringBuilder(); val roof = StringBuilder(); var wallTris = 0; var roofTris = 0
        var count = 0
        fun v(x: Double, y: Double, z: Double): Int { pos.append(f(x)).append(' ').append(f(y)).append(' ').append(f(z)).append(' '); return vCount++ }
        fun n(x: Double, y: Double, z: Double): Int { nor.append(f(x)).append(' ').append(f(y)).append(' ').append(f(z)).append(' '); return nCount++ }
        val up = n(0.0, 0.0, 1.0)
        for (b in f0.buildings) {
            val ring = b.footprint.map { loc.x(it) to loc.y(it) }.let { if (Poly.area2(it) < 0) it.reversed() else it }
            if (ring.size < 3 || Poly.absArea(ring) < 4.0) continue
            val gz = ring.map { ground(it.first, it.second) }
            val base = gz.min() - 0.5   // sink slightly so slopes don't show a gap
            val top = gz.min() + b.heightM
            val m = ring.size
            for (k in 0 until m) {
                val (ax, ay) = ring[k]; val (bx, by) = ring[(k + 1) % m]
                val l = hypot(bx - ax, by - ay); if (l < 1e-6) continue
                val ni = n((by - ay) / l, -(bx - ax) / l, 0.0)   // outward for a CCW ring
                val a0 = v(ax, ay, base); val b0 = v(bx, by, base); val b1 = v(bx, by, top); val a1 = v(ax, ay, top)
                for (t in intArrayOf(a0, b0, b1, a0, b1, a1)) wall.append(t).append(' ').append(ni).append(' ')
                wallTris += 2
            }
            val topIdx = ring.map { v(it.first, it.second, top) }
            for (t in Poly.triangulate(ring)) { for (k in t) roof.append(topIdx[k]).append(' ').append(up).append(' '); roofTris++ }
            count++
        }
        if (count == 0) return "" to 0
        val doc = """<?xml version="1.0" encoding="utf-8"?>
<COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
  <asset><contributor><authoring_tool>TrackForge</authoring_tool><comments>${if (fake) "DECOR FICTIF - ne represente pas le lieu reel" else "Batiments OSM extrudes (toits plats)"}</comments></contributor><unit name="meter" meter="1"/><up_axis>Z_UP</up_axis></asset>
  <library_effects>
    <effect id="tf_wall-effect"><profile_COMMON><technique sid="common"><lambert><diffuse><color>0.78 0.74 0.66 1</color></diffuse></lambert></technique></profile_COMMON></effect>
    <effect id="tf_roof-effect"><profile_COMMON><technique sid="common"><lambert><diffuse><color>0.45 0.28 0.22 1</color></diffuse></lambert></technique></profile_COMMON></effect>
  </library_effects>
  <library_materials>
    <material id="tf_wall" name="tf_wall"><instance_effect url="#tf_wall-effect"/></material>
    <material id="tf_roof" name="tf_roof"><instance_effect url="#tf_roof-effect"/></material>
  </library_materials>
  <library_geometries>
    <geometry id="buildings-mesh" name="buildings">
      <mesh>
        <source id="buildings-pos"><float_array id="buildings-pos-array" count="${vCount * 3}">${pos.toString().trim()}</float_array>
          <technique_common><accessor source="#buildings-pos-array" count="$vCount" stride="3"><param name="X" type="float"/><param name="Y" type="float"/><param name="Z" type="float"/></accessor></technique_common></source>
        <source id="buildings-nor"><float_array id="buildings-nor-array" count="${nCount * 3}">${nor.toString().trim()}</float_array>
          <technique_common><accessor source="#buildings-nor-array" count="$nCount" stride="3"><param name="X" type="float"/><param name="Y" type="float"/><param name="Z" type="float"/></accessor></technique_common></source>
        <vertices id="buildings-vtx"><input semantic="POSITION" source="#buildings-pos"/></vertices>
        <triangles material="tf_wall" count="$wallTris"><input semantic="VERTEX" source="#buildings-vtx" offset="0"/><input semantic="NORMAL" source="#buildings-nor" offset="1"/><p>${wall.toString().trim()}</p></triangles>
        <triangles material="tf_roof" count="$roofTris"><input semantic="VERTEX" source="#buildings-vtx" offset="0"/><input semantic="NORMAL" source="#buildings-nor" offset="1"/><p>${roof.toString().trim()}</p></triangles>
      </mesh>
    </geometry>
  </library_geometries>
  <library_visual_scenes>
    <visual_scene id="Scene" name="Scene">
      <node id="buildings" name="buildings" type="NODE">
        <instance_geometry url="#buildings-mesh" name="buildings"><bind_material><technique_common>
          <instance_material symbol="tf_wall" target="#tf_wall"/><instance_material symbol="tf_roof" target="#tf_roof"/>
        </technique_common></bind_material></instance_geometry>
      </node>
    </visual_scene>
  </library_visual_scenes>
  <scene><instance_visual_scene url="#Scene"/></scene>
</COLLADA>
"""
        return doc to count
    }
}
