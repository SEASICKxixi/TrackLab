import dev.tracklab.mobile.core.*
import kotlin.math.PI
import kotlin.math.abs

fun runMapGeometryTests(): Int {
    var cases = 0
    fun expect(label: String, result: Boolean) {
        check(result) { "FAIL: $label" }
        cases++
        println("PASS $label")
    }
    fun reject(label: String, block: () -> Unit) {
        val e = runCatching(block).exceptionOrNull()
        expect(label, e is IllegalArgumentException && !e.message.isNullOrBlank())
    }
    val map = MapGeometry
    val center = Pt(34.0, 108.8)
    fun xy(e: Int, n: Int) = map.offset(center, e.toDouble(), n.toDouble())
    val test = xy(-283, 197)
    expect("map metre grid round trip", abs(map.east(center, test) + 283) < 1e-6 &&
        abs(map.north(center, test) - 197) < 1e-6)
    for (radius in listOf(5.0, 400.0 / (2 * PI), 3000.0)) {
        val ring = map.circle(center, radius)
        val quarter = (ring.size - 1) / 4
        expect("circle north start and clockwise $radius", ring.first() == ring.last() &&
            ring[0].lat > center.lat && ring[0].lon == center.lon &&
            ring[quarter].lon > center.lon && ring[2 * quarter].lat < center.lat &&
            ring[3 * quarter].lon < center.lon)
        expect("circle radial distance $radius", ring.all { abs(Geo.distance(center, it) - radius) < 1e-5 })
        val project = map.project("圆形路线", ring, emptyList(), Settings())
        val t = Timeline(project)
        expect("one lap fits measured route $radius", t.closed && t.distance == t.length &&
            abs(t.length - 2 * PI * radius) < 0.02 && project.points.size == ring.size)
        expect("circle starts and ends at same point $radius", t.at(0.0).position == t.at(t.duration).position)
    }
    for (r in listOf(4.999, 3000.1, Double.NaN, Double.POSITIVE_INFINITY)) {
        reject("invalid circle radius $r") { map.circle(center, r) }
    }
    reject("invalid map center") { map.circle(Pt(100.0, 108.0), 40.0) }
    reject("pole crossing") { map.circle(Pt(89.999, 0.0), 1000.0) }
    reject("antimeridian crossing") { map.circle(Pt(0.0, 179.999), 1000.0) }

    val route = listOf(xy(-60, 40), xy(-60, -40), xy(60, -40), xy(60, 40))
    fun create(s: Settings) = map.project("  练习环线  ", route, emptyList(), s)
    val lap = create(Settings())
    expect("close open hand-drawn route", lap.name == "练习环线" && !lap.demo &&
        lap.points == route + route.first() && abs(Timeline(lap).length - 400) < 0.01)
    expect("20 m automatic margin", abs(map.east(center, lap.area[0]) + 80) < 0.001 &&
        abs(map.north(center, lap.area[0]) + 60) < 0.001 &&
        abs(map.east(center, lap.area[2]) - 80) < 0.001 &&
        abs(map.north(center, lap.area[2]) - 60) < 0.001)
    val fence = listOf(xy(-100, -80), xy(100, -80), xy(100, 80), xy(20, 80),
        xy(20, 0), xy(-20, 0), xy(-20, 80), xy(-100, 80))
    reject("automatic closing chord outside concave fence") {
        map.project("外穿", route, fence, Settings())
    }
    reject("partial fence must not be replaced") { map.project("边界", route, fence.take(2), Settings()) }
    val explicit = map.project("手绘", route + listOf(xy(20, 0), xy(-20, 0)), fence, Settings())
    expect("explicit concave boundary preserved", explicit.area == fence && Timeline(explicit).closed)
    reject("two vertices cannot form loop") {
        map.project("不足", listOf(center, xy(0, 10), center), emptyList(), Settings())
    }
    reject("invalid hand-drawn coordinate") {
        map.project("错误", route + Pt(Double.NaN, 80.0), emptyList(), Settings())
    }

    val file = create(Settings(mode = "original", pace = 330.0))
    expect("new route discards timestamps", file.seconds == null && file.settings.mode == "steady" &&
        abs(Timeline(file).pace - 330) < 1e-6)
    val timed = create(Settings(pair = "distanceTime", distance = 1000.0, duration = 350.0, pace = 0.0))
    expect("preserve computed pace when lap changes", timed.settings.pair == "distanceTime" &&
        abs(Timeline(timed).pace - 350) < 1e-6)
    val legs = create(Settings(mode = "segments", segments = listOf(Leg(100.0, 360.0), Leg(400.0, 300.0))))
    val t = Timeline(legs)
    expect("fit segment proportions to new lap", legs.settings.mode == "segments" &&
        abs(legs.settings.segments.first().distance - t.length / 5) < 1e-6 &&
        abs(t.distance - t.length) < 1e-6 && abs(t.pace - 312.0) < 1e-6)
    val draft = create(Settings(pair = "unknown", pace = Double.NaN, mode = "segments", segments = emptyList()))
    expect("unfinished settings keep route", draft.points == lap.points &&
        draft.settings.mode == "steady" && abs(Timeline(draft).pace - 360) < 1e-6)
    return cases
}
