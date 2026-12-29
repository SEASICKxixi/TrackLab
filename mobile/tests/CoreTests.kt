import dev.tracklab.mobile.core.*
import kotlin.math.abs

private var cases = 0

private fun checkCase(label: String, result: Boolean) {
    check(result) { "FAIL: $label" }
    cases++
    println("PASS $label")
}

private fun reject(label: String, block: () -> Unit) {
    val error = runCatching(block).exceptionOrNull()
    checkCase(label, error is IllegalArgumentException && !error.message.isNullOrBlank())
}

private fun close(x: Double, y: Double, tolerance: Double = 0.001) = abs(x - y) <= tolerance
private fun pt(x: Int, y: Int) = Pt(y / 111195.0802335329, x / 111195.0802335329)

private fun geometryTests() {
    val box = listOf(pt(-100, -80), pt(100, -80), pt(100, 80), pt(-100, 80))
    val notched = listOf(box[0], box[1], box[2], pt(20, 80), pt(20, 0), pt(-20, 0), pt(-20, 80), box[3])
    val a = pt(-60, 40)
    val b = pt(60, 40)
    val route = Project("凹形边界", notched, listOf(a, b), settings = Settings(distance = 20.0))
    checkCase("equator and high-latitude metres", close(Geo.distance(a, b), 120.0) &&
        Geo.distance(Pt(70.0, 0.0), Pt(70.0, 0.001)) in 37.0..39.0)
    reject("interior endpoints, crossing chord") { Timeline(route) }
    reject("closing edge outside") { Timeline(route.copy(points = listOf(a, pt(-60, -40), pt(60, -40), b, a))) }
    reject("self-intersection") { Timeline(route.copy(area = listOf(box[0], box[2], box[1], box[3]))) }
    reject("zero-area polygon") { Timeline(route.copy(area = listOf(pt(0, 0), pt(0, 1), pt(0, 2)))) }
    reject("missing polygon") { Timeline(route.copy(area = emptyList())) }
    reject("zero-length path") { Timeline(route.copy(points = listOf(a, a))) }
    reject("nonfinite point") { Timeline(route.copy(area = box, points = listOf(a, Pt(Double.NaN, 0.0)))) }
    reject("antimeridian") { Timeline(route.copy(area = listOf(Pt(1.0,179.0), Pt(2.0,-179.0), Pt(0.0,-179.0)))) }
    val onEdge = Timeline(route.copy(points = listOf(a, pt(-60, 0), pt(60, 0), b)))
    checkCase("edge following allowed", close(onEdge.length, 200.0) && !onEdge.closed)
    val withRepeat = Timeline(route.copy(area = box + box.first(), points = listOf(a, a, b, b),
        settings = Settings(distance = 120.0)))
    checkCase("repeated vertices", close(withRepeat.length, 120.0) && close(withRepeat.at(21.6).position.lon, 0.0, 1e-10))
}

