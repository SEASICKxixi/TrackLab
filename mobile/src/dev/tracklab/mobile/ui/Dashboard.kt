package dev.tracklab.mobile.ui

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.*
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import dev.tracklab.mobile.core.*
import dev.tracklab.mobile.Run
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.roundToLong

private const val W = ViewGroup.LayoutParams.MATCH_PARENT
private const val H = ViewGroup.LayoutParams.WRAP_CONTENT
private val navy = 0xff123347.toInt()
private val slate = 0xff506877.toInt()
private val teal = 0xff007662.toInt()
private val gray = 0xffeef3f5.toInt()
private val mint = 0xffe3f6ef.toInt()
private val edge = 0xffd6e3e8.toInt()
private val paper = Color.WHITE
private val amber = 0xffa2411b.toInt()
private val pairNames = linkedMapOf("paceDistance" to "距离 + 配速","paceTime" to "配速 + 时长","distanceTime" to "距离 + 时长")
private val modes = linkedMapOf("steady" to "匀速","segments" to "分段变速","original" to "文件原速")

private fun clock(seconds:Double):String {
    if (seconds<=0 || !seconds.isFinite()) return "0:00"
    val n=seconds.roundToLong()
    return if(n<3600) String.format(Locale.ROOT,"%d:%02d",n/60,n%60)
    else String.format(Locale.ROOT,"%d:%02d:%02d",n/3600,n/60%60,n%60)
}

private fun number(v:Double):String = if(!v.isFinite()) "—" else
    String.format(Locale.ROOT,"%.2f",v).trimEnd('0').trimEnd('.')

private fun parseClock(input:String):Double {
    val text=input.trim().replace('：',':')
    if (':' !in text) return (text.toDoubleOrNull() ?: 0.0)*60
    if(!text.matches(Regex("[0-9]+(:[0-5]?[0-9]){1,2}"))) return 0.0
    return text.split(':').fold(0.0) { n,part -> n*60+part.toDouble() }
}

private fun Context.dp(value:Int) = (value*resources.displayMetrics.density+.5f).toInt()

