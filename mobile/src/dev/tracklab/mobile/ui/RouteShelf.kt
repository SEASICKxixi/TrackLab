package dev.tracklab.mobile.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.text.InputFilter
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import dev.tracklab.mobile.core.Project
import dev.tracklab.mobile.core.RouteLibrary
import dev.tracklab.mobile.core.Timeline
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Activity-owned route picker. The system document picker returns through exportResult. */
class RouteShelf(private val activity: Activity, private val onLoad: (Project) -> Unit) {
    private data class Row(val file: File, val title: String, val date: String)
    private val worker = Executors.newSingleThreadExecutor()
    private val library by lazy { RouteLibrary(File(activity.filesDir, "routes")) }
    private val dialogs = mutableSetOf<AlertDialog>()
    private var pending: File? = null
    private var closed = false
    private val alive get() = !closed && !activity.isDestroyed && !activity.isFinishing
    private val teal = 0xff007662.toInt()
    private val navy = 0xff123347.toInt()
    private val slate = 0xff506877.toInt()
    private val red = 0xffa2411b.toInt()
    private fun dp(n: Int) = (n * activity.resources.displayMetrics.density + 0.5f).toInt()
    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private fun dialog(builder: AlertDialog.Builder): AlertDialog {
        val d = builder.create()
        dialogs.add(d)
        d.setOnDismissListener { dialogs.remove(d) }
        d.show()
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(teal)
        d.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(slate)
        return d
    }

    private fun dismissAll() {
        dialogs.toList().forEach { it.dismiss() }
        dialogs.clear()
    }

    private fun <T> perform(heading: String, job: () -> T, done: (T) -> Unit) {
        if (!alive) return
        val spinner = dialog(AlertDialog.Builder(activity).setMessage(heading).setCancelable(false))
        worker.execute {
            val result = runCatching(job)
            activity.runOnUiThread {
                if (!alive) return@runOnUiThread
                spinner.dismiss()
                result.onSuccess(done).onFailure { e ->
                    val why = if (e is IllegalArgumentException || e is IllegalStateException) e.message else null
                    dialog(AlertDialog.Builder(activity).setTitle("路线操作未完成")
                        .setMessage(why ?: "请检查文件是否存在、存储空间和读写权限。")
                        .setPositiveButton("知道了", null))
                }
            }
        }
    }

    fun show(current: Project) {
        perform("正在读取本机路线…", {
            val format = SimpleDateFormat("yyyy/MM/dd  HH:mm:ss", Locale.ROOT)
            library.list().map { Row(it, it.name.substringBeforeLast("--"), format.format(Date(it.lastModified()))) }
        }) { rows ->
            dismissAll()
            val content = if (rows.isEmpty()) TextView(activity).apply {
                text = "还没有保存的路线。\n保存后，区域、轨迹和配速设置可在本机重复使用。"
                textSize = 15f
                setPadding(dp(24), dp(20), dp(24), dp(8))
                setTextColor(slate)
            } else ListView(activity).apply {
                adapter = object : BaseAdapter() {
                    override fun getCount() = rows.size
                    override fun getItem(position: Int) = rows[position]
                    override fun getItemId(position: Int) = position.toLong()
                    override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
                        val box = recycled as? LinearLayout ?: rowView()
                        val entry = rows[position]
                        val labels = box.getChildAt(0) as LinearLayout
                        (labels.getChildAt(0) as TextView).text = entry.title
                        (labels.getChildAt(1) as TextView).text = entry.date
                        return box
                    }
                }
                setOnItemClickListener { _, _, index, _ -> options(current, rows[index]) }
            }
            val shelf = dialog(AlertDialog.Builder(activity).setTitle("我的路线  ·  "+rows.size)
                .setView(content).setNegativeButton("关闭", null).setPositiveButton("保存当前路线", null))
            shelf.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { nameAndSave(current) }
        }
    }

    private fun rowView() = LinearLayout(activity).apply {
        setPadding(dp(24), dp(14), dp(22), dp(14))
        gravity = Gravity.CENTER_VERTICAL
        val labels = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(activity).apply {
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(navy)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(activity).apply {
                textSize = 13f
                setTextColor(slate)
                setPadding(0, dp(3), 0, 0)
            })
        }
        addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(activity).apply { text = "管理  ›"; setTextColor(teal); textSize = 14f })
    }

    private fun nameAndSave(current: Project) {
        val field = EditText(activity).apply {
            hint = "留空使用原名称"
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(256))
            setText(current.name)
            setSelectAllOnFocus(true)
            setTextColor(navy)
        }
        val box = FrameLayout(activity).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(field)
        }
        dialog(AlertDialog.Builder(activity).setTitle("保存当前路线")
            .setMessage("每次保存都会新建一份，保留已有的同名路线。")
            .setView(box).setNegativeButton("取消", null).setPositiveButton("保存") { _, _ ->
                val name = field.text.toString().trim().ifEmpty { current.name.ifBlank { "未命名路线" } }
                val project = current.copy(name = name)
                perform("正在检查并保存…", { Timeline(project); library.save(project) }) {
                    toast("已保存到本机路线库")
                    show(current)
                }
            })
    }

    private fun options(current: Project, row: Row) {
        dialog(AlertDialog.Builder(activity).setTitle(row.title)
            .setItems(arrayOf("打开路线", "导出 .tracklab 文件", "删除这份路线")) { _, choice ->
                when (choice) {
                    0 -> perform("正在检查路线…", { library.load(row.file).also { Timeline(it) } }) {
                        dismissAll()
                        onLoad(it)
                    }
                    1 -> confirmExport(row)
                    2 -> dialog(AlertDialog.Builder(activity).setTitle("删除这份路线？")
                        .setMessage("「"+row.title+"」\n"+row.date+"\n\n删除后无法恢复，其他同名路线不受影响。")
                        .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
                            perform("正在删除…", { library.delete(row.file) }) {
                                toast(if (it) "已删除" else "该路线已经不存在")
                                show(current)
                            }
                        }).getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(red)
                }
            }.setNegativeButton("取消", null))
    }

    @Suppress("DEPRECATION")
    private fun confirmExport(row: Row) {
        dialog(AlertDialog.Builder(activity).setTitle("导出路线")
            .setMessage("文件包含区域边界、轨迹坐标和配速设置，可能透露位置。请选择可信的保存位置。")
            .setNegativeButton("取消", null).setPositiveButton("选择位置") { _, _ ->
                perform("正在检查路线…", { Timeline(library.load(row.file)) }) {
                    pending = row.file
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
                        .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, row.title + ".tracklab")
                    try {
                        activity.startActivityForResult(intent, 36)
                    } catch (_: RuntimeException) {
                        pending = null
                        toast("无法打开文件选择器，请检查系统文件应用。")
                    }
                }
            })
    }

    fun exportResult(uri: Uri?) {
        val file = pending
        pending = null
        if (!alive || uri == null) return
        if (file == null) { toast("未找到待导出路线，请在路线库重新导出。"); return }
        perform("正在导出路线…", {
            val bytes = RouteLibrary.encode(library.load(file))
            val output = activity.contentResolver.openOutputStream(uri, "wt") ?: error("无法写入，请选择可写目录。")
            output.use { it.write(bytes) }
        }) { toast("已导出 .tracklab 路线文件") }
    }

    fun close() {
        closed = true
        pending = null
        dismissAll()
        worker.shutdownNow()
    }
}