private fun timingTests() {
    val demo = Projects.stadium()
    val t = Timeline(demo)
    checkCase("400 m in 144 s", t.closed && close(t.length, 400.0) && t.duration == 144.0 && close(t.pace, 360.0))
    checkCase("sample orientation and loop closure", t.at(72.0).position.lat < 0 && close(t.at(72.0).distance, 200.0) &&
        Geo.distance(t.at(0.0).position, t.at(144.0).position) < 0.002)
    checkCase("clamp elapsed", t.at(-1.0) == t.at(0.0) && t.at(145.0) == t.at(144.0))
    for (s in listOf(
        Settings(pair="paceDistance",distance=2400.0,duration=0.0),
        Settings(pair="paceTime",distance=0.0,duration=864.0),
        Settings(pair="distanceTime",distance=2400.0,duration=864.0,pace=0.0)
    )) {
        val resolved = Timeline(demo.copy(settings = s))
        checkCase(s.pair, close(resolved.distance, 2400.0) && close(resolved.duration, 864.0) && close(resolved.pace, 360.0))
    }
    val several = Timeline(demo.copy(settings = Settings(pair = "paceTime", duration = 900.0)))
    checkCase("6.25 laps", several.distance == 2500.0 && Geo.distance(t.at(36.0).position, several.at(900.0).position) < 0.005)
    for (p in listOf(180.0,720.0))
        checkCase("pace limit $p", close(Timeline(demo.copy(settings=Settings(pace=p))).pace,p))
    for (p in listOf(-1.0,0.0,179.99,720.01,Double.NaN,Double.POSITIVE_INFINITY))
        reject("invalid pace $p") { Timeline(demo.copy(settings=Settings(pace=p))) }
    reject("bad mode") { Timeline(demo.copy(settings=Settings(mode="bad"))) }
    reject("short open route") { Timeline(demo.copy(points=demo.points.take(8))) }
    reject("absent file times") { Timeline(demo.copy(settings=Settings(mode="original"))) }
    reject("conflicting legs") { Timeline(demo.copy(settings=Settings(mode="segments",segments=listOf(Leg(200.0,360.0))))) }
    reject("individual leg pace") {
        Timeline(demo.copy(settings = Settings(mode="segments",segments=listOf(Leg(200.0,150.0), Leg(200.0,570.0)))))
    }
    val legs = Timeline(demo.copy(settings=Settings(mode="segments")))
    checkCase("pace changes on exact boundary", legs.at(0.0).pace == 390.0 && legs.at(78.0).pace == 330.0 &&
        legs.at(78.0).distance == 200.0 && legs.at(144.0).distance == 400.0)
    val paused = demo.copy(settings=Settings(mode="original"),
        points=listOf(demo.points[0],demo.points[1],demo.points[1],demo.points[2]), seconds=listOf(0.0,12.0,22.0,23.0))
    val original = Timeline(paused)
    checkCase("file pause and warning", original.at(12.0).position == original.at(21.0).position &&
        original.at(15.0).pace == 0.0 && original.at(22.0).pace > 0.0 && original.warning.isNotEmpty())
    reject("duplicate file times") { Timeline(paused.copy(seconds = listOf(0.0, 12.0, 12.0, 23.0))) }
    reject("reversed file times") { Timeline(paused.copy(seconds = listOf(0.0, 12.0, 10.0, 23.0))) }
}

private fun importTests() {
    val file = """{"format":"tracklab-1","project":{"name":"样例 / [甲]","demo":false,
        "area":[{"lat":0,"lon":0},{"lat":0,"lon":1},{"lat":1,"lon":1},{"lat":1,"lon":0}],
        "points":[{"lat":0.5,"lon":0.5},{"lat":0.5,"lon":0.501}],
        "extra":[],"roads":{"ways":[]},"seconds":[0,40],
        "settings":{"mode":"original","pair":"paceTime","distance":111.19,"pace":360,"duration":40,
            "segments":[{"distance":200,"pace":365}]}}}"""
    fun read(content: String) = Projects.parse(content.byteInputStream())
    val p = read("\uFEFF" + file)
    checkCase("UTF-8 BOM, tracklab-1, settings and original seconds", p.name == "样例 / [甲]" &&
        p.settings.segments == listOf(Leg(200.0,365.0)) && Timeline(p).duration == 40.0 && Timeline(p).warning.isEmpty())
    checkCase("null seconds", read(file.replace("[0,40]", "null")).seconds == null)
    reject("unknown file format") { read(file.replace("tracklab-1","tracklab-2")) }
    reject("missing longitude") { read(file.replace("\"lon\"", "\"lng\"")) }
    reject("invalid coordinate") { read(file.replace("0.501","181")) }
    reject("timestamp count mismatch") { read(file.replace("[0,40]", "[0]")) }
    reject("untrusted nesting") { read("[".repeat(37)+"]".repeat(37)) }
    reject("truncated file") { read(file.dropLast(1)) }
    reject("oversize file") { read(" ".repeat(8*1024*1024+1)) }
}

fun main() {
    geometryTests()
    timingTests()
    importTests()
    cases += runMapGeometryTests()
    cases += runRouteLibraryTests()
    println("All $cases mobile core checks passed.")
}
