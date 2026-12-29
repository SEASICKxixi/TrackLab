package dev.tracklab.mobile.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** WGS-84 points, with a local east/north metre grid for the map canvas. */
object MapGeometry {
    private const val RADIUS = 6371008.8 // same spherical model as Geo.distance
    private const val RAD = PI / 180.0
    private const val METRES_PER_DEGREE = RADIUS * RAD

    fun east(origin: Pt, point: Pt) =
        (point.lon - origin.lon) * METRES_PER_DEGREE * cos(origin.lat * RAD)

    fun north(origin: Pt, point: Pt) = (point.lat - origin.lat) * METRES_PER_DEGREE

    fun offset(origin: Pt, east: Double, north: Double) = Pt(
        origin.lat + north / METRES_PER_DEGREE,
        origin.lon + east / (METRES_PER_DEGREE * cos(origin.lat * RAD))
    )

    /** Sample geodesic destinations clockwise from true north. Use a multiple of
     * four so the cardinal points are represented, then close by exact identity. */
    fun circle(center: Pt, radiusMeters: Double): List<Pt> {
        require(Geo.valid(center)) { "请检查圆心经纬度。" }
        require(radiusMeters in 5.0..3000.0) { "半径应为 5 至 3000 米。" }
        require(abs(center.lat) + radiusMeters / METRES_PER_DEGREE < 90.0) { "圆周不能跨越极点。" }
        val sinLat = sin(center.lat * RAD)
        val cosLat = cos(center.lat * RAD)
        val arc = radiusMeters / RADIUS
        val sinArc = sin(arc)
        val cosArc = cos(arc)
        val steps = 4 * ceil(2 * PI * radiusMeters / 40.0).toInt().coerceAtLeast(64)
        val ring = ArrayList<Pt>(steps + 1)
        for (i in 0 until steps) {
            val angle = 2 * PI * i / steps
            val sinDest = (sinLat * cosArc + cosLat * sinArc * cos(angle)).coerceIn(-1.0, 1.0)
            val delta = atan2(sin(angle) * sinArc * cosLat, cosArc - sinLat * sinDest)
            val point = Pt(asin(sinDest) / RAD, center.lon + delta / RAD)
            require(Geo.valid(point)) { "圆周不能跨越国际日期变更线。" }
            ring.add(point)
        }
        ring.add(ring.first())
        return ring
    }

    private fun envelope(points: List<Pt>): List<Pt> {
        val south = points.minOf { it.lat } - 20.0 / METRES_PER_DEGREE
        val north = points.maxOf { it.lat } + 20.0 / METRES_PER_DEGREE
        // The same longitude span is shortest at the end nearest a pole.
        val latitude = maxOf(abs(north), abs(south))
        require(latitude < 90.0) { "自动边界过于接近极点，请手动圈定区域。" }
        val pad = 20.0 / (METRES_PER_DEGREE * cos(latitude * RAD))
        val west = points.minOf { it.lon } - pad
        val east = points.maxOf { it.lon } + pad
        return listOf(Pt(south, west), Pt(south, east), Pt(north, east), Pt(north, west))
    }

    /** Editing a route discards file timestamps. Preserve the selected pace and
     * each valid segment's fraction of the course, even on a different lap. */
    private fun oneLap(settings: Settings, length: Double): Settings {
        val defaults = Settings()
        val pair = when (settings.pair) {
            "paceDistance", "distanceTime", "paceTime" -> settings.pair
            else -> defaults.pair
        }
        val total = settings.segments.sumOf { it.distance }
        val validLegs = total > 0 && total.isFinite() &&
            settings.segments.all { it.distance > 0 && it.pace in 180.0..720.0 }
        val legs = if (validLegs) settings.segments else defaults.segments
        val sum = if (validLegs) total else defaults.distance
        val scaled = legs.map { Leg(length * (it.distance / sum), it.pace) }
        val useSegments = settings.mode == "segments" && validLegs
        val current = runCatching { settings.resolved().pace }.getOrNull()
            ?: settings.pace.takeIf { it in 180.0..720.0 } ?: defaults.pace
        val time = if (useSegments) scaled.sumOf { it.distance * it.pace / 1000.0 }
            else length * current / 1000.0
        return Settings(
            mode = if (useSegments) "segments" else "steady",
            pair = pair, distance = length, pace = if (useSegments) time * 1000.0 / length else current,
            duration = time, segments = scaled
        )
    }

    fun project(name: String, route: List<Pt>, area: List<Pt>, settings: Settings): Project {
        val path = ArrayList<Pt>(route.size + 1)
        for (p in route) {
            require(Geo.valid(p)) { "路线包含无效坐标。" }
            if (p != path.lastOrNull()) path.add(p)
        }
        require(path.asSequence().distinct().take(3).count() == 3) { "请至少选择三个不同的路线点。" }
        if (path.last() != path.first()) path.add(path.first())
        require(path.size <= 100_000 && area.size <= 20_000) { "地图点数过多，请简化路线或区域。" }
        val boundary = if (area.isEmpty()) envelope(path) else area.toList()
        // Include the last-to-first segment when checking a concave boundary.
        Geo.checkRoute(boundary, path.toTypedArray())
        var length = 0.0
        for (i in 1 until path.size) length += Geo.distance(path[i - 1], path[i])
        require(length.isFinite() && length > 0.0) { "请画出有长度的运动路线。" }
        return Project(name.trim().ifEmpty { "地图环线" }, boundary, path, settings = oneLap(settings, length))
    }
}
