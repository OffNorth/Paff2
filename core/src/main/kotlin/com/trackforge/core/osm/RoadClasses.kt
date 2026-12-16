package com.trackforge.core.osm

/** Road categories selectable by the user (OSM `highway` values). */
enum class RoadClass(val osm: String, val label: String) {
    MOTORWAY("motorway", "Motorway"),
    TRUNK("trunk", "Trunk"),
    PRIMARY("primary", "Primary"),
    SECONDARY("secondary", "Secondary"),
    TERTIARY("tertiary", "Tertiary"),
    RESIDENTIAL("residential", "Residential"),
    UNCLASSIFIED("unclassified", "Unclassified"),
    SERVICE("service", "Service"),
    TRACK("track", "Track (piste)");

    companion object {
        /** Defaults: everything a car can legally drive, minus service and tracks. */
        val DEFAULT: Set<RoadClass> = setOf(
            MOTORWAY, TRUNK, PRIMARY, SECONDARY, TERTIARY, RESIDENTIAL, UNCLASSIFIED
        )

        /** Maps an OSM highway value (incl. *_link) to a class, or null if not a motor road type. */
        fun fromOsm(highway: String): RoadClass? {
            val base = highway.removeSuffix("_link")
            return entries.firstOrNull { it.osm == base }
        }
    }
}

/** Tag-based filter that keeps motor-vehicle roads only. */
object RoadFilter {
    private val blockedAccess = setOf("no", "private", "customers", "delivery", "agricultural", "forestry")
    private val blockedServices = setOf("parking_aisle", "driveway", "drive-through", "emergency_access")

    fun isDrivable(tags: Map<String, String>, allowed: Set<RoadClass>): Boolean {
        val hw = tags["highway"] ?: return false
        val cls = RoadClass.fromOsm(hw) ?: return false
        if (cls !in allowed) return false
        if (tags["area"] == "yes") return false
        val explicitMotor = tags["motor_vehicle"] == "yes" || tags["motor_vehicle"] == "designated" ||
            tags["motorcar"] == "yes" || tags["motorcar"] == "designated"
        if (!explicitMotor) {
            if (tags["access"] in blockedAccess) return false
            if (tags["motor_vehicle"] in blockedAccess) return false
            if (tags["motorcar"] in blockedAccess) return false
            if (tags["vehicle"] in blockedAccess) return false
        }
        if (cls == RoadClass.SERVICE && tags["service"] in blockedServices) return false
        if (hw == "construction" || hw == "proposed") return false
        if (tags["highway"] == "track") {
            // tracks are only OK when explicitly open to motor vehicles or generic track grade is paved/low
            if (!explicitMotor && tags["tracktype"] in setOf("grade4", "grade5")) return false
        }
        return true
    }
}
