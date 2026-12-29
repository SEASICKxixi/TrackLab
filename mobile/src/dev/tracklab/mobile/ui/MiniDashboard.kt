package dev.tracklab.mobile.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import dev.tracklab.mobile.Run
import dev.tracklab.mobile.core.Project
import dev.tracklab.mobile.core.Timeline
import java.util.Locale
import kotlin.math.roundToLong

/** Compact picture-in-picture view. The service owns the playback clock. */
class MiniDashboard(context:Context) : LinearLayout(context) {
    private val diagram=TrackDiagram(context)
    private val status=metric(Gravity.START,14)
    private val timer=metric(Gravity.CENTER,17)
    private val metres=metric(Gravity.END,15)
    private var project:Project?=null
    private var lastPlan:Timeline?=null

    private fun metric(alignment:Int,size:Int)=TextView(context).apply {
        gravity=Gravity.CENTER_VERTICAL or alignment
        maxLines=1
        includeFontPadding=false
        setTextColor(Color.WHITE)
        typeface=Typeface.DEFAULT_BOLD
        setAutoSizeTextTypeUniformWithConfiguration(8,size,1,TypedValue.COMPLEX_UNIT_DIP)
    }

    init {
        orientation=VERTICAL
        setBackgroundColor(0xff123347.toInt())
        val inset=(6*resources.displayMetrics.density).roundToLong().toInt()
        setPadding(inset,0,inset,inset)
        val row=LinearLayout(context).apply {
            orientation=HORIZONTAL
            setPadding(inset,0,inset,0)
        }
        row.addView(status,LayoutParams(0,LayoutParams.MATCH_PARENT,.38f))
        row.addView(timer,LayoutParams(0,LayoutParams.MATCH_PARENT,.29f))
        row.addView(metres,LayoutParams(0,LayoutParams.MATCH_PARENT,.33f))
        addView(row,LayoutParams(LayoutParams.MATCH_PARENT,0,.25f))
        addView(diagram,LayoutParams(LayoutParams.MATCH_PARENT,0,.75f))
        render("idle",null,0.0)
    }

    fun bind(project:Project) {
        if(this.project===project) return
        this.project=project
        lastPlan=null
        diagram.bind(project)
        diagram.contentDescription=project.name
    }

    fun render(state:String,plan:Timeline?,elapsed:Double) {
        // Retain the final sample after the service releases its timeline.
        if(plan!=null || state=="idle" || state=="ready") lastPlan=plan
        val timeline=lastPlan
        val waiting=state=="idle" || state=="ready"
        val preview=state=="preview"
        val seconds=if(waiting || preview || !elapsed.isFinite()) 0.0 else elapsed.coerceAtLeast(0.0)
        val sample=if(waiting) null else timeline?.at(seconds)
        status.text=when(state) {
            "ready"->"从通知开始"
            "preview"->"起点预览"
            "running"->"回放中"
            "paused"->"已暂停"
            "stopped"->"已停止"
            "completed"->"已完成"
            "error"->"需检查"
            else->"待准备"
        }
        status.setTextColor(when(state) {
            "preview","paused","error"->0xffffbe8e.toInt()
            else->0xff74e3c5.toInt()
        })
        val t=if(preview) Run.previewSecondsLeft else seconds.roundToLong()
        timer.text=String.format(Locale.ROOT,"%d:%02d",t/60,t%60)
        metres.text=when {
            preview->"倒计时"
            waiting || seconds==0.0->"0 米"
            sample==null->"— 米"
            else->sample.distance.roundToLong().toString()+" 米"
        }
        diagram.move(sample?.position)
    }
}
