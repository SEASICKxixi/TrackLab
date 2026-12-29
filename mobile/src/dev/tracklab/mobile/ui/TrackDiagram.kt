package dev.tracklab.mobile.ui

import android.content.Context
import android.graphics.*
import android.view.View
import dev.tracklab.mobile.core.Project
import dev.tracklab.mobile.core.Pt
import kotlin.math.*

/** Schematic projection. Only the built-in, synthetic course gets an illustrated background. */
internal class TrackDiagram(context:Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val frame = Path()
    private val route = Path()
    private val fence = Path()
    private val start = PointF()
    private var centerLat = 0.0
    private var centerLon = 0.0
    private var latScale = 0.0
    private var lonScale = 0.0
    private var demo = false
    private var source: Project? = null
    private val dash = DashPathEffect(floatArrayOf(5*d,4*d),0f)
    private var marker: Pt? = null

    fun bind(p:Project) {
        source = p
        marker = null
        rebuild()
        invalidate()
    }

    fun move(point:Pt?) {
        if(point == marker) return
        marker = point
        invalidate()
    }

    private fun x(p:Pt) = (width/2.0 + (p.lon - centerLon)*lonScale).toFloat()
    private fun y(p:Pt) = (height/2.0 - (p.lat - centerLat)*latScale).toFloat()

    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) { rebuild() }

    private fun rebuild() {
        frame.rewind()
        frame.addRoundRect(0f,0f,width.toFloat(),height.toFloat(),11*d,11*d,Path.Direction.CW)
        route.rewind()
        fence.rewind()
        val p = source ?: return
        if (width < 40*d || height < 40*d || p.points.isEmpty()) return
        var south = 90.0
        var north = -90.0
        var west = 180.0
        var east = -180.0
        for(line in listOf(p.area,p.points)) for(v in line) {
            south=min(south,v.lat); north=max(north,v.lat)
            west=min(west,v.lon); east=max(east,v.lon)
        }
        centerLat=(south+north)/2
        centerLon=(west+east)/2
        val aspect = cos(Math.toRadians(centerLat)).coerceAtLeast(0.001)
        latScale = min((width-38*d)/((east-west)*aspect).coerceAtLeast(1e-10),
            (height-30*d)/(north-south).coerceAtLeast(1e-10))
        lonScale = latScale * aspect
        demo = p.demo && abs(centerLat)<0.0001 && abs(centerLon)<0.0001 &&
            abs((north-south)*111195-104)<0.2 && abs((east-west)*111195-191)<0.2
        fun line(path:Path, points:List<Pt>) {
            var px = 0f
            var py = 0f
            for ((i,point) in points.withIndex()) {
                val a=x(point)
                val b=y(point)
                // Omit subpixel changes only during drawing. Full geometry is used for timing.
                if (i==0) path.moveTo(a,b)
                else if (i!=points.lastIndex && abs(a-px)+abs(b-py)<0.5f) continue
                else path.lineTo(a,b)
                px=a;py=b
            }
        }
        line(route,p.points)
        line(fence,p.area)
        fence.close()
        start.set(x(p.points[0]),y(p.points[0]))
    }

    private fun paint(color:Int, stroke:Float=0f):Paint {
        brush.pathEffect=null
        brush.style=if(stroke>0) Paint.Style.STROKE else Paint.Style.FILL
        brush.strokeWidth=stroke
        brush.color=color
        return brush
    }

    private fun stadium(c:Canvas) {
        val m=(latScale/111195.08).toFloat()
        c.save()
        c.translate((width/2 - centerLon*lonScale).toFloat(),(height/2 + centerLat*latScale).toFloat())
        c.scale(m,m)
        for(i in -12..12) for(side in listOf(-1,1)) {
            c.drawCircle(i*9f,side*58f,3.1f,paint(0xffb0d2bc.toInt()))
            c.drawCircle(i*9f-0.5f,side*58f-0.6f,2.2f,paint(0xff93c4a6.toInt()))
        }
        for(side in listOf(-1,1)) {
            c.drawLine(side*111f,-80f,side*111f,80f,paint(Color.WHITE,4f))
            for(i in -4..4) c.drawCircle(side*102f,i*10f,3.2f,paint(0xffb0d2bc.toInt()))
        }
        c.drawRoundRect(-90f,-48f,90f,48f,48f,48f,paint(0xffffffff.toInt()))
        c.drawRoundRect(-87f,-45f,87f,45f,45f,45f,paint(0xffe5b5a4.toInt()))
        for(i in 1..5) {
            val r=35+i*1.7f
            c.drawRoundRect(-42-r,-r,42+r,r,r,r,paint(0xfffce0d3.toInt(),0.55f))
        }
        c.drawRoundRect(-77f,-35f,77f,35f,35f,35f,paint(0xffa5cfad.toInt()))
        for(i in -4..4 step 2) c.drawRect(i*11f,-31f,(i+1)*11f,31f,paint(0xffb5d8b8.toInt()))
        val white=paint(0xcfffffff.toInt(),0.9f)
        c.drawRect(-55f,-30f,55f,30f,white)
        c.drawLine(0f,-30f,0f,30f,white)
        c.drawCircle(0f,0f,9f,white)
        c.drawRect(-55f,-16f,-42f,16f,white)
        c.drawRect(42f,-16f,55f,16f,white)
        c.restore()
    }

    override fun onDraw(c:Canvas) {
        super.onDraw(c)
        c.save()
        c.clipPath(frame)
        c.drawColor(if(demo) 0xffe6efe9.toInt() else 0xffedf4f5.toInt())
        if (demo) stadium(c) else {
            val grid=paint(0xffdce9ed.toInt(),0.8f*d)
            var x=0f
            while(x<width){ c.drawLine(x,0f,x,height.toFloat(),grid); x+=24*d }
            var y=0f
            while(y<height){ c.drawLine(0f,y,width.toFloat(),y,grid); y+=24*d }
        }
        if(!route.isEmpty) {
            c.drawPath(fence,paint(0x0d3679bb))
            c.drawPath(fence,paint(0xff547db9.toInt(),1.35f*d).apply{ pathEffect=dash })
            c.drawPath(route,paint(Color.WHITE,6*d))
            c.drawPath(route,paint(0xff007a65.toInt(),3.5f*d))
            c.drawCircle(start.x,start.y,10*d,paint(Color.WHITE))
            c.drawCircle(start.x,start.y,8.5f*d,paint(0xff153748.toInt()))
            val label=paint(Color.WHITE).apply {
                textAlign=Paint.Align.CENTER
                typeface=Typeface.DEFAULT_BOLD
                textSize=10f*d
            }
            c.drawText("起",start.x,start.y-(label.ascent()+label.descent())/2,label)
            marker?.let {
                c.drawCircle(x(it),y(it),12*d,paint(0x36ff8e3d))
                c.drawCircle(x(it),y(it),8*d,paint(0xff153748.toInt()))
                c.drawCircle(x(it),y(it),6*d,paint(Color.WHITE))
                c.drawCircle(x(it),y(it),4.5f*d,paint(0xfff18a37.toInt()))
            }
        }
        c.restore()
    }
}
