package com.trackforge.app.map


/** Builds the MapLibre style JSON: dimmed OSM raster base + GeoJSON overlay layers (no glyphs needed). */
object MapStyle {
    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

    const val ORANGE = "#FF7A1A"
    const val CYAN = "#22D3EE"

    fun build(prefs: com.trackforge.app.data.Prefs, satellite: Boolean, terrain: Boolean): String =
        build(prefs.tileUrl, prefs.satelliteUrl, prefs.demUrl, satellite, terrain, light = prefs.themeMode == 2)

    fun build(tileUrl: String, satelliteUrl: String, demUrl: String, satellite: Boolean, terrain: Boolean, light: Boolean = false): String {
        val satOk = satelliteUrl.isNotBlank()
        val showSat = satellite && satOk
        val dem = demUrl.isNotBlank() && terrain
        val empty = """{"type":"FeatureCollection","features":[]}"""
        fun gj(id: String) = "\"$id\":{\"type\":\"geojson\",\"data\":$empty}"
        val classColor = """["match",["get","cls"],"motorway","#ff5d5d","trunk","#ff8a3d","primary","#fbbf24","secondary","#a3e635","tertiary","#22d3ee","residential","#9aa7b8","unclassified","#7b8aa0","service","#5b6677","track","#b7791f","#9aa7b8"]"""
        val sources = buildString {
            append("\"base\":{\"type\":\"raster\",\"tiles\":[\"${esc(tileUrl)}\"],\"tileSize\":256,\"maxzoom\":19,\"attribution\":\"© OpenStreetMap contributors\"}")
            if (satOk) append(",\"sat\":{\"type\":\"raster\",\"tiles\":[\"${esc(satelliteUrl)}\"],\"tileSize\":256,\"maxzoom\":19}")
            if (dem) append(",\"dem\":{\"type\":\"raster-dem\",\"tiles\":[\"${esc(demUrl)}\"],\"tileSize\":256,\"encoding\":\"terrarium\",\"maxzoom\":14}")
            for (id in MapIds.SOURCES) append(",").append(gj(id))
        }
        val layers = buildString {
            append("""{"id":"bg","type":"background","paint":{"background-color":"${if (light) "#f4f6f9" else "#0e1013"}"}}""")
            if (showSat) append(""",{"id":"sat","type":"raster","source":"sat","paint":{"raster-brightness-max":0.8}}""")
            else if (light) append(""",{"id":"base","type":"raster","source":"base","paint":{"raster-brightness-max":1.0,"raster-saturation":-0.5}}""")
            else append(""",{"id":"base","type":"raster","source":"base","paint":{"raster-brightness-max":0.42,"raster-brightness-min":0.0,"raster-saturation":-0.85,"raster-contrast":0.25}}""")
            append(""",{"id":"roads-casing","type":"line","source":"roads","layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"#000000","line-opacity":0.7,"line-width":["interpolate",["linear"],["zoom"],10,1.5,14,4,18,11]}}""")
            append(""",{"id":"roads","type":"line","source":"roads","layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":$classColor,"line-width":["interpolate",["linear"],["zoom"],10,0.8,14,2.4,18,7]}}""")
            append(""",{"id":"cands","type":"line","source":"cands","layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":["case",["==",["get","sel"],1],"#22d3ee","#8b5cf6"],"line-opacity":["case",["==",["get","sel"],1],1,0.7],"line-width":["case",["==",["get","sel"],1],6,3.5]}}""")
            append(""",{"id":"track-casing","type":"line","source":"track","layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"#000000","line-width":["interpolate",["linear"],["zoom"],10,5,16,10,19,16]}}""")
            append(""",{"id":"track","type":"line","source":"track","layout":{"line-cap":"round","line-join":"round"},"paint":{"line-color":"$ORANGE","line-width":["interpolate",["linear"],["zoom"],10,3,16,6,19,10]}}""")
            append(""",{"id":"measure-line","type":"line","source":"measure","filter":["==",["geometry-type"],"LineString"],"paint":{"line-color":"#fde047","line-width":3,"line-dasharray":[2,2]}}""")
            append(""",{"id":"vertex","type":"circle","source":"vertex","paint":{"circle-radius":["case",["==",["get","sel"],1],10,5],"circle-color":["case",["==",["get","sel"],1],"#e879f9","#ffffff"],"circle-stroke-color":"#000000","circle-stroke-width":1.5}}""")
            append(""",{"id":"measure-pts","type":"circle","source":"measure","filter":["==",["geometry-type"],"Point"],"paint":{"circle-radius":6,"circle-color":"#fde047","circle-stroke-color":"#000","circle-stroke-width":2}}""")
            append(""",{"id":"marks","type":"circle","source":"marks","paint":{"circle-radius":["match",["get","kind"],"start_finish",10,"pit",7,6],"circle-color":["match",["get","kind"],"start_finish","#ffffff","timing","$CYAN","pit","#f472b6","#22c55e"],"circle-stroke-color":["match",["get","kind"],"start_finish","#16a34a","#000000"],"circle-stroke-width":["match",["get","kind"],"start_finish",4,2]}}""")
            append(""",{"id":"me-halo","type":"circle","source":"me","paint":{"circle-radius":16,"circle-color":"#3b82f6","circle-opacity":0.25}}""")
            append(""",{"id":"me","type":"circle","source":"me","paint":{"circle-radius":6,"circle-color":"#3b82f6","circle-stroke-color":"#ffffff","circle-stroke-width":2}}""")
        }
        val terrainDef = if (dem) ",\"terrain\":{\"source\":\"dem\",\"exaggeration\":1.3}" else ""
        return "{\"version\":8,\"name\":\"trackforge\",\"sources\":{$sources},\"layers\":[$layers]$terrainDef}"
    }
}
