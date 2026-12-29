package dev.tracklab.mobile

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.pm.ServiceInfo
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.*
import android.util.AtomicFile
import dev.tracklab.mobile.core.*
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/** Service callbacks and UI commands are serialized on the main looper. Never persist coordinates. */
object Run {
    const val CHANNEL = "location_test_v1"
    var project = Projects.stadium()
    var plan: Timeline? = null
    var state = "idle"
    var elapsed = 0.0
    var message = ""
    var previewUntilMillis=0L
    val previewSecondsLeft get() = ((previewUntilMillis-SystemClock.elapsedRealtime()+999)/1000).coerceAtLeast(0L)
    val active get() = state in listOf("ready","preview","running","paused")
    fun file(c: Context) = AtomicFile(File(c.filesDir, "report.json"))
    fun allowed(c: Context): Boolean = runCatching {
        c.getSystemService(AppOpsManager::class.java)!!.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), c.packageName
        ) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun check(c: Context): String? {
        if (!allowed(c)) return "请先在开发者选项中将 TrackLab Mobile 设为模拟位置信息应用。"
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PERMISSION_GRANTED)
            return "请为 TrackLab Mobile 开启使用期间的精确位置权限。"
        if (!c.getSystemService(LocationManager::class.java)!!.isLocationEnabled)
            return "请打开手机的系统定位。"
        val manager=c.getSystemService(NotificationManager::class.java)!!
        if (!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE)
            return "请允许回放通知，以便从通知栏操作和停止。"
        return null
    }
}

