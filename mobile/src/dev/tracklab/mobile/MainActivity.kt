package dev.tracklab.mobile

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.util.Rational
import android.view.View
import android.graphics.Color
import android.location.LocationManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.Toast
import dev.tracklab.mobile.core.*
import dev.tracklab.mobile.ui.Dashboard
import dev.tracklab.mobile.ui.MiniDashboard
import dev.tracklab.mobile.ui.RouteShelf
import java.io.File
import org.json.JSONObject
import java.util.concurrent.Executors

@Suppress("DEPRECATION")
class MainActivity: Activity() {
    private lateinit var dashboard:Dashboard
    private lateinit var shelf:RouteShelf
    private lateinit var mini:MiniDashboard
    private val handler=Handler(Looper.getMainLooper())
    private val worker=Executors.newSingleThreadExecutor()
    private var busy=false
    private var export:ByteArray?=null
    private var reportAvailable=false
    private val refresh=object:Runnable {
        override fun run() {
            render()
            handler.postDelayed(this,500)
        }
    }
    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        export=state?.getByteArray("export")
        window.setDecorFitsSystemWindows(false)
        val root=FrameLayout(this)
        root.setBackgroundColor(Color.rgb(16,47,65))
        root.setOnApplyWindowInsetsListener { v,win ->
            val p=win.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            if(isInPictureInPictureMode) v.setPadding(0,0,0,0)
            else v.setPadding(p.left,p.top,p.right,p.bottom)
            WindowInsets.CONSUMED
        }
        dashboard=Dashboard(this,::action)
        shelf=RouteShelf(this){project->if(!Run.active)load(project)}
        root.addView(dashboard,FrameLayout.LayoutParams(-1,-1))
        mini=MiniDashboard(this)
        root.addView(mini,FrameLayout.LayoutParams(-1,-1))
        setContentView(root)
        layoutForWindow(isInPictureInPictureMode)
        window.insetsController?.setSystemBarsAppearance(0,WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        dashboard.load(Run.project)
        if(!Run.active) {
            val last=Run.file(this)
            if(last.baseFile.exists()) runCatching {
                val doc=JSONObject(last.readFully().toString(Charsets.UTF_8))
                if(doc.optString("state") in listOf("ready","preview","running","paused")) {
                    Run.message="上次回放意外中断，报告仅包含停止前的部分数据。"
                    doc.put("state","interrupted").put("message",Run.message)
                    val stream=last.startWrite()
                    try { stream.write(doc.toString(2).toByteArray());last.finishWrite(stream) }
                    catch(e:Exception) {last.failWrite(stream)}
                }
            }
        }
        if(state==null && !Run.active && !getSharedPreferences("playback",MODE_PRIVATE).getBoolean("guideSeen",false)) guide()
    }

    override fun onStart() {
        super.onStart()
        if(!Run.active && getSharedPreferences("playback",MODE_PRIVATE).getBoolean("ownsProvider",false)) {
            Run.message=if(PlaybackService.removeMock(this)) "已清理上次模拟定位，可在开发者选项中取消选择。"
            else "请在开发者选项中重新选择 TrackLab Mobile，返回这里清理模拟定位后再取消选择。"
        }
        handler.post(refresh)
    }
    override fun onSaveInstanceState(outState:Bundle) {
        super.onSaveInstanceState(outState)
        export?.let { outState.putByteArray("export",it) }
    }
    override fun onStop() {
        handler.removeCallbacks(refresh)
        if(!Run.active && Run.plan==null) Run.project=dashboard.current()
        super.onStop()
    }
    override fun onDestroy() {shelf.close();worker.shutdownNow();super.onDestroy()}

