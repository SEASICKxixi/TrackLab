import dev.tracklab.mobile.core.*
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

fun runRouteLibraryTests(): Int {
    var count = 0
    fun verify(label: String, ok: Boolean) {
        check(ok) { "FAIL: $label" }
        println("PASS $label")
        count++
    }
    fun reject(label: String, action: () -> Unit) {
        verify(label, runCatching(action).exceptionOrNull() is IllegalArgumentException)
    }

    val project = Projects.stadium()
    val raw = RouteLibrary.encode(project)
    val doc = JSONObject(raw.toString(Charsets.UTF_8))
    val body = doc.getJSONObject("project")
    verify("route export uses desktop envelope", doc.getString("format") == "tracklab-1" &&
        body.getJSONArray("extra").length() == 0 && body.isNull("roads") && body.isNull("seconds"))
    verify("route export round-trips default loop", Projects.parse(raw.inputStream()) == project)
    val named = project.copy(
        name = "中文 / 测试 🏃 \"甲\"\n第 2 圈",
        seconds = project.points.indices.map { it * 1.75 },
        settings = Settings(mode = "original", pair = "paceTime", duration = 123.5),
        demo = false
    )
    val legs = project.copy(settings = Settings(mode = "segments", pair = "distanceTime",
        segments = listOf(Leg(100.0, 330.0), Leg(300.0, 370.0))))
    verify("route export preserves legs and calculation mode",
        Projects.parse(RouteLibrary.encode(legs).inputStream()) == legs)
    verify("route export preserves quotes, unicode, original times and settings",
        Projects.parse(RouteLibrary.encode(named).inputStream()) == named)
    reject("route export rejects mismatched timestamps") {
        RouteLibrary.encode(project.copy(seconds = listOf(0.0)))
    }
    reject("route export rejects invalid coordinate") {
        RouteLibrary.encode(project.copy(points = listOf(Pt(90.1, 0.0))))
    }
    reject("route export rejects excessive area") {
        RouteLibrary.encode(project.copy(area = List(20_001) { project.area.first() }))
    }
    val root = Files.createTempDirectory("tracklab-route-test-").toFile()
    val folder = File(root, "routes")
    val library = RouteLibrary(folder)
    try {
        verify("new route library starts empty", library.list().isEmpty())
        val one = library.save(named)
        val two = library.save(named.copy(settings = Settings()))
        verify("same title keeps both independent revisions", one != two &&
            library.load(one) == named && library.load(two).settings == Settings())
        check(one.setLastModified(two.lastModified() - 10_000))
        verify("newest saved route first", RouteLibrary(folder).list() == listOf(two, one))
        val outside = File(root, one.name).apply { writeBytes(raw) }
        val foreign = File(folder, "other.tracklab").apply { writeBytes(raw) }
        val temp = File(folder, ".tracklab-123.tmp").apply { writeBytes(raw) }
        verify("foreign and partial files hidden", library.list() == listOf(two, one))
        reject("read outside route directory rejected") { library.load(outside) }
        reject("read unrelated project rejected") { library.load(foreign) }
        verify("deletion restricted to saved files", !library.delete(outside) && !library.delete(foreign) &&
            !library.delete(temp) && outside.isFile && foreign.isFile && temp.isFile)
        val safe = library.save(project.copy(name = """../../越界\目录:*?"<>|"""))
        verify("title is never a path", safe.parentFile == folder && safe.name.contains("越界") &&
            safe.name.endsWith(".tracklab") && library.list().contains(safe))
        reject("failed save does not publish invalid values") {
            library.save(named.copy(settings = Settings(pace = Double.NaN)))
        }
        verify("only complete new files published", folder.listFiles()!!.size == 5 && library.load(one) == named)
        val link = File(folder, "软链接--20260203-150000-123456abcdef.tracklab")
        // Creating a symbolic link on Windows can require developer mode.
        if (runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.isSuccess) {
            verify("symbolic links hidden and not deleted", link !in library.list() && !library.delete(link))
            reject("symbolic link cannot be loaded") { library.load(link) }
        }
        verify("delete selected revision only", library.delete(one) && !library.delete(one) &&
            two.isFile && safe.isFile && outside.isFile)
    } finally {
        // Remove only entries in this disposable test folder. Never follow child links.
        folder.listFiles()?.forEach { Files.deleteIfExists(it.toPath()) }
        Files.deleteIfExists(folder.toPath())
        root.listFiles()?.forEach { Files.deleteIfExists(it.toPath()) }
        Files.deleteIfExists(root.toPath())
    }
    return count
}
