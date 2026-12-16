package com.trackforge.app.data

import android.content.Context
import com.trackforge.core.osm.Overpass
import com.trackforge.core.osm.RoadClass

/** User configuration. Every external service is replaceable (self-hosted Overpass, Nominatim, tiles…). */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("trackforge", Context.MODE_PRIVATE)

    var overpassEndpoints: List<String>
        get() = sp.getString("overpass", null)?.lines()?.map { it.trim() }?.filter { it.startsWith("http") }?.ifEmpty { null } ?: Overpass.DEFAULT_ENDPOINTS
        set(v) = sp.edit().putString("overpass", v.joinToString("\n")).apply()

    var nominatimUrl: String
        get() = sp.getString("nominatim", null) ?: "https://nominatim.openstreetmap.org/search"
        set(v) = sp.edit().putString("nominatim", v).apply()

    /** 0 = système, 1 = sombre (défaut, style sport auto), 2 = clair. */
    var themeMode: Int
        get() = sp.getInt("theme", 1)
        set(v) = sp.edit().putInt("theme", v).apply()

    var tileUrl: String
        get() = sp.getString("tiles", null) ?: "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
        set(v) = sp.edit().putString("tiles", v).apply()

    /** Optional imagery template (must be a source you are licensed to use). Empty = satellite disabled. */
    var satelliteUrl: String
        get() = sp.getString("sat", "") ?: ""
        set(v) = sp.edit().putString("sat", v).apply()

    /** Optional raster-dem (terrarium) template enabling true 3D relief. */
    var demUrl: String
        get() = sp.getString("dem", "") ?: ""
        set(v) = sp.edit().putString("dem", v).apply()

    var elevationUrl: String
        get() = sp.getString("elev", null) ?: "https://api.open-meteo.com/v1/elevation"
        set(v) = sp.edit().putString("elev", v).apply()

    var useSatellite: Boolean
        get() = sp.getBoolean("useSat", false)
        set(v) = sp.edit().putBoolean("useSat", v).apply()

    var fetchElevation: Boolean
        get() = sp.getBoolean("fetchEle", true)
        set(v) = sp.edit().putBoolean("fetchEle", v).apply()

    var cacheDays: Int
        get() = sp.getInt("cacheDays", 7)
        set(v) = sp.edit().putInt("cacheDays", v).apply()

    var roadClasses: Set<RoadClass>
        get() = sp.getStringSet("classes", null)?.mapNotNull { n -> RoadClass.entries.firstOrNull { it.name == n } }?.toSet()?.ifEmpty { null } ?: RoadClass.DEFAULT
        set(v) = sp.edit().putStringSet("classes", v.map { it.name }.toSet()).apply()

    var lastLat: Float
        get() = sp.getFloat("lat", 45.0f)
        set(v) = sp.edit().putFloat("lat", v).apply()
    var lastLon: Float
        get() = sp.getFloat("lon", 6.0f)
        set(v) = sp.edit().putFloat("lon", v).apply()
    var lastZoom: Float
        get() = sp.getFloat("zoom", 5f)
        set(v) = sp.edit().putFloat("zoom", v).apply()
}