/** Pure view layer. File picking, permissions and playback are owned by the host. */
class Dashboard(context:Context, private val action:(String)->Unit) : FrameLayout(context) {
    private fun dp(n:Int)=context.dp(n)
    private fun lp(w:Int=W,h:Int=H,weight:Float=0f,left:Int=0,top:Int=0) =
        LinearLayout.LayoutParams(w,h,weight).apply { leftMargin=dp(left); topMargin=dp(top) }
    private fun shape(bg:Int,radius:Int=10,border:Int?=null) = GradientDrawable().apply {
        setColor(bg)
        cornerRadius=dp(radius).toFloat()
        if (border!=null) setStroke(dp(1),border)
    }
    private fun line(horizontal:Boolean=false) = LinearLayout(context).apply {
        orientation=if(horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if(horizontal) gravity=Gravity.CENTER_VERTICAL
    }
    private fun label(value:String,size:Int=14,color:Int=navy,bold:Boolean=false) = TextView(context).apply {
        text=value
        textSize=size.toFloat()
        setTextColor(color)
        includeFontPadding=false
        if (bold) typeface=Typeface.DEFAULT_BOLD
        gravity=Gravity.CENTER_VERTICAL
    }
    private fun TextView.style(bg:Int,fg:Int,radius:Int=10,border:Int?=null) {
        background=RippleDrawable(ColorStateList.valueOf(0x26008773),shape(bg,radius,border),null)
        setTextColor(fg)
    }
    private fun button(value:String,bg:Int=mint,fg:Int=teal,size:Int=14,onTap:()->Unit) =
        label(value,size,fg,true).apply {
            gravity=Gravity.CENTER
            style(bg,fg)
            minHeight=dp(40)
            isFocusable=true
            isSingleLine=true
            setAutoSizeTextTypeUniformWithConfiguration(10,size,1,android.util.TypedValue.COMPLEX_UNIT_SP)
            setOnClickListener { onTap() }
        }
    private fun TextView.clip() { isSingleLine=true; ellipsize=TextUtils.TruncateAt.END }
    private fun View.enabledLook(enabled:Boolean) { isEnabled=enabled; alpha=if(enabled) 1f else .43f }
    private fun speak(event:String) {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(windowToken,0)
        action(event)
    }

    private val scroll=ScrollView(context)
    private val body=line()
    private val diagram=TrackDiagram(context)
    private val title=label("",17,navy,true).apply { clip() }
    private val areaInfo=label("",12,slate)
    private val mapType=label("",12,slate)
    private val importButton=button("导入项目",mint,teal,13){ speak("import") }
    private val draw=button("地图画线",teal,paper,14){speak("map")}
    private val routes=button("路线库",mint,teal,14){speak("routes")}
    private val preview=button("预览起点 · 先发送静止位置",mint,teal,14){speak("preview")}
    private val reset=button("恢复示例",Color.TRANSPARENT,teal,13){ speak("demo") }
    private val statePill=label("",12,Color.WHITE,true)
    private val headerAction=button("使用指南",Color.TRANSPARENT,0xffe1f0f5.toInt(),13) {
        speak(if(state in lockedStates) "pip" else "help")
    }
    private val report=button("导出报告",gray,slate){ speak("report") }
    private val modeButtons=linkedMapOf<String,TextView>()
    private val pair=button("",Color.TRANSPARENT,teal,13){ choosePair() }
    private val fields=line()
    private val explanation=label("",12,slate)
    private val validation=label("",13,teal,true)
    private val live=label("",13,slate)
    private val trackProgress=ProgressBar(context,null,android.R.attr.progressBarStyleHorizontal)
    private val secondary=button("打开观察器",mint,teal) { speak(if(state in lockedStates) "stop" else "observer") }
    private val primary=button("准备回放",teal,paper,16) {
        speak(when(state) {
            "ready","preview"->"start"
            "running"->"pause"
            "paused"->"resume"
            else->"prepare"
        })
    }
    private val observer=button("打开观察器",mint,teal) { speak("observer") }
    private val editors=mutableListOf<View>()
    private var computed:TextView?=null
    private var model=Projects.stadium()
    private var draft=model.settings
    private var page=0
    private var planned:Timeline?=null
    private var state="idle"
    private val lockedStates=setOf("ready","preview","running","paused")
    private var elapsed=0.0
    private var message=""
    private var available=false
    private var generation=0
    private var worker=Executors.newSingleThreadExecutor()
    private var pending:Future<*>?=null
    private val validate=Runnable { startValidation() }

    init {
        setBackgroundColor(0xfff2f6f7.toInt())
        val root=line()
        addView(root,FrameLayout.LayoutParams(W,W))
        val header=line(true).apply {
            setBackgroundColor(navy)
            setPadding(dp(15),0,dp(10),0)
        }
        header.addView(object:View(context) {
            private val p=Paint(Paint.ANTI_ALIAS_FLAG)
            private val path=Path().apply {
                moveTo(7f,24f);lineTo(23f,24f);cubicTo(29f,24f,29f,15f,23f,15f)
                lineTo(9f,15f);cubicTo(3f,15f,3f,6f,9f,6f); lineTo(23f,6f)
            }
            override fun onDraw(canvas:Canvas) {
                canvas.scale(width/30f,height/30f)
                p.color=0xff64dfc0.toInt()
                p.style=Paint.Style.STROKE;p.strokeWidth=3.5f
                canvas.drawPath(path,p)
                p.style=Paint.Style.FILL;p.color=Color.WHITE
                canvas.drawCircle(7f,24f,3.4f,p)
                canvas.drawCircle(23f,6f,3.4f,p)
            }
        },lp(dp(29),dp(29)))
        header.addView(label("TrackLab",20,paper,true),lp(0,H,1f,left=8))
        statePill.gravity=Gravity.CENTER
        header.addView(statePill,lp(dp(70),dp(29)))
        header.addView(headerAction,lp(dp(70),dp(44),left=5))
        root.addView(header,lp(W,dp(54)))
        root.addView(scroll,lp(W,0,1f))
        scroll.addView(body,FrameLayout.LayoutParams(W,H))
        body.setPadding(dp(12),dp(12),dp(12),dp(14))
        val map=card()
        val head=line(true)
        head.addView(title,lp(0,H,1f))
        head.addView(importButton,lp(dp(82),dp(38),left=4))
        map.addView(head,lp())
        val shortSide=minOf(resources.configuration.screenWidthDp,resources.configuration.screenHeightDp)
        map.addView(diagram,lp(W,dp((shortSide*0.45f).toInt().coerceIn(148,233)),top=8))
        val caption=line(true)
        mapType.clip()
        caption.addView(mapType,lp(0,H,1f))
        caption.addView(areaInfo,lp(H,H,left=4))
        map.addView(caption,lp(top=9))
        val edits=line(true)
        edits.addView(draw,lp(0,dp(42),1.4f))
        edits.addView(routes,lp(0,dp(42),1f,left=7))
        map.addView(edits,lp(top=9))
        body.addView(map,lp())
        val settings=card()
        val bar=line(true)
        bar.addView(label("运动参数",16,navy,true),lp(0,H,1f))
        bar.addView(pair,lp(dp(120),dp(37)))
        bar.addView(reset,lp(dp(66),dp(37)))
        settings.addView(bar,lp())
        val modeRow=line(true).apply {
            background=shape(gray,10)
            setPadding(dp(3),dp(3),dp(3),dp(3))
        }
        for ((key,name) in modes) {
            val tab=button(name,gray,slate,14) {
                if (draft.mode!=key) {
                    draft=draft.copy(mode=key)
                    rebuild()
                }
            }
            modeButtons[key]=tab
            modeRow.addView(tab,lp(0,dp(37),1f))
        }
        settings.addView(modeRow,lp(top=5))
        settings.addView(fields,lp(top=12))
        settings.addView(explanation,lp(top=8))
        validation.setPadding(dp(11),dp(9),dp(11),dp(9))
        settings.addView(validation,lp(top=10))
        body.addView(settings,lp(top=12))
        body.addView(report,lp(W,dp(44),top=9))
        val bottom=line()
        bottom.setBackgroundColor(paper)
        bottom.setPadding(dp(14),dp(8),dp(14),dp(10))
        bottom.elevation=dp(5).toFloat()
        trackProgress.max=10000
        trackProgress.progressTintList=ColorStateList.valueOf(teal)
        trackProgress.progressBackgroundTintList=ColorStateList.valueOf(edge)
        bottom.addView(trackProgress,lp(W,dp(6)))
        live.maxLines=3
        live.ellipsize=TextUtils.TruncateAt.END
        bottom.addView(live,lp(top=3))
        bottom.addView(preview,lp(W,dp(38),top=5))
        val controls=line(true)
        controls.addView(secondary,lp(0,dp(48),.41f))
        controls.addView(observer,lp(0,dp(48),.54f,left=8))
        controls.addView(primary,lp(0,dp(48),.59f,left=10))
        bottom.addView(controls,lp(top=8))
        root.addView(bottom,lp())
        load(model)
    }

    private fun card()=line().apply {
        background=shape(paper,16,edge)
        setPadding(dp(13),dp(10),dp(13),dp(13))
    }

    fun load(project:Project) {
        model=project
        draft=project.settings
        page=0
        title.text=project.name
        mapType.text=if(project.demo) "示例场地 · 虚构跑道" else "项目路线 · WGS-84"
        diagram.contentDescription=project.name+"，蓝色虚线为边界，绿色为路线"
        diagram.bind(project)
        scroll.scrollTo(0,0)
        rebuild()
    }

    /** Numeric values survive focus changes without rounding imported fractional seconds. */
    fun current():Project = model.copy(settings=draft)
    fun validatedTimeline():Timeline? = planned

    fun update(state:String,elapsed:Double,message:String,reportAvailable:Boolean) {
        val changed=this.state!=state || this.available!=reportAvailable
        this.state=state
        this.elapsed=elapsed
        this.message=message
        this.available=reportAvailable
        if(changed) refresh()
        progress()
    }

    private fun refresh() {
        val unlocked=state !in lockedStates
        headerAction.text=if(unlocked) "使用指南" else "小窗"
        for(v in editors) v.enabledLook(unlocked)
        for(v in modeButtons.values) v.enabledLook(unlocked)
        importButton.enabledLook(unlocked)
        draw.enabledLook(unlocked)
        routes.enabledLook(unlocked)
        preview.visibility=if(state=="ready") VISIBLE else GONE
        reset.enabledLook(unlocked)
        pair.enabledLook(unlocked)
        report.enabledLook(available)
        observer.visibility=if(state=="ready"||state=="preview") VISIBLE else GONE
        secondary.text=if(unlocked) "打开观察器" else "停止"
        secondary.style(if(unlocked) mint else 0xfffdf0eb.toInt(),if(unlocked) teal else amber)
        primary.text=when(state) {
            "running" -> "暂停"
            "paused" -> "继续"
            "ready","preview" -> "开始回放"
            else -> "准备回放"
        }
        primary.enabledLook(!unlocked || planned!=null)
        statePill.text=when(state) {
            "running"->"回放中"
            "ready"->"已准备"
            "preview"->"起点预览"
            "paused"->"已暂停"
            "stopped"->"已停止"
            "completed"->"已完成"
            "error"->"需检查"
            else->"待准备"
        }
        statePill.background=shape(when(state) {
            "error"->0xff954521.toInt()
            in lockedStates->0xff096c62.toInt()
            else->0xff2a495b.toInt()
        },15)
    }

    private fun progress() {
        val plan=planned
        val active=state in lockedStates
        val measured=state=="running" || state=="paused"
        val sample=if(plan!=null && measured) plan.at(elapsed) else null
        trackProgress.visibility=if(active) VISIBLE else GONE
        trackProgress.progress=if(plan!=null) (elapsed/plan.duration*10000).toInt().coerceIn(0,10000) else 0
        diagram.move(sample?.position)
        val caption=when {
            state=="ready"->"未发点。观察器就绪后点「小窗」，从通知开始。"
            state=="preview"->"起点预览 · 剩余 "+Run.previewSecondsLeft+" 秒，点「开始回放」移动"
            state=="paused" && message.isNotBlank()->message
            plan!=null && sample!=null -> "已回放 "+number(sample.distance)+" 米  ·  "+clock(elapsed)+" / "+clock(plan.duration)
            message.isNotBlank()->message
            else->"准备后，可从通知栏手动开始"
        }
        live.text=caption
        live.setTextColor(if(state=="error") amber else slate)
    }

    private fun choosePair() {
        val choices=pairNames.keys.toList()
        AlertDialog.Builder(context).setTitle("固定两项，自动计算另一项")
            .setSingleChoiceItems(pairNames.values.toTypedArray(),choices.indexOf(draft.pair)) { dialog,index ->
                dialog.dismiss()
                draft=draft.copy(pair=choices[index])
                rebuild()
            }.setNegativeButton("取消",null).show()
    }

    private fun input(initial:String,description:String,numeric:Boolean,edit:(Double)->Unit):EditText {
        val field=EditText(context)
        field.apply {
            background=shape(0xfffafcfd.toInt(),9,edge)
            gravity=Gravity.CENTER
            setPadding(dp(3),0,dp(3),0)
            setSingleLine()
            setSelectAllOnFocus(true)
            setTextColor(navy)
            textSize=17f
            typeface=Typeface.DEFAULT_BOLD
            inputType=if(numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions=EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filters=arrayOf(InputFilter.LengthFilter(14))
            setText(initial)
            contentDescription=description
            addTextChangedListener(object:TextWatcher {
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
                override fun afterTextChanged(s:Editable?) {
                    val raw=s.toString().trim()
                    val n=if(numeric) raw.toDoubleOrNull() ?: 0.0 else parseClock(raw)
                    edit(if(n.isFinite() && n>0) n else 0.0)
                    changed()
                }
            })
        }
        editors.add(field)
        return field
    }

    private fun rebuild() {
        fields.removeAllViews()
        computed=null
        editors.clear()
        pair.visibility=if(draft.mode=="steady") VISIBLE else GONE
        pair.text=(pairNames[draft.pair] ?: "选择目标")+" ▾"
        for ((key,tab) in modeButtons) {
            val chosen=draft.mode==key
            tab.isSelected=chosen
            tab.style(if(chosen) paper else gray,if(chosen) teal else slate,8)
        }
        when(draft.mode) {
            "steady" -> fixedFields(false)
            "segments" -> segments()
            "original" -> fixedFields(true)
        }
        changed(true)
    }

    private fun fixedFields(original:Boolean) {
        val row=line(true)
        val captions=listOf("距离 / 米","配速 / 公里","时长")
        val values=listOf(number(draft.distance),clock(draft.pace),clock(draft.duration))
        val derived=when(draft.pair) {
            "paceTime"->0
            "distanceTime"->1
            else->2
        }
        for(i in 0..2) {
            val auto=i==derived || original
            val box=line()
            box.addView(label(captions[i]+(if(!original && auto) " · 自动" else ""),12,if(auto) teal else slate),lp())
            val field=if(auto) {
                label("—",17,teal,true).apply {
                    gravity=Gravity.CENTER
                    background=shape(mint,9)
                    setAutoSizeTextTypeUniformWithConfiguration(10,17,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                    if(!original) computed=this
                }
            } else input(values[i],captions[i],i==0) { n ->
                draft=when(i) {
                    0 -> draft.copy(distance=n)
                    1 -> draft.copy(pace=n)
                    else -> draft.copy(duration=n)
                }
            }
            box.addView(field,lp(W,dp(44),top=5))
            row.addView(box,lp(0,H,1f,left=if(i==0) 0 else 6))
        }
        fields.addView(row,lp())
        explanation.text=if(original) "沿用项目时间戳和停顿，不重新计算节奏。" else "配速 3:00–12:00 / 公里，时间可填分:秒或分钟。"
    }

    private fun segmentButton(text:String,op:()->Unit):TextView =
        button(text,gray,slate,13,op).also { editors.add(it) }

    private fun segments() {
        val legs=draft.segments
        val pages=((legs.size+7)/8).coerceAtLeast(1)
        page=page.coerceIn(0,pages-1)
        val labels=line(true)
        labels.addView(label("段",12,slate),lp(dp(34)))
        labels.addView(label("距离 / 米",12,slate),lp(0,H,1f,left=4))
        labels.addView(label("配速 / 公里",12,slate),lp(0,H,1f,left=6))
        labels.addView(label("删除",12,slate),lp(dp(38),H,left=6))
        fields.addView(labels,lp())
        for (i in page*8 until minOf(legs.size,page*8+8)) {
            val row=line(true)
            row.addView(label((i+1).toString(),12,slate),lp(dp(34)))
            val d=input(number(legs[i].distance),"第 "+(i+1)+" 段距离",true) {
                val list=draft.segments.toMutableList()
                list[i]=list[i].copy(distance=it)
                draft=draft.copy(segments=list)
            }
            val p=input(clock(legs[i].pace),"第 "+(i+1)+" 段配速",false) {
                val list=draft.segments.toMutableList()
                list[i]=list[i].copy(pace=it)
                draft=draft.copy(segments=list)
            }
            row.addView(d,lp(0,dp(43),1f,left=4))
            row.addView(p,lp(0,dp(43),1f,left=6))
            val remove=segmentButton("×") {
                val list=draft.segments.toMutableList()
                list.removeAt(i)
                draft=draft.copy(segments=list)
                rebuild()
            }
            remove.contentDescription="删除第 "+(i+1)+" 段"
            row.addView(remove,lp(dp(38),dp(42),left=6))
            fields.addView(row,lp(top=6))
        }
        val nav=line(true)
        if(page>0) nav.addView(segmentButton("上一页"){ page--;rebuild() },lp(0,H,1f))
        if(page<pages-1) nav.addView(segmentButton("下一页"){page++;rebuild()},lp(0,H,1f,left=6))
        nav.addView(segmentButton("＋ 添加分段"){
            draft=draft.copy(segments=draft.segments+Leg(200.0,360.0))
            page=draft.segments.lastIndex/8
            rebuild()
        },lp(0,H,1.5f,left=if(pages>1) 6 else 0))
        fields.addView(nav,lp(top=8))
        explanation.text="每段 3:00–12:00 / 公里。全程目标自动采用分段合计。"
    }

    private fun changed(immediate:Boolean=false) {
        if(draft.mode=="steady") {
            val values=runCatching { draft.resolved() }.getOrNull()
            if(values!=null) draft=values
            computed?.text=when {
                values==null->"—"
                draft.pair=="paceTime"->number(draft.distance)
                draft.pair=="distanceTime"->clock(draft.pace)
                else->clock(draft.duration)
            }
        } else if (draft.mode=="segments") {
            val distance=draft.segments.sumOf{it.distance}
            val duration=draft.segments.sumOf{it.pace*it.distance/1000}
            draft=draft.copy(distance=distance,duration=duration,pace=if(distance>0) duration*1000/distance else 0.0)
        }
        generation++
        planned=null
        refresh()
        pending?.cancel(true)
        removeCallbacks(validate)
        validation.text="正在检查路线和参数…"
        validation.setTextColor(slate)
        validation.background=shape(gray,9)
        areaInfo.text=""
        postDelayed(validate,if(immediate) 0L else 190L)
    }

    // Geometry validation can be expensive on imported projects. Never block a UI frame.
    private fun startValidation() {
        val revision=generation
        val project=current()
        if(worker.isShutdown) worker=Executors.newSingleThreadExecutor()
        pending=worker.submit {
            val result=runCatching { Timeline(project) }
            post {
                if(revision!=generation) return@post
                planned=result.getOrNull()
                val plan=planned
                val alert=plan==null || plan.warning.isNotEmpty()
                if(plan!=null && draft.mode=="original") {
                    val data=listOf(number(plan.distance),clock(plan.pace),clock(plan.duration))
                    val row=fields.getChildAt(0) as LinearLayout
                    for(i in data.indices) {
                        val box=row.getChildAt(i) as LinearLayout
                        (box.getChildAt(1) as TextView).text=data[i]
                    }
                }
                validation.text=when {
                    plan==null -> result.exceptionOrNull()?.message ?: "请检查项目文件及参数"
                    plan.warning.isNotEmpty() -> plan.warning
                    else -> "✓ 全程在区域内  ·  "+number(plan.distance)+" 米  ·  "+clock(plan.duration)
                }
                validation.setTextColor(if(alert) amber else teal)
                validation.background=shape(if(alert) 0xfffff1e8.toInt() else mint,9)
                areaInfo.text=if(plan==null) "" else (if(plan.closed) "单圈 " else "全长 ")+number(plan.length)+" 米"
                refresh()
                progress()
            }
        }
    }

    override fun onDetachedFromWindow() {
        generation++
        pending?.cancel(true)
        removeCallbacks(validate)
        worker.shutdownNow()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if(worker.isShutdown) changed(true)
    }
}
