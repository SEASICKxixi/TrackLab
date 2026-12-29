package dev.tracklab.mobile.core

import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.prep.PreparedGeometryFactory
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    private const val RADIUS_M = 6371008.8
    private const val RAD = PI / 180.0
    private val factory = GeometryFactory()

    fun valid(p: Pt) = p.lat in -90.0..90.0 && p.lon in -180.0..180.0

    fun distance(a: Pt, b: Pt): Double {
        require(valid(a) && valid(b)) { "请检查经纬度范围。" }
        val dy = sin((b.lat - a.lat) * RAD / 2)
        val dx = sin((b.lon - a.lon) * RAD / 2)
        val h = dy * dy + cos(a.lat * RAD) * cos(b.lat * RAD) * dx * dx
        return 2 * RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** JTS covers includes the border, just like the desktop NetTopologySuite check.
     * Test each full segment: two interior endpoints may straddle a concave gap. */
    fun checkRoute(area: List<Pt>, points: Array<Pt>) {
        require(points.size >= 2) { "请先导入至少含两个点的测试路线。" }
        val ring = ArrayList<Coordinate>(area.size + 1)
        for (p in area) {
            require(valid(p)) { "区域包含无效坐标。" }
            val xy = Coordinate(p.lon, p.lat)
            if (ring.isEmpty() || !ring.last().equals2D(xy)) ring.add(xy)
        }
        require(ring.size >= 3) { "测试区域需要至少三个不同的顶点。" }
        if (!ring.first().equals2D(ring.last())) ring.add(ring.first())
        require(ring.size >= 4) { "测试区域需要至少三个不同的顶点。" }
        val shape = factory.createPolygon(ring.toTypedArray())
        require(shape.envelopeInternal.width < 180) { "不支持跨越国际日期变更线的区域。" }
        require(shape.isValid && shape.area > 0.0) { "区域边界交叉或没有面积，请重新圈选。" }
        val prepared = PreparedGeometryFactory.prepare(shape)
        var prior: Coordinate? = null
        for ((i, pt) in points.withIndex()) {
            require(valid(pt)) { "路线第 ${i + 1} 个点坐标无效。" }
            val xy = Coordinate(pt.lon, pt.lat)
            if (prior != null) {
                val segment = if (prior.equals2D(xy)) factory.createPoint(xy)
                    else factory.createLineString(arrayOf(prior, xy))
                require(prepared.covers(segment)) { "第 ${i} 段路线超出测试区域，请在地图上调整路线或边界。" }
            }
            prior = xy
        }
    }
}