    private fun layoutForWindow(small:Boolean) {
        mini.visibility=if(small) View.VISIBLE else View.GONE
        dashboard.visibility=if(small) View.GONE else View.VISIBLE
        if(small) mini.bind(Run.project)
        window.decorView.requestApplyInsets()
    }
    override fun onPictureInPictureModeChanged(small:Boolean, config:Configuration) {
        super.onPictureInPictureModeChanged(small,config)
        layoutForWindow(small)
        render()
    }
    private fun miniWindow() {
        if(!Run.active || isInPictureInPictureMode) return
        val ok=runCatching {
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
                enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16,9)).build())
        }.getOrDefault(false)
        if(!ok) note("未能进入小窗。可在应用设置中允许画中画，或手动分屏并保持两个应用可见。")
    }
    private fun render(){
        window.decorView.keepScreenOn=Run.active
        if(isInPictureInPictureMode) {
            mini.render(Run.state,Run.plan,Run.elapsed)
            return
        }
        reportAvailable=Run.file(this).baseFile.exists()&&!Run.active
        dashboard.update(Run.state,Run.elapsed,Run.message,reportAvailable)
    }
    private fun note(msg:String){Toast.makeText(this,msg,Toast.LENGTH_LONG).show()}
    private fun problem(reason:String) {
        if(!Run.active){Run.state="error";Run.message=reason}
        render()
        AlertDialog.Builder(this).setTitle("请检查测试设置").setMessage(reason).setPositiveButton("知道了",null).show()
    }
    private fun launch(settings:String,uri:Uri?=null) {
        runCatching { startActivity(Intent(settings,uri)) }.onFailure {note("请在手机设置中手动打开对应的选项。")}
    }
    private fun devOptions()=launch(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    private fun guide(){
        val configured=if(Run.allowed(this)) "已指定" else "待设置"
        AlertDialog.Builder(this).setTitle("在手机上验证模拟定位")
            .setMessage("1　开发者选项 → 选择模拟位置信息应用 → TrackLab Mobile（"+configured+"）。\n\n2　点击「准备回放」，按提示开启精确位置和通知。此时还不会发送位置。\n\n3　打开 TrackLab 观察器，选择相应模式并开始观察。下拉通知栏，展开 TrackLab 通知，点「开始回放」。\n\n4　结束后停止观察，分别导出两份摘要。\n\n仅在授权测试设备上使用。回放影响设备 GPS，其他应用也可能读到带测试标记的位置。结束后建议取消模拟位置应用。")
            .setPositiveButton("知道了",null).setNeutralButton("开发者选项"){_,_->devOptions()}
            .setOnDismissListener { getSharedPreferences("playback",MODE_PRIVATE).edit().putBoolean("guideSeen",true).apply() }.show()
    }

    private fun action(name:String) {
        if(busy){note("正在处理项目，请稍候");return}
        try{
            when(name) {
                "help" -> guide()
                "pip" -> miniWindow()
                "map" -> if(!Run.active) {
                    Run.project=dashboard.current()
                    startActivityForResult(Intent(this,MapActivity::class.java),35)
                }
                "routes" -> if(!Run.active) shelf.show(dashboard.current())
                "preview" -> if(Run.state=="ready"){
                    AlertDialog.Builder(this).setTitle("发送静止的测试起点？")
                        .setMessage("此操作会改变整台设备的 GPS 读数，其他应用也可能接收到模拟位置。只在授权测试时使用。\n\n起点预览最多 2 分钟，不计入回放。请保持亮屏和小窗可见，点击通知中的「开始回放」才会沿路线移动，点「停止」恢复。")
                        .setNegativeButton("取消",null).setPositiveButton("预览起点"){_,_->
                            if(Run.state=="ready")startService(Intent(this,PlaybackService::class.java).setAction("preview"))
                        }.show()
                }
                "observer" -> {
                    val i=packageManager.getLaunchIntentForPackage("dev.tracklab.observer")
                    if(i==null) note("请先安装随包提供的 TrackLab 观察器。")
                    else startActivity(i)
                }
                "demo" -> if(!Run.active) load(Projects.stadium())
                "import" -> if(!Run.active) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .setType("*/*").addCategory(Intent.CATEGORY_OPENABLE),31)
                "report" -> if(reportAvailable) {
                    export=Run.file(this).readFully()
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
                        .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"TrackLab-Mobile-${System.currentTimeMillis()}.json"),32)
                }
                "prepare" -> if(!Run.active) prepare()
                "start","pause","resume","stop" -> if(Run.active) {
                    startService(Intent(this,PlaybackService::class.java).setAction(name))
                }
            }
        }catch(e:Exception){problem(e.message?:"操作未完成，请检查系统设置。")}
    }
    private fun load(project:Project){
        Run.project=project
        Run.elapsed=0.0
        Run.state="idle"
        Run.message=""
        dashboard.load(project)
        render()
    }
    private fun prepare() {
        val permissions=mutableListOf<String>()
        if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        if(permissions.isNotEmpty()) {requestPermissions(permissions.toTypedArray(),33);return}
        val issue=Run.check(this)
        if(issue!=null) {
            AlertDialog.Builder(this).setTitle("尚未就绪").setMessage(issue)
                .setNegativeButton("取消",null).setPositiveButton("打开设置"){_,_->
                    when {
                        !Run.allowed(this) -> devOptions()
                        !getSystemService(LocationManager::class.java)!!.isLocationEnabled -> launch(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                        else -> launch(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName"))
                    }
                }.show()
            return
        }
        val project=dashboard.current()
        // Reuse the worker's validated geometry, including on large imported routes.
        val plan=dashboard.validatedTimeline() ?: run {
            note("请等待路线检查完成，确认参数有效后再准备。")
            return
        }
        fun arm(){
            Run.project=project
            Run.plan=plan
            Run.elapsed=0.0
            Run.message="正在准备…"
            try{startForegroundService(Intent(this,PlaybackService::class.java).setAction("prepare"))}
            catch(e:RuntimeException){Run.plan=null;problem("无法启动前台服务，请检查权限并在手机界面重试。")}
        }
        if(plan.warning.isNotEmpty()) AlertDialog.Builder(this).setTitle("原始时间提醒").setMessage(plan.warning)
            .setNegativeButton("取消",null).setPositiveButton("按原速测试"){_,_->arm()}.show()
        else arm()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode!=33) return
        if(grantResults.isEmpty()||grantResults.any{it!=PackageManager.PERMISSION_GRANTED})
            AlertDialog.Builder(this).setTitle("需要精确位置和通知")
                .setMessage("请在应用设置中允许使用期间的精确位置与通知，然后重新准备。无需始终允许定位。")
                .setNegativeButton("关闭",null).setPositiveButton("应用设置"){_,_->launch(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName"))}.show()
        else action("prepare")
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==36){shelf.exportResult(if(resultCode==RESULT_OK)data?.data else null);return}
        if(requestCode==35) {
            if(resultCode!=RESULT_OK||Run.active)return
            val fileName=data?.getStringExtra("routeFile")?:return
            busy=true
            worker.execute {
                val result=runCatching{
                    val dir=File(filesDir,"routes")
                    RouteLibrary(dir).load(File(dir,fileName)).also{ Timeline(it) }
                }
                runOnUiThread{
                    busy=false
                    if(!isDestroyed&&!isFinishing&&!Run.active) result.onSuccess{
                        load(it);note("路线已保存。默认一圈，修改距离可连续绕圈。")
                    }.onFailure{ problem(it.message?:"打开路线失败") }
                }
            }
            return
        }
        val uri=data?.data
        if(resultCode!=RESULT_OK || uri==null){export=null;return}
        if(requestCode==32) {
            runCatching {
                val bytes=requireNotNull(export)
                requireNotNull(contentResolver.openOutputStream(uri,"wt")).use{it.write(bytes)}
            }.onSuccess {note("已导出控制端摘要")}.onFailure{note("摘要写入失败，请选择本机可写目录。")}
            export=null
        }
        if(requestCode==31 && !Run.active) {
            busy=true
            note("正在读取并检查路线…")
            worker.execute {
                val result=runCatching {
                    val source=contentResolver.openInputStream(uri)?:error("无法读取该文件。")
                    source.use{Projects.parse(it)}.also{Timeline(it)}
                }
                runOnUiThread {
                    busy=false
                    if(!isDestroyed&&!isFinishing)result.onSuccess{load(it)}.onFailure{problem(it.message?:"文件无效，请选择 .tracklab 项目。")}
                }
            }
        }
    }
}
