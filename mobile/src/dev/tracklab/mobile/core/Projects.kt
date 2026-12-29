package dev.tracklab.mobile.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object Projects {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_POINTS = 100_000

    /** Same 84 m straights and polygonal half-circles as desktop Example.Stadium(). */
    fun stadium(): Project {
        val arcs = 64
        val radius = (400.0 - 2 * 84.0) / (4 * arcs * sin(PI / (2 * arcs)))
        fun pt(x: Double, y: Double) = Pt(y / 111195.0802335329, x / 111195.0802335329)
        val path = mutableListOf(pt(0.0, radius))
        for (side in listOf(1, -1)) {
            for (i in 0..arcs) {
                val angle = i * PI / arcs
                path += pt(side * (42.0 + radius * sin(angle)), side * radius * cos(angle))
            }
            path += pt(0.0, -side * radius)
        }
        val area = listOf(
            pt(-95.0, 36.0), pt(-75.0, 52.0), pt(74.0, 52.0), pt(96.0, 32.0),
            pt(96.0, -32.0), pt(72.0, -52.0), pt(-75.0, -52.0), pt(-95.0, -32.0)
        )
        return Project("400 米测试环线", area, path, demo = true)
    }

    // Count bytes on the stream because a document provider need not report its size.
    // Bound nesting before org.json recursively constructs its object tree.
    private fun readDocument(input: InputStream): JSONObject {
        val buffer = ByteArray(16384)
        val data = ByteArrayOutputStream()
        var depth = 0
        var quoted = false
        var escape = false
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(data.size() + count <= MAX_BYTES) { "手机端支持 8 MiB 以内的项目，请缩小路网或裁剪轨迹。" }
            for (i in 0 until count) {
                val ch = buffer[i].toInt().toChar()
                if (quoted) {
                    if (escape) escape = false
                    else if (ch == '\\') escape = true
                    else if (ch == '"') quoted = false
                } else when (ch) {
                    '"' -> quoted = true
                    '{', '[' -> require(++depth <= 36) { "项目嵌套过深。" }
                    '}', ']' -> require(--depth >= 0) { "项目文件格式错误。" }
                    '/', '#', '\'' -> throw IllegalArgumentException("请使用桌面端保存的标准 JSON 项目。")
                }
            }
            data.write(buffer, 0, count)
        }
        require(!quoted && depth == 0) { "项目文件不完整。" }
        return JSONObject(data.toString("UTF-8").removePrefix("\uFEFF"))
    }

    private fun number(value: Any?): Double {
        val n = (value as? Number)?.toDouble()
        require(n != null && n.isFinite()) { "项目的坐标或运动参数不是有效数字。" }
        return n
    }

    private fun JSONObject.value(key: String, fallback: Double): Double =
        if (has(key)) number(get(key)) else fallback

    private fun points(items: JSONArray, max: Int): List<Pt> {
        require(items.length() <= max) { "项目点数过多，请先裁剪轨迹或区域。" }
        return List(items.length()) { i ->
            val p = items.getJSONObject(i)
            Pt(number(p.get("lat")), number(p.get("lon"))).also {
                require(Geo.valid(it)) { "项目坐标超出经纬度范围。" }
            }
        }
    }

    /** Import the immutable playback subset. Roads and manual links belong to the
     * desktop editor. Route validation runs again when Timeline is constructed. */
    fun parse(input: InputStream): Project {
        try {
            val doc = readDocument(input)
            require(doc.optString("format") == "tracklab-1") { "请导入桌面端保存的 .tracklab 项目。" }
            val project = doc.getJSONObject("project")
            val name = project.optString("name", "导入路线").trim().ifEmpty { "导入路线" }
            require(name.length <= 256) { "项目名称过长。" }
            val s = project.getJSONObject("settings")
            val defaults = Settings()
            val segments = if (s.has("segments")) {
                val legs = s.getJSONArray("segments")
                require(legs.length() <= MAX_POINTS) { "配速分段过多。" }
                List(legs.length()) { i ->
                    val leg = legs.getJSONObject(i)
                    Leg(number(leg.get("distance")), number(leg.get("pace")))
                }
            } else defaults.segments
            val settings = Settings(
                mode = s.optString("mode", defaults.mode),
                pair = s.optString("pair", defaults.pair),
                distance = s.value("distance", defaults.distance),
                pace = s.value("pace", defaults.pace),
                duration = s.value("duration", defaults.duration),
                segments = segments
            )
            val area = points(project.getJSONArray("area"), 20_000)
            val path = points(project.getJSONArray("points"), MAX_POINTS)
            val seconds = if (project.isNull("seconds")) null else {
                val times = project.getJSONArray("seconds")
                require(times.length() == path.size) { "轨迹点数与时间记录数量不一致。" }
                List(times.length()) { number(times.get(it)) }
            }
            return Project(name, area, path, seconds, settings, project.optBoolean("demo", false))
        } catch (ex: JSONException) {
            throw IllegalArgumentException("无法解析项目，请检查区域、路线及运动参数。", ex)
        } catch (ex: IOException) {
            throw IllegalArgumentException("无法读取项目，请检查文件是否完整及访问权限。", ex)
        }
    }
}
