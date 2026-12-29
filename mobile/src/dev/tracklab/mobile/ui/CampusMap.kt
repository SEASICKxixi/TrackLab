package dev.tracklab.mobile.ui

import android.content.Context
import android.graphics.*
import android.view.*
import dev.tracklab.mobile.core.*
import org.json.JSONObject
import kotlin.math.*

internal class Campus(val name:String,val origin:Pt,val features:List<Feature>) {
    // Paths are cached in local metres with positive Y towards south.
    class Feature(val kind:String,val label:String,val path:Path,val bounds:RectF)
    fun point(item:Feature)=MapGeometry.offset(origin,item.bounds.centerX().toDouble(),-item.bounds.centerY().toDouble())
    val places=features.filter{it.label.isNotBlank()}.sortedBy{if(it.kind in listOf("sport","track")) 0 else 1}.distinctBy{it.label}
    companion object {
        fun read(context:Context,id:String):Campus {
            val doc=JSONObject(context.assets.open("maps/$id.json").bufferedReader().use{it.readText()})
            val center=Pt(doc.getDouble("lat"),doc.getDouble("lon"))
            val features=doc.getJSONArray("features")
            val order=listOf("area","boundary","green","water","sport","building","road","path","track")
            val result=ArrayList<Feature>()
            for(i in 0 until features.length()){
                val f=features.getJSONObject(i)
                val kind=f.getString("kind")
                val points=f.getJSONArray("points")
                if(points.length()<1)continue
                val path=Path()
                val box=RectF()
                for(j in 0 until points.length()){
                    val pair=points.getJSONArray(j)
                    val pt=Pt(pair.getDouble(1),pair.getDouble(0))
                    val x=MapGeometry.east(center,pt).toFloat()
                    val y=-MapGeometry.north(center,pt).toFloat()
                    if(j==0){path.moveTo(x,y);box.set(x,y,x,y)}
                    else{path.lineTo(x,y);box.left=min(box.left,x);box.right=max(box.right,x);box.top=min(box.top,y);box.bottom=max(box.bottom,y)}
                }
                if(kind in listOf("building","water","green","sport","area","boundary")) path.close()
                result.add(Feature(kind,f.optString("name",""),path,box))
            }
            return Campus(doc.getString("name"),center,result.sortedBy{order.indexOf(it.kind)})
        }
    }
}