@Suppress("DEPRECATION")
class PlaybackService: Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val location by lazy { getSystemService(LocationManager::class.java)!! }
    private val notices by lazy { getSystemService(NotificationManager::class.java)!! }
    private val prefs by lazy { getSharedPreferences("playback", MODE_PRIVATE) }
    private val provider=LocationManager.GPS_PROVIDER
    private val session=UUID.randomUUID().toString()
    private var wake: PowerManager.WakeLock? = null
    private var origin=0L
    private var started=0L
    private var count=0
    private var previewFixes=0
    private var metres=0.0
    private var base=0.0
    private var claimed=false
    private var finishing=false
    private var pausedAt=0L
    private var pauses=0
    private var lastNotice=-1L
    private var previousFixNanos=0L
    private var longestGap=0.0
    private val tick=Runnable { advance() }
    private val plan get() = requireNotNull(Run.plan)
    override fun onBind(intent:Intent?) = null

    private fun notifyState():Notification {
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE)
        val title=when(Run.state) {
            "preview" -> "正在预览起点"
            "running" -> "正在回放"
            "paused" -> "已暂停"
            else -> "已准备 · 等待手动开始"
        }
        val text=when(Run.state) {
            "ready" -> "观察器就绪后，点「开始回放」"
            "preview" -> "静止模拟定位，未计时 · ${Run.previewSecondsLeft} 秒后停止"
            else -> String.format(Locale.ROOT,"%.1f / %.1f 米　%02d:%02d",metres,plan.distance,
                Run.elapsed.toInt()/60,Run.elapsed.toInt()%60)
        }
        val b=Notification.Builder(this,Run.CHANNEL)
            .setContentTitle("TrackLab · "+title).setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .setCategory(Notification.CATEGORY_SERVICE).setVisibility(Notification.VISIBILITY_PUBLIC)
        if(Build.VERSION.SDK_INT>=31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        fun add(action:String,label:String,icon:Int) {
            val i=Intent(this,PlaybackService::class.java).setAction(action).putExtra("run",session)
            val pi=PendingIntent.getService(this,action.hashCode(),i,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(icon,label,pi).build())
        }
        when(Run.state) {
            "running" -> add("pause","暂停",android.R.drawable.ic_media_pause)
            "paused" -> add("resume","继续",android.R.drawable.ic_media_play)
            else -> add("start","开始回放",android.R.drawable.ic_media_play)
        }
        add("stop","停止",android.R.drawable.ic_delete)
        return b.build()
    }

    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val command=intent?.action
        if (Run.plan==null || finishing) {stopSelf();return START_NOT_STICKY}
        if(intent!=null && intent.hasExtra("run") && intent.getStringExtra("run")!=session) return START_NOT_STICKY
        try {
            when(command) {
                "prepare" -> {
                    if(Run.active) return START_NOT_STICKY
                    notices.createNotificationChannel(NotificationChannel(Run.CHANNEL,"定位回放与控制",NotificationManager.IMPORTANCE_LOW))
                    Run.check(this)?.let { error(it) }
                    Run.state="ready"
                    Run.elapsed=0.0
                    Run.message="已准备。请先打开观察器，再从通知栏开始。"
                    startForeground(204,notifyState(),ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                    report()
                    pausedAt=SystemClock.elapsedRealtime()
                    handler.postDelayed(tick,2000)
                }
                "preview" -> if(Run.state=="ready") beginPreview()
                "start" -> if(Run.state=="ready" || Run.state=="preview") begin(false)
                "resume" -> if(Run.state=="paused") begin(true)
                "pause" -> if(Run.state=="running") {
                    handler.removeCallbacks(tick)
                    base=Run.elapsed
                    Run.state="paused"
                    Run.message="已暂停，仍占用 GPS。观察器计入暂停时间，点「停止」恢复定位。"
                    pauses++
                    releaseWake()
                    pausedAt=SystemClock.elapsedRealtime()
                    report()
                    notices.notify(204,notifyState())
                    handler.postDelayed(tick,2000)
                }
                "stop" -> end("stopped",if(Run.state=="preview") "已停止起点预览。" else "已停止回放。")
            }
        } catch(e:Exception) {fail(e)}
        return START_NOT_STICKY
    }

    // The preview and playback share a single test provider. Preparing does not claim GPS.
    private fun claimProvider() {
        if(claimed) return
        check(prefs.edit().putBoolean("ownsProvider",true).commit()) { "无法保存定位恢复状态，请检查可用空间。" }
        claimed=true
        location.addTestProvider(provider,false,true,false,false,true,true,true,
            Criteria.POWER_LOW,Criteria.ACCURACY_FINE)
        location.setTestProviderEnabled(provider,true)
    }

    private fun acquireWake(durationMillis:Long) {
        releaseWake()
        val lock=getSystemService(PowerManager::class.java)!!.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"TrackLab:Playback")
        wake=lock
        lock.acquire(durationMillis.coerceIn(0,86400000L)+10000L)
    }

    private fun beginPreview() {
        handler.removeCallbacks(tick)
        Run.check(this)?.let { error(it) }
        claimProvider()
        acquireWake(PREVIEW_MILLIS)
        Run.previewUntilMillis=SystemClock.elapsedRealtime()+PREVIEW_MILLIS
        Run.state="preview"
        Run.message="正在发送静止起点，尚未开始计时。预览限时 2 分钟。"
        advance()
    }

    private fun previewExpired():Boolean {
        if(Run.state!="preview" || Run.previewSecondsLeft>0L) return false
        end("stopped","起点预览已满 2 分钟，已自动停止。")
        return true
    }

    private fun begin(resume:Boolean) {
        handler.removeCallbacks(tick)
        Run.check(this)?.let { error(it) }
        if(previewExpired()) return
        claimProvider()
        acquireWake(((plan.duration-base)*1000).toLong())
        Run.previewUntilMillis=0L
        Run.state="running"
        Run.message="测试定位正在发送，结束后请核对独立观察结果。"
        if(!resume) started=System.currentTimeMillis()
        origin=SystemClock.elapsedRealtimeNanos()
        previousFixNanos=0L
        lastNotice=-1L
        advance()
    }

    private fun sendFix(sample:Sample, now:Long, preview:Boolean) {
        val fix=Location(provider).apply {
            latitude=sample.position.lat
            longitude=sample.position.lon
            accuracy=4f
            time=System.currentTimeMillis()
            elapsedRealtimeNanos=now
            speed=if(!preview && sample.pace>0.0)(1000.0/sample.pace).toFloat() else 0f
            extras=Bundle().apply {
                putString("tracklabSessionId",session)
                if(preview) putBoolean("tracklabPreview",true)
            }
        }
        location.setTestProviderLocation(provider,fix)
    }

    private fun advance() {
        try {
            Run.check(this)?.let{error(it)}
            if(Run.state=="preview") {
                if(previewExpired()) return
                sendFix(plan.at(0.0),SystemClock.elapsedRealtimeNanos(),true)
                previewFixes++
                notices.notify(204,notifyState())
                if(previewFixes==1 || previewFixes%5==0) report()
                // Skip missed ticks instead of sending a burst after system suspension.
                val left=Run.previewUntilMillis-SystemClock.elapsedRealtime()
                handler.postDelayed(tick,if(left<=0L) 0L else (left-1L)%1000L+1L)
                return
            }
            if(Run.state!="running") {
                if(SystemClock.elapsedRealtime()-pausedAt>=900000L) end("stopped","等待超过 15 分钟，已结束本次测试。")
                else handler.postDelayed(tick,2000)
                return
            }
            val now=SystemClock.elapsedRealtimeNanos()
            val at=if(count==0) 0.0 else (base+(now-origin)/1e9).coerceAtMost(plan.duration)
            val sample=plan.at(at)
            sendFix(sample,now,false)
            if(previousFixNanos!=0L) longestGap=maxOf(longestGap,(now-previousFixNanos)/1e9)
            previousFixNanos=now
            count++
            Run.elapsed=at
            metres=sample.distance
            if(at>=plan.duration) {
                val message=if(longestGap>2.5) String.format(Locale.ROOT,
                    "发送曾间断 %.1f 秒。请结束观察并核对，重测时使用小窗或分屏。",longestGap)
                    else "回放已完成，请结束观察并核对实测摘要。"
                end("completed",message)
                return
            }
            if(at.toLong()!=lastNotice){
                lastNotice=at.toLong()
                notices.notify(204,notifyState())
            }
            if(count==1 || count%5==0) report()
            val remaining=(plan.duration-base)*1000.0
            val passed=(SystemClock.elapsedRealtimeNanos()-origin)/1e6
            val next=minOf(remaining,(kotlin.math.floor(passed/1000.0)+1)*1000)
            handler.postDelayed(tick,kotlin.math.ceil(next-passed).toLong().coerceAtLeast(1))
        } catch(e:Exception){fail(e)}
    }

    private fun fail(e:Exception) {
        val why=when(e) {
            is SecurityException -> "请检查精确定位权限，并在开发者选项指定 TrackLab Mobile。"
            is IllegalStateException -> e.message?:"当前状态无法回放。"
            else -> "系统定位服务未接受本次测试，请检查设备配置。"
        }
        end("error",why)
    }

    private fun releaseWake(){
        wake?.let { if(it.isHeld) it.release() }
        wake=null
    }

    private fun report() {
        val t=Run.plan ?: return
        val example=previewFixes==0 && Run.project.demo && Run.project.settings.mode=="steady" &&
            kotlin.math.abs(t.distance-400)<0.01 && kotlin.math.abs(t.duration-144)<0.01 &&
            kotlin.math.abs(t.pace-360)<0.01 && Projects.stadium().let {
                Run.project.points==it.points && Run.project.area==it.area
            }
        val doc=JSONObject().apply{
            put("version",1); put("report","TrackLab Mobile 控制端"); put("state",Run.state)
            put("sessionId",session);put("startedAtMillis",started)
            put("endedAtMillis",if(finishing)System.currentTimeMillis() else 0L)
            put("exampleMode",example); put("targetMetres",t.distance)
            put("targetSeconds",t.duration);put("targetSecondsPerKm",t.pace)
            put("playedMetres",metres);put("activeSeconds",Run.elapsed)
            put("playedSecondsPerKm",if(metres>0)Run.elapsed*1000.0/metres else JSONObject.NULL)
            put("acknowledgedFixes",count);put("pauseCount",pauses)
            put("previewFixes",previewFixes)
            put("maxSendGapSeconds",longestGap)
            put("warning",t.warning);put("message",Run.message)
            put("androidApi",Build.VERSION.SDK_INT);put("deviceModel",Build.MODEL)
        }
        val file=Run.file(this)
        runCatching {
            val stream=file.startWrite()
            try { stream.write(doc.toString(2).toByteArray()); file.finishWrite(stream) }
            catch(e:Exception){file.failWrite(stream);throw e}
        }.onFailure { Run.message="本地报告写入失败，请检查可用空间。" }
    }

    private fun end(state:String,text:String) {
        if(finishing)return
        finishing=true
        handler.removeCallbacks(tick)
        releaseWake()
        Run.previewUntilMillis=0L
        Run.state=state
        Run.message=text
        if(claimed) {
            val released=removeMock(this)
            if(!released) Run.message+=" 请重新选择 TrackLab Mobile 为模拟位置应用，返回控制端清理后再取消选择。"
            claimed=false
        }
        report()
        Run.plan=null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if(!finishing && Run.active) end("stopped","系统已结束测试。")
        super.onDestroy()
    }

    companion object {
        private const val PREVIEW_MILLIS=120000L
        fun removeMock(c:Context):Boolean {
            val prefs=c.getSharedPreferences("playback",Context.MODE_PRIVATE)
            if(!prefs.getBoolean("ownsProvider",false))return true
            if(!Run.allowed(c))return false
            val ok=try{
                c.getSystemService(LocationManager::class.java)!!.removeTestProvider(LocationManager.GPS_PROVIDER)
                Run.allowed(c)
            } catch(_:IllegalArgumentException){true} catch(_:Exception){false}
            if(ok)prefs.edit().remove("ownsProvider").commit()
            return ok
        }
    }
}
