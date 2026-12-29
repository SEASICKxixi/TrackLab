package dev.tracklab.mobile.core

import java.util.Locale
import kotlin.math.abs

/** WGS-84 decimal degrees. Distances use metres, durations seconds, paces seconds/km. */
data class Pt(val lat: Double, val lon: Double)
data class Leg(val distance: Double, val pace: Double)
data class Settings(
    val mode: String = "steady",
    val pair: String = "paceDistance",
    val distance: Double = 400.0,
    val pace: Double = 360.0,
    val duration: Double = 144.0,
    val segments: List<Leg> = listOf(Leg(200.0, 390.0), Leg(200.0, 330.0))
)
data class Project(
    val name: String,
    val area: List<Pt>,
    val points: List<Pt>,
    val seconds: List<Double>? = null,
    val settings: Settings = Settings(),
    val demo: Boolean = false
)
data class Sample(val position: Pt, val distance: Double, val pace: Double)

private fun positive(n: Double, field: String): Double {
    require(n > 0 && n.isFinite()) { field + "必须是大于零的数字。" }
    return n
}

private fun checkPace(n: Double) {
    require(n in (180.0 - 1e-7)..(720.0 + 1e-7)) { "配速须在每公里 3 分至 12 分之间。" }
}

/** Resolve only the selected pair. A stale derived value in a saved project is ignored. */
fun Settings.resolved(): Settings {
    val target = when (pair) {
        "paceDistance" -> copy(duration = distance * pace / 1000)
        "paceTime" -> copy(distance = duration * 1000 / pace)
        "distanceTime" -> copy(pace = duration * 1000 / distance)
        else -> throw IllegalArgumentException("请从距离、配速和时长中选择两项。")
    }
    positive(target.distance, "距离")
    positive(target.duration, "时长")
    checkPace(target.pace)
    return target
}

/** Validated, immutable distance/time curve. Geometry is checked before any playback. */
class Timeline(project: Project) {
    private val points = project.points.toTypedArray()
    private val along = DoubleArray(points.size)
    private val times: DoubleArray
    private val metres: DoubleArray
    val distance: Double
    val duration: Double
    val pace: Double
    val length: Double
    val closed: Boolean
    val warning: String

    init {
        Geo.checkRoute(project.area, points)
        for (i in 1 until points.size) {
            along[i] = along[i - 1] + Geo.distance(points[i - 1], points[i])
        }
        length = positive(along.last(), "路线长度")
        closed = points.size > 2 && points.first().lat == points.last().lat &&
            points.first().lon == points.last().lon
        val settings = project.settings
        var alert = ""
        if (settings.mode == "original") {
            val sec = project.seconds
            require(sec != null && sec.size == points.size && sec.first() == 0.0) {
                "缺少有效的原始时间，请选择匀速或分段模式。"
            }
            times = sec.toDoubleArray()
            metres = along
            for (i in 1 until times.size) {
                val dt = times[i] - times[i - 1]
                require(dt > 0 && dt.isFinite()) { "原始时间缺失、重复或倒序，请切换配速模式。" }
                val ds = along[i] - along[i - 1]
                if (ds == 0.0 || dt * 1000 / ds !in 179.999..720.001) {
                    alert = "原始轨迹含停顿或超出配速范围的路段。将按原时间回放，不计为配速测试通过。"
                }
            }
        } else {
            val target = settings.resolved()
            when (settings.mode) {
                "steady" -> {
                    times = doubleArrayOf(0.0, target.duration)
                    metres = doubleArrayOf(0.0, target.distance)
                }
                "segments" -> {
                    val legs = settings.segments
                    require(legs.isNotEmpty()) { "请添加配速分段。" }
                    times = DoubleArray(legs.size + 1)
                    metres = DoubleArray(legs.size + 1)
                    for ((i, leg) in legs.withIndex()) {
                        checkPace(leg.pace)
                        metres[i + 1] = metres[i] + positive(leg.distance, "分段距离")
                        times[i + 1] = times[i] + leg.distance * leg.pace / 1000
                        require(times[i + 1] > times[i] && metres[i + 1] > metres[i]) { "分段距离超出可计算范围。" }
                    }
                    require(abs(target.distance - metres.last()) <= 0.01 &&
                        abs(target.duration - times.last()) <= 0.05) {
                        "分段共 %.2f 米、%.2f 秒，与目标 %.2f 米、%.2f 秒不符。"
                            .format(Locale.ROOT, metres.last(), times.last(), target.distance, target.duration)
                    }
                }
                else -> throw IllegalArgumentException("未知配速模式。")
            }
            require(closed || metres.last() - length <= 0.01) {
                "单程路线只有 %.1f 米，请缩短目标或先闭合路线。".format(Locale.ROOT, length)
            }
        }
        warning = alert
        distance = metres.last()
        duration = times.last()
        pace = duration / distance * 1000
        require(pace.isFinite() && pace > 0 && (distance / length).isFinite()) { "运动参数超出可计算的范围。" }
    }

    // Strict upper bound skips a run of equal positions in a track with pauses.
    private fun next(keys: DoubleArray, value: Double): Int {
        var lo = 1
        var hi = keys.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (keys[mid] <= value) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun position(metres: Double): Pt {
        val d = if (closed) metres % length else metres
        if (d >= length) return points.last()
        if (d <= 0.0) return points.first()
        val i = next(along, d)
        val a = points[i - 1]
        val b = points[i]
        val fraction = (d - along[i - 1]) / (along[i] - along[i - 1])
        return Pt(a.lat + fraction * (b.lat - a.lat), a.lon + fraction * (b.lon - a.lon))
    }

    fun at(elapsed: Double): Sample {
        require(elapsed.isFinite()) { "回放时间无效。" }
        val t = elapsed.coerceIn(0.0, duration)
        val i = next(times, t)
        val dt = times[i] - times[i - 1]
        val ds = metres[i] - metres[i - 1]
        val d = if (t >= duration) distance else metres[i - 1] + (t - times[i - 1]) / dt * ds
        return Sample(position(d), d, if (ds == 0.0) 0.0 else dt * 1000 / ds)
    }
}
