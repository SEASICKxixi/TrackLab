package dev.tracklab.mobile

import android.app.*
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.text.*
import android.view.*
import android.widget.*
import dev.tracklab.mobile.core.*
import dev.tracklab.mobile.ui.Campus
import dev.tracklab.mobile.ui.CampusMap
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.*

/** Self-contained, north-up WGS84 editor. Only an explicitly saved project leaves this activity. */
@Suppress("DEPRECATION")
class MapActivity:Activity() {
    private val worker=Executors.newSingleThreadExecutor()
    private val d get()=resources.displayMetrics.density
    private val navy=0xff123347.toInt()
    private val teal=0xff007661.toInt()
    private val muted=0xff476475.toInt()
    private val mist=0xffeef4f4.toInt()
    private val mint=0xffdef5ec.toInt()
    private val blue=0xff275ca4.toInt()
    private val white=Color.WHITE
    private fun dp(i:Int)=(d*i+.5f).toInt()
    private fun lp(w:Int=-1,h:Int=-2,weight:Float=0f,gap:Int=0)=LinearLayout.LayoutParams(w,h,weight).apply{leftMargin=dp(gap)}
    private fun line(horizontal:Boolean=true)=LinearLayout(this).apply {
        orientation=if(horizontal)LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if(horizontal) gravity=Gravity.CENTER_VERTICAL
    }
    private fun textView(s:String,size:Int,color:Int=navy,bold:Boolean=false)=TextView(this).apply{
        text=s;textSize=size.toFloat();setTextColor(color)
        gravity=Gravity.CENTER;includeFontPadding=false
        if(bold)typeface=Typeface.DEFAULT_BOLD
    }
    private fun chip(bg:Int)=GradientDrawable().apply{setColor(bg);cornerRadius=dp(10).toFloat()}
    private fun button(s:String,bg:Int=mist,fg:Int=teal,onTap:()->Unit)=textView(s,14,fg,true).apply {
        maxLines=1
        setAutoSizeTextTypeUniformWithConfiguration(10,14,1,android.util.TypedValue.COMPLEX_UNIT_SP)
        background=chip(bg);setPadding(dp(3),0,dp(3),0)
        setOnClickListener{onTap()}
    }
    private fun note(s:String){Toast.makeText(this,s,Toast.LENGTH_SHORT).show()}
    private lateinit var map:CampusMap
    private lateinit var hint:TextView
    private lateinit var measure:TextView
    private lateinit var radiusButton:TextView
    private lateinit var saveButton:TextView
    private val tabs=mutableListOf<TextView>()
    private val campuses=mutableListOf<TextView>()
    private val maps=mutableListOf<Campus>()
    private var campusIndex=0
    private var mode=0 // circle, polyline, boundary
    private var loading=true
    private var saving=false
    private var locationName=""
    private data class Drawing(val center:Pt?=null,val radius:Double=40.0,val nodes:List<Pt> = emptyList(),
        val edge:List<Pt> = emptyList(),val isCircle:Boolean=true)
    private var draft=Drawing()
    private val history=java.util.ArrayDeque<Drawing>()
    private var dragOrigin:Drawing?=null
    private var route=listOf<Pt>()
    private val hasDrawing get()=draft.center!=null||draft.nodes.isNotEmpty()||draft.edge.isNotEmpty()

    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        if(Run.active){finish();return}
        window.setDecorFitsSystemWindows(false)
        val root=line(false)
        root.setBackgroundColor(navy)
        root.setOnApplyWindowInsetsListener{v,w->
            val p=w.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(p.left,p.top,p.right,p.bottom);WindowInsets.CONSUMED
        }
        val head=line()
        head.setPadding(dp(10),0,dp(10),0)
        head.addView(button("‹ 返回",navy,white){onBackPressed()},lp(dp(58),dp(44)))
        head.addView(textView("地图画线",18,white,true),lp(0,dp(52),1f))
        head.addView(button("找地点",0xff215068.toInt(),white){places()},lp(dp(68),dp(36)))
        root.addView(head,lp())
        val top=line()
        top.setBackgroundColor(white);top.setPadding(dp(11),dp(8),dp(11),dp(8))
        listOf("长安校区","友谊校区").forEachIndexed { index,s->
            val item=button(s){if(!loading&&!saving)selectCampus(index)}
            campuses.add(item);top.addView(item,lp(0,dp(39),1f,if(index==0)0 else 6))
        }
        top.addView(button("输坐标"){coordinates()},lp(dp(70),dp(39),0f,6))
        root.addView(top,lp())
        val frame=FrameLayout(this)
        map=CampusMap(this)
        frame.addView(map,FrameLayout.LayoutParams(-1,-1))
        val nav=line(false)
        nav.addView(button("＋",white,navy){map.zoom(1.65f)},lp(dp(40),dp(40)))
        nav.addView(button("−",white,navy){map.zoom(.60f)},lp(dp(40),dp(40)).apply{topMargin=dp(4)})
        nav.addView(button("全览",white,teal){
            if(hasDrawing)map.fit(route+draft.edge) else if(!loading)showCampus()
        },lp(dp(40),dp(40)).apply{topMargin=dp(6)})
        frame.addView(nav,FrameLayout.LayoutParams(-2,-2,Gravity.END or Gravity.CENTER_VERTICAL).apply{rightMargin=dp(9)})
        val credit=textView("© OpenStreetMap contributors · ODbL",10,muted)
        credit.setPadding(dp(5),dp(4),dp(5),dp(4));credit.background=chip(0xecffffff.toInt())
        credit.setOnClickListener {
            val notice=assets.open("maps/NOTICE.txt").bufferedReader().use{it.readText()}
            AlertDialog.Builder(this).setTitle("底图来源与许可").setMessage(notice).setPositiveButton("知道了",null).show()
        }
        frame.addView(credit,FrameLayout.LayoutParams(-2,-2,Gravity.END or Gravity.BOTTOM).apply{rightMargin=dp(6);bottomMargin=dp(5)})
        root.addView(frame,lp(-1,0,1f))
        val tray=line(false)
        tray.setBackgroundColor(white);tray.setPadding(dp(12),dp(10),dp(12),dp(11))
        val modes=line()
        listOf("画圆","手绘闭环","限定区域").forEachIndexed {i,s->
            val item=button(s){chooseMode(i)}
            tabs.add(item);modes.addView(item,lp(0,dp(39),1f,if(i==0)0 else 5))
        }
        tray.addView(modes,lp())
        hint=textView("正在读取两校区离线地图…",12,muted)
        hint.maxLines=2;hint.gravity=Gravity.START or Gravity.CENTER_VERTICAL
        tray.addView(hint,lp(-1,dp(45)))
        val tools=line()
        radiusButton=button("半径 40 m",mint,teal){if(mode==0)radius() else if(mode==1)reverse() else clearEdge()}
        tools.addView(radiusButton,lp(0,dp(38),1.5f))
        tools.addView(button("撤销"){undo()},lp(0,dp(38),1f,6))
        tools.addView(button("重画",mist,muted){
            if(!saving&&hasDrawing)confirm("重画路线与区域？","可用撤销找回上一步。"){commit(Drawing(radius=draft.radius,isCircle=mode!=1))}
        },lp(0,dp(38),1f,6))
        tray.addView(tools,lp())
        val bottom=line()
        measure=textView("请在地图上选点",15,navy,true)
        measure.gravity=Gravity.START or Gravity.CENTER_VERTICAL
        saveButton=button("保存并使用",teal,white){save()}
        bottom.addView(measure,lp(0,dp(50),1f));bottom.addView(saveButton,lp(dp(122),dp(47)))
        tray.addView(bottom,lp().apply{topMargin=dp(9)})
        val sheet=ScrollView(this).apply{addView(tray,FrameLayout.LayoutParams(-1,-2));setBackgroundColor(white)}
        root.addView(sheet,lp())
        root.addOnLayoutChangeListener {v,_,_,_,_,_,_,_,_->
            val maxTray=max(dp(90),((v.height-v.paddingTop-v.paddingBottom-dp(107))*.52f).toInt())
            val size=if(maxTray<dp(218))maxTray else -2
            if(sheet.layoutParams.height!=size)sheet.layoutParams=lp(-1,size)
        }
        setContentView(root)
        map.onPoint={pt->if(!loading&&!saving)append(pt)}
        map.onDrag={idx,pt,done->if(!loading&&!saving)drag(idx,pt,done)}
        render()
        worker.execute {
            val result=runCatching{listOf("changan","youyi").map{Campus.read(applicationContext,it)}}
            runOnUiThread {
                if(!isFinishing&&!isDestroyed) result.onSuccess{items->
                    maps.addAll(items);loading=false
                    val project=Run.project
                    val first=project.points.firstOrNull()
                    val match=if(first==null||project.demo)-1 else maps.indexOfFirst{ Geo.distance(it.origin,first)<3500 }
                    if(match>=0)campusIndex=match
                    showCampus()
                    if(match>=0&&project.points.size in 3..500){
                        confirm("继续编辑当前路线？","编辑会重新闭环、按一圈计算距离并移除原始时间。之前保存的路线保持不变。", "继续编辑","新建路线"){
                            val pts=if(project.points.first()==project.points.last()) project.points.dropLast(1) else project.points
                            draft=Drawing(nodes=pts,edge=project.area,isCircle=false)
                            locationName=project.name;mode=1
                            render();map.fit(pts)
                        }
                    }
                }.onFailure{hint.text="读取地图失败，请检查安装包。"}
            }
        }
    }

    private fun confirm(title:String,message:String,yes:String="确定",no:String="取消",action:()->Unit){
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton(no,null)
            .setPositiveButton(yes){_,_->action()}.show()
    }
    private fun showCampus(){
        val data=maps[campusIndex]
        map.campus=data
        map.focus(data.origin,if(campusIndex==0)3000.0 else 1650.0)
        render()
    }
    private fun selectCampus(i:Int){
        if(campusIndex==i){showCampus();return}
        fun change(){
            history.clear();draft=Drawing();campusIndex=i;mode=0;locationName=""
            showCampus()
        }
        if(hasDrawing)confirm("切换校区？","切换后会清除未保存的路线。","切换"){change()} else change()
    }
    private fun places(){
        if(loading||saving)return
        val data=maps[campusIndex]
        val content=line(false).apply{setPadding(dp(18),0,dp(18),dp(8))}
        val search=EditText(this).apply{hint="搜索操场、道路或建筑";setSingleLine()}
        val list=ListView(this)
        content.addView(search,lp());content.addView(list,lp(-1,dp(310)))
        val dialog=AlertDialog.Builder(this).setTitle(if(campusIndex==0)"长安校区地点" else "友谊校区地点")
            .setView(content).setNegativeButton("关闭",null).create()
        fun filter(q:String){
            val found=data.places.filter{it.label.contains(q,true)}.sortedBy{
                if(it.label.endsWith("操场")||it.label.endsWith("田径场"))0 else 1
            }
            list.adapter=ArrayAdapter(this,android.R.layout.simple_list_item_1,found.map{it.label}.ifEmpty{listOf("没有匹配的离线地点")})
            list.setOnItemClickListener{_,_,i,_->
                if(i<found.size){
                    val f=found[i];locationName=f.label
                    val width=max(f.bounds.width(),f.bounds.height())
                    map.focus(data.point(f),maxOf(230.0,width*1.65))
                    dialog.dismiss()
                    render()
                }
            }
        }
        search.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
            override fun afterTextChanged(s:Editable?){filter(s.toString().trim())}
        })
        filter("");dialog.show()
    }
    private fun input(title:String,initial:String,description:String,numeric:Boolean=false,submit:(String)->Unit){
        val box=line(false).apply{setPadding(dp(21),dp(6),dp(21),0)}
        val field=EditText(this).apply{
            inputType=if(numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else InputType.TYPE_CLASS_TEXT
            setSingleLine();setText(initial);selectAll()
        }
        box.addView(field,lp())
        box.addView(textView(description,13,muted).apply{gravity=Gravity.START},lp())
        val dialog=AlertDialog.Builder(this).setTitle(title).setView(box).setNegativeButton("取消",null)
            .setPositiveButton("确定",null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            try { submit(field.text.toString().trim());dialog.dismiss() }
            catch(e:IllegalArgumentException){field.error=e.message}
        }
    }
    private fun coordinates(){
        if(loading||saving)return
        val pos=draft.center?.takeIf{mode==0}?:map.center
        input("输入坐标",String.format(Locale.ROOT,"%.7f, %.7f",pos.lat,pos.lon),
            "WGS-84，先纬度后经度。会添加一个点，画圆时设为圆心。请勿直接使用高德或百度坐标。"){
            val parts=it.split(Regex("[,，\\s]+"))
            val pt=Pt(parts.firstOrNull()?.toDoubleOrNull()?:Double.NaN,parts.getOrNull(1)?.toDoubleOrNull()?:Double.NaN)
            require(parts.size==2&&Geo.valid(pt)&&abs(pt.lat)<85){"请输入有效纬度和经度。"}
            val match=maps.indexOfFirst{base->Geo.distance(base.origin,pt)<3000}
            require(match<0||campusIndex==match||!hasDrawing){"请先切换到对应校区，避免跨校区连线。"}
            if(match>=0 && match!=campusIndex){campusIndex=match;locationName="";map.campus=maps[match]}
            append(pt); map.focus(pt,if(mode==0)max(180.0,draft.radius*3.0) else 300.0)
        }
    }
    private fun radius(){
        if(loading||saving)return
        input("圆的半径（米）",""+draft.radius,"可填 5 到 3000 米。圆周约等于半径的 6.28 倍。",true){
            val r=it.toDoubleOrNull()?:Double.NaN
            require(r in 5.0..3000.0){"半径应在 5 至 3000 米之间。"}
            draft.center?.let{pt->MapGeometry.circle(pt,r)}
            commit(draft.copy(radius=r))
            draft.center?.let{map.fit(route)}
        }
    }
    private fun chooseMode(i:Int){
        if(i==mode||saving||loading)return
        if(i==2){mode=i;render();return}
        val wantCircle=i==0
        fun change(){
            mode=i
            if(wantCircle!=draft.isCircle)commit(draft.copy(nodes=emptyList(),center=null,isCircle=wantCircle))
            else render()
        }
        if(draft.isCircle!=wantCircle && route.isNotEmpty()) confirm("切换画法？","保留区域，清除当前路线。可撤销。","切换"){change()} else change()
    }
    private fun append(pt:Pt){
        if(!Geo.valid(pt))return
        when(mode){
            0->{if(runCatching{MapGeometry.circle(pt,draft.radius)}.isSuccess)commit(draft.copy(center=pt))else note("圆周超出地图范围")}
            1->if(draft.nodes.size<500)commit(draft.copy(nodes=draft.nodes+pt))else note("手绘最多 500 个点")
            2->if(draft.edge.size<500)commit(draft.copy(edge=draft.edge+pt))else note("边界最多 500 个点")
        }
    }
    private fun drag(i:Int,p:Pt,done:Boolean){
        if(!Geo.valid(p))return
        if(dragOrigin==null)dragOrigin=draft
        val changed=when(mode){
            0->draft.copy(center=p)
            1->draft.copy(nodes=draft.nodes.toMutableList().apply{set(i,p)})
            else->draft.copy(edge=draft.edge.toMutableList().apply{set(i,p)})
        }
        if(done){remember(requireNotNull(dragOrigin));dragOrigin=null}
        draft=changed;render()
    }
    private fun remember(previous:Drawing){
        if(history.size>=50)history.removeFirst()
        history.addLast(previous)
    }
    private fun commit(next:Drawing){
        remember(draft);dragOrigin=null;draft=next;render()
    }
    private fun undo(){
        if(saving)return
        if(history.isEmpty()){note("暂无可撤销的操作");return}
        draft=history.removeLast()
        if(mode!=2)mode=if(draft.isCircle)0 else 1
        render()
    }
    private fun reverse(){
        val p=draft.nodes
        if(p.size<3){note("至少标出 3 个点后可反向");return}
        commit(draft.copy(nodes=listOf(p.first())+p.drop(1).reversed()))
    }
    private fun clearEdge(){
        if(draft.edge.isEmpty())note("未手绘边界，保存时自动外扩 20 米")
        else commit(draft.copy(edge=emptyList()))
    }
    private fun render(){
        for((i,t) in tabs.withIndex()){
            t.background=chip(if(i==mode)if(i==2)blue else teal else mist)
            t.setTextColor(if(i==mode)white else muted)
        }
        for((i,t) in campuses.withIndex()){
            t.background=chip(if(i==campusIndex)mint else mist);t.setTextColor(if(i==campusIndex)teal else muted)
        }
        route=if(!draft.isCircle)draft.nodes else draft.center?.let{p->
            runCatching{MapGeometry.circle(p,draft.radius)}.getOrNull()
        }?:emptyList()
        map.route=route;map.area=draft.edge
        map.circle=draft.center
        map.editingArea=mode==2
        map.handles=when(mode){0->listOfNotNull(draft.center);1->draft.nodes;else->draft.edge}
        map.invalidate()
        if(!loading)hint.text=when(mode){
            0->if(draft.center==null)"点地图选圆心，可先点「找地点」定位操场。双指缩放。" else "拖动圆心或点地图重新选点。起点在正北，顺时针。"
            1->"沿路线点选至少 3 处，自动连回起点。拖动圆点可调整。"
            else->"按顺序点击区域边界，蓝色虚线闭合。留空会在路线外扩 20 米。"
        }
        val length=if(route.size<3)0.0 else route.indices.sumOf{Geo.distance(route[it],route[(it+1)%route.size])}
        val edge=draft.edge.size
        measure.text=if(length>0)String.format(Locale.ROOT,"单圈 %.1f 米",length) else if(mode==2)"区域 $edge 个点" else if(mode==1)"路线 "+route.size+" 个点" else "请选择圆心"
        radiusButton.text=when(mode){
            0->"半径 "+draft.radius.toString().removeSuffix(".0")+" 米"
            1->"反向"
            else->"清除边界"
        }
        saveButton.isEnabled=length>0 && !saving && !loading
        saveButton.alpha=if(saveButton.isEnabled)1f else .45f
    }
    private fun save(){
        if(saving||loading)return
        val name=locationName.ifEmpty{if(campusIndex==0)"长安校区环线" else "友谊校区环线"}
        val settings=Run.project.settings
        val project=runCatching{MapGeometry.project(name,route,draft.edge,settings)}.getOrElse{
            AlertDialog.Builder(this).setTitle("请调整地图路线").setMessage(it.message).setPositiveButton("返回修改",null).show();return
        }
        input("保存地图路线",name,"仅保存在本机。按单圈距离计算，回到首页后可改总距离、配速或时长。"){
            require(it.isNotEmpty()&&it.length<=48){"名称请填写 1 至 48 个字符"}
            saving=true;render()
            val chosen=project.copy(name=it)
            worker.execute{
                val result=runCatching{Timeline(chosen);RouteLibrary(File(filesDir,"routes")).save(chosen)}
                runOnUiThread{
                    if(!isFinishing&&!isDestroyed){
                        saving=false
                        result.onSuccess{file->setResult(RESULT_OK,Intent().putExtra("routeFile",file.name));finish()}
                            .onFailure{error->note(error.message?:"保存失败");render()}
                    }
                }
            }
        }
    }
    override fun onBackPressed(){
        if(saving)return
        if(hasDrawing)confirm("放弃未保存的修改？","已保存到路线库的项目会保留。","放弃","继续编辑"){finish()} else finish()
    }
    override fun onDestroy(){worker.shutdownNow();super.onDestroy()}
}
