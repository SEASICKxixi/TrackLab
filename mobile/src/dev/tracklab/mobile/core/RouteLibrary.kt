package dev.tracklab.mobile.core

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Use a dedicated directory in the app's private storage. All methods perform disk I/O. */
class RouteLibrary(private val directory: File) {
    private fun owns(file: File): Boolean =
        file.absoluteFile.parentFile == directory.absoluteFile &&
            filename.matches(file.name) &&
            Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) &&
            Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)

    fun list(): List<File> {
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) return emptyList()
        return directory.listFiles().orEmpty().filter(::owns)
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
    }

    fun load(file: File): Project {
        require(owns(file)) { "路线不存在或不属于本机路线库。" }
        return Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use { Projects.parse(it) }
    }

    fun delete(file: File): Boolean = owns(file) && Files.deleteIfExists(file.toPath())

    fun save(project: Project): File {
        val data = encode(project)
        val folder = directory.toPath()
        Files.createDirectories(folder)
        require(Files.isDirectory(folder, NOFOLLOW_LINKS)) { "本机路线库目录不可用。" }
        val title = project.name.replace(unsafeName, " ").trim().take(40).trim().ifEmpty { "未命名路线" }
        val date = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        // Publish only complete files. Each save gets a new identity, even for the same title.
        val temp = Files.createTempFile(folder, ".tracklab-", ".tmp")
        try {
            FileOutputStream(temp.toFile()).use { out ->
                out.write(data)
                out.fd.sync()
            }
            val revision = UUID.randomUUID().toString().replace("-", "").take(12)
            val target = folder.resolve("$title--$date-$revision.tracklab")
            check(Files.notExists(target, NOFOLLOW_LINKS)) { "路线文件名冲突，请重新保存。" }
            Files.move(temp, target, ATOMIC_MOVE)
            return target.toFile()
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    companion object {
        private val unsafeName = Regex("""[^\p{L}\p{N}_ -]+""")
        private val filename = Regex("""[\p{L}\p{N}_ -]{1,40}--[0-9]{8}-[0-9]{6}-[0-9a-f]{12}\.tracklab""")
        private const val MAX_BYTES = 8 * 1024 * 1024

        /** Write the desktop tracklab-1 format without allocating a JSONObject per track point. */
        fun encode(project: Project): ByteArray {
            val settings = project.settings
            require(project.name.length <= 256) { "项目名称过长。" }
            require(project.area.size <= 20_000 && project.points.size <= 100_000 &&
                settings.segments.size <= 100_000) { "区域、路线或配速分段过多。" }
            require(project.seconds == null || project.seconds.size == project.points.size) {
                "轨迹点数与时间记录数量不一致。"
            }
            val json = buildString {
                append("""{"format":"tracklab-1","project":{"name":""").append(JSONObject.quote(project.name))
                append(",\"demo\":").append(project.demo)
                append(",\"area\":")
                points(project.area)
                append(",\"points\":")
                points(project.points)
                append(",\"seconds\":")
                if (project.seconds == null) append("null") else {
                    append('[')
                    project.seconds.forEachIndexed { i, t ->
                        if (i > 0) append(',')
                        number(t)
                    }
                    append(']')
                }
                append(""","extra":[],"roads":null,"settings":{"mode":""").append(JSONObject.quote(settings.mode))
                append(",\"pair\":").append(JSONObject.quote(settings.pair))
                append(",\"distance\":").number(settings.distance)
                append(",\"pace\":").number(settings.pace)
                append(",\"duration\":").number(settings.duration)
                append(",\"segments\":[")
                settings.segments.forEachIndexed { i, leg ->
                    if (i > 0) append(',')
                    append("{\"distance\":").number(leg.distance)
                    append(",\"pace\":").number(leg.pace)
                    append('}')
                }
                append("]}}}")
            }
            val bytes = json.toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_BYTES) { "项目超过 8 MiB，请先裁剪轨迹。" }
            return bytes
        }

        private fun StringBuilder.number(n: Double) {
            require(n.isFinite()) { "项目时间或运动参数无效。" }
            append(n)
        }

        private fun StringBuilder.points(items: List<Pt>) {
            append('[')
            items.forEachIndexed { i, point ->
                require(Geo.valid(point)) { "项目坐标超出经纬度范围。" }
                if (i > 0) append(',')
                append("{\"lat\":").append(point.lat).append(",\"lon\":").append(point.lon).append('}')
            }
            append(']')
        }
    }
}