internal class CampusMap(context:Context):View(context) {
    private val d=resources.displayMetrics.density
    private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply{strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND}
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG).apply{textAlign=Paint.Align.CENTER}
    private val grid=0xffdfe6e4.toInt()
    private val teal=0xff007761.toInt()
    private val blue=0xff356db8.toInt()
    private val navy=0xff123347.toInt()
    var campus:Campus?=null
    var center=Pt(34.0298,108.7601)
        private set
    private var scale=1f
    private var initialWidth=1600.0
    private var positioned=false
    var route=listOf<Pt>()
    var area=listOf<Pt>()
    var circle:Pt?=null
    var handles=listOf<Pt>()
    var editingArea=false
    var onPoint:(Pt)->Unit={}
    var onDrag:(Int,Pt,Boolean)->Unit={_,_,_->}
    private val x0 get()=width/2f
    private val y0 get()=height/2f
    private fun px(p:Pt)=x0+MapGeometry.east(center,p).toFloat()*scale
    private fun py(p:Pt)=y0-MapGeometry.north(center,p).toFloat()*scale
    private fun at(x:Float,y:Float)=MapGeometry.offset(center,((x-x0)/scale).toDouble(),((y0-y)/scale).toDouble())
    private fun move(p:Pt){if(Geo.valid(p)&&abs(p.lat)<85){center=p;invalidate()}}
    fun focus(p:Pt,widthMetres:Double){
        initialWidth=widthMetres.coerceIn(25.0,30000.0)
        if(width>0) {scale=(width/initialWidth).toFloat();positioned=true}
        move(p)
    }
    fun fit(points:List<Pt>){
        if(points.isEmpty())return
        val lat=points.minOf{it.lat};val lon=points.minOf{it.lon}
        val mid=Pt((lat+points.maxOf{it.lat})/2,(lon+points.maxOf{it.lon})/2)
        val corner=Pt(lat,lon)
        val ratio=if(height==0)1.0 else width.toDouble()/height
        focus(mid,max(80.0,2.6*max(abs(MapGeometry.east(mid,corner)),abs(MapGeometry.north(mid,corner))*ratio)))
    }
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){
        if(w>0 && !positioned){scale=(w/initialWidth).toFloat();positioned=true}
    }
    fun zoom(factor:Float,x:Float=x0,y:Float=y0){
        if(width<=0)return
        val anchor=at(x,y)
        scale=(scale*factor).coerceIn(width/30000f,width/25f)
        move(MapGeometry.offset(anchor,((x0-x)/scale).toDouble(),((y-y0)/scale).toDouble()))
    }
    private val pinch=ScaleGestureDetector(context,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScale(detector:ScaleGestureDetector):Boolean{
            zoom(detector.scaleFactor,detector.focusX,detector.focusY);return true
        }
    })
    private var sx=0f; private var sy=0f
    private var oldX=0f;private var oldY=0f
    private var dragged=false; private var multi=false
    private var handle=-1
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    override fun performClick():Boolean {super.performClick();return true}
    override fun onTouchEvent(e:MotionEvent):Boolean {
        val x=e.x;val y=e.y
        pinch.onTouchEvent(e)
        when(e.actionMasked){
            MotionEvent.ACTION_DOWN->{
                parent.requestDisallowInterceptTouchEvent(true)
                sx=x;oldX=x;sy=y;oldY=y;dragged=false;multi=false
                handle=if(handles.size in 1..500) handles.indices.minByOrNull{hypot(x-px(handles[it]),y-py(handles[it]))}
                    ?.takeIf{hypot(x-px(handles[it]),y-py(handles[it]))<18*d}?:-1 else -1
            }
            MotionEvent.ACTION_POINTER_DOWN->{multi=true;handle=-1}
            MotionEvent.ACTION_MOVE->if(!multi){
                if(hypot(x-sx,y-sy)>slop)dragged=true
                if(dragged){
                    if(handle>=0)onDrag(handle,at(x,y),false)
                    else move(MapGeometry.offset(center,((oldX-x)/scale).toDouble(),((y-oldY)/scale).toDouble()))
                }
                oldX=x;oldY=y
            }
            MotionEvent.ACTION_UP->{
                if(!multi && !dragged){performClick();onPoint(at(x,y))}
                else if(!multi && handle>=0)onDrag(handle,at(x,y),true)
                parent.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL->parent.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }
    private fun paint(color:Int,stroke:Float=0f):Paint{
        ink.pathEffect=null;ink.color=color;ink.style=if(stroke>0)Paint.Style.STROKE else Paint.Style.FILL
        ink.strokeWidth=stroke
        return ink
    }
    private fun path(points:List<Pt>)=Path().apply {
        for((i,p) in points.withIndex())if(i==0)moveTo(px(p),py(p)) else lineTo(px(p),py(p))
        if(points.size>=3) close()
    }
    private fun backdrop(c:Canvas){
        val base=campus?:return
        val tx=px(base.origin);val ty=py(base.origin)
        val sx=(scale*cos(Math.toRadians(center.lat))/cos(Math.toRadians(base.origin.lat))).toFloat()
        val left=(-tx-8*d)/sx;val top=(-ty-8*d)/scale
        val right=(width-tx+8*d)/sx;val bottom=(height-ty+8*d)/scale
        c.save();c.translate(tx,ty);c.scale(sx,scale)
        val unit=d/scale
        var visible=false
        for(f in base.features){
            val b=f.bounds
            if(b.right<left||b.left>right||b.bottom<top||b.top>bottom)continue
            visible=true
            when(f.kind){
                "green"->c.drawPath(f.path,paint(0xffcde6cc.toInt()))
                "water"->c.drawPath(f.path,paint(0xffabd9e9.toInt()))
                "sport"->{c.drawPath(f.path,paint(0xffabd7b9.toInt()));c.drawPath(f.path,paint(0xff7eb597.toInt(),1.1f*unit))}
                "building"->{c.drawPath(f.path,paint(0xffdbd5ca.toInt()));c.drawPath(f.path,paint(0xffc8c3b9.toInt(),.65f*unit))}
                "boundary"->{c.drawPath(f.path,paint(0x1549ad89));c.drawPath(f.path,paint(0xff698b84.toInt(),1.6f*unit))}
                "track"->c.drawPath(f.path,paint(0xffcb866c.toInt(),max(3.5f,unit*2f)))
                "road","path"->{
                    val w=if(f.kind=="road")max(5.5f,unit*2f) else max(2f,unit)
                    c.drawPath(f.path,paint(0xffc2cbc8.toInt(),w+.85f*unit));c.drawPath(f.path,paint(Color.WHITE,w))
                }
                "area"->c.drawPath(f.path,paint(0xffedeae1.toInt()))
            }
        }
        c.restore()
        val labels=ArrayList<RectF>()
        pen.textSize=11*d;pen.typeface=Typeface.DEFAULT_BOLD
        for(f in base.places){
            if(f.kind=="boundary"||f.label.length>19)continue
            val b=f.bounds
            if(f.kind!="sport"&&f.kind!="track"&&scale/d<.32f)continue
            val x=tx+b.centerX()*sx;val y=ty+b.centerY()*scale
            val w=pen.measureText(f.label)/2+4*d
            if(x<w||x>width-w||y<15*d||y>height-27*d)continue
            val r=RectF(x-w,y-9*d,x+w,y+9*d)
            if(labels.any{RectF.intersects(r,it)})continue
            labels.add(r)
            pen.color=0xeeffffff.toInt();pen.style=Paint.Style.STROKE;pen.strokeWidth=3*d
            c.drawText(f.label,x,y+3*d,pen)
            pen.style=Paint.Style.FILL;pen.color=if(f.kind=="sport")teal else 0xff455963.toInt()
            c.drawText(f.label,x,y+3*d,pen)
        }
        if(!visible){
            pen.color=navy;pen.style=Paint.Style.FILL
            c.drawText("此处无离线地物 · 仅显示坐标网格",x0,21*d,pen)
        }
    }
    override fun onDraw(c:Canvas){
        c.drawColor(0xfff1f4ef.toInt())
        val metres=listOf(1,2,5,10,20,25,50,100,200,500,1000,2000,5000,10000).firstOrNull{it*scale>=45*d}?:10000
        val step=metres*scale
        val ref=campus?.origin?:center
        var x=px(ref)%step;while(x<width){c.drawLine(x,0f,x,height.toFloat(),paint(grid,d*.6f));x+=step}
        var y=py(ref)%step;while(y<height){c.drawLine(0f,y,width.toFloat(),y,paint(grid,d*.6f));y+=step}
        backdrop(c)
        if(area.isNotEmpty()){
            val p=path(area)
            c.drawPath(p,paint(0x144074ca));paint(blue,d*2)
            ink.pathEffect=DashPathEffect(floatArrayOf(6*d,4*d),0f);c.drawPath(p,ink)
        }
        if(route.isNotEmpty()){
            val p=path(route)
            c.drawPath(p,paint(Color.WHITE,6*d));c.drawPath(p,paint(teal,3.6f*d))
        }
        val stepIndex=max(1,handles.size/200)
        for(i in handles.indices step stepIndex){
            val pt=handles[i];c.drawCircle(px(pt),py(pt),5*d,paint(if(editingArea)blue else teal))
            c.drawCircle(px(pt),py(pt),3*d,paint(Color.WHITE))
        }
        circle?.let{pt->
            val cx=px(pt);val cy=py(pt)
            c.drawCircle(cx,cy,7*d,paint(Color.WHITE));c.drawCircle(cx,cy,4*d,paint(teal))
        }
        route.firstOrNull()?.let{
            val cx=px(it);val cy=py(it)
            c.drawCircle(cx,cy,11*d,paint(Color.WHITE));c.drawCircle(cx,cy,9*d,paint(navy))
            pen.color=Color.WHITE;pen.textSize=11*d;c.drawText("起",cx,cy+4*d,pen)
        }
        val foot=height-12*d
        c.drawRoundRect(8*d,foot-19*d,step+22*d,foot+7*d,4*d,4*d,paint(0xf4ffffff.toInt()))
        pen.color=navy;pen.textSize=10*d;pen.typeface=Typeface.DEFAULT_BOLD
        c.drawText("$metres 米",15*d+step/2,foot-4*d,pen)
        c.drawLine(15*d,foot,15*d+step,foot,paint(navy,1.7f*d))
        c.drawRoundRect(width-40*d,8*d,width-8*d,40*d,8*d,8*d,paint(0xf4ffffff.toInt()))
        pen.textSize=13*d;c.drawText("北",width-24*d,29*d,pen)
    }
}
