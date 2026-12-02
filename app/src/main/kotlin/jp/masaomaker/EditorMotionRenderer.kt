package jp.masaomaker

import android.graphics.*
import jp.masaomaker.core.SpritePreview
import kotlin.math.*

/** Editor annotations: red movement guides and white firebar rotation arrows. */
internal class EditorMotionRenderer(private val density: Float) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND }
    private val caption=Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign=Paint.Align.CENTER;typeface=Typeface.DEFAULT_BOLD }
    private val path=Path()
    private val heads=Path()
    private val connector=Path()
    private val frame=RectF()
    private val clip=Rect()
    private val dash=DashPathEffect(floatArrayOf(5*density,4*density),0f)
    fun draw(canvas: Canvas, preview: SpritePreview, x: Float, y: Float, size: Float, alpha: Int) {
        if((preview.motions.isEmpty() && preview.firebar==0) || alpha<=0)return
        val bounds=preview.editorBounds
        if(!canvas.getClipBounds(clip) || x+bounds.right*size<clip.left || x+bounds.left*size>clip.right ||
            y+bounds.bottom*size<clip.top || y+bounds.top*size>clip.bottom)return
        if(preview.firebar!=0)rotationArrow(canvas,preview.firebar,x,y,size,alpha)
        if(preview.motions.isEmpty())return
        val stroke=min(2.25f*density,size*.075f).coerceAtLeast(.7f*density)
        val head=min(7f*density,size*.23f)
        path.reset();heads.reset();connector.reset()
        fun arrow(tipX: Float,tipY: Float,fromX: Float,fromY: Float) {
            val angle=atan2(tipY-fromY,tipX-fromX)
            heads.moveTo(tipX-cos(angle-.5f)*head,tipY-sin(angle-.5f)*head)
            heads.lineTo(tipX,tipY);heads.lineTo(tipX-cos(angle+.5f)*head,tipY-sin(angle+.5f)*head)
        }
        fun endpoint(px: Float,py: Float) {
            frame.set(x+px*size,y+py*size,x+(px+preview.renderWidth)*size,y+(py+preview.renderHeight)*size)
            canvas.drawRect(frame,paint)
        }
        paint.style=Paint.Style.STROKE;paint.color=Color.rgb(255,70,70);paint.alpha=alpha*2/5
        paint.strokeWidth=stroke*.65f;paint.pathEffect=null
        preview.motions.forEach { motion ->
            val cx=if(motion.absolute)0f else preview.renderWidth/2;val cy=if(motion.absolute)0f else preview.renderHeight/2
            val points=motion.points
            points.forEachIndexed { i,p ->
                val px=x+(p.x+cx)*size;val py=y+(p.y+cy)*size
                if(i==0)path.moveTo(px,py)else path.lineTo(px,py)
            }
            if(motion.closed) {
                path.close()
                // Two arrowheads along the loop, following its configured direction.
                for(i in listOf(points.size/4,points.size*3/4)) {
                    val p=points[i];val before=points[i-1]
                    arrow(x+(p.x+cx)*size,y+(p.y+cy)*size,x+(before.x+cx)*size,y+(before.y+cy)*size)
                }
            } else {
                val a=points.first();val b=points.last()
                val before=points.dropLast(1).lastOrNull { it!=b } ?: a
                val after=points.drop(1).firstOrNull { it!=a } ?: b
                arrow(x+(b.x+cx)*size,y+(b.y+cy)*size,x+(before.x+cx)*size,y+(before.y+cy)*size)
                if(motion.bidirectional)arrow(x+(a.x+cx)*size,y+(a.y+cy)*size,x+(after.x+cx)*size,y+(after.y+cy)*size)
                if(!motion.absolute){endpoint(a.x,a.y);endpoint(b.x,b.y)}
            }
            if(motion.caption.isNotEmpty() && size>=16*density){
                val first=points.first();caption.textSize=min(10*density,size*.3f);caption.color=Color.rgb(255,125,125);caption.alpha=alpha
                canvas.drawText(motion.caption,x+(first.x+cx)*size,y+(first.y+cy)*size-6*density,caption)
            }
        }
        val initialX=x+(preview.offsetX+preview.renderWidth/2)*size;val initialY=y+(preview.offsetY+preview.renderHeight/2)*size
        if(abs(initialX-(x+size/2))>size*.6f || abs(initialY-(y+size/2))>size*.6f) {
            connector.moveTo(x+size/2,y+size/2);connector.lineTo(initialX,initialY)
            paint.alpha=alpha*3/4;paint.strokeWidth=stroke*.7f;paint.pathEffect=dash
            canvas.drawPath(connector,paint);paint.pathEffect=null
        }
        // Dark outline keeps the red arrows readable on every imported pattern/background.
        paint.color=Color.rgb(30,10,10);paint.alpha=alpha*4/5;paint.strokeWidth=stroke+1.5f*density
        canvas.drawPath(path,paint);canvas.drawPath(heads,paint)
        paint.color=Color.rgb(255,70,70);paint.alpha=alpha;paint.strokeWidth=stroke
        canvas.drawPath(path,paint);canvas.drawPath(heads,paint)
        frame.set(x+size*.12f,y+size*.12f,x+size*.88f,y+size*.88f)
        val detached=preview.bounds.right<=0 || preview.bounds.left>=1 || preview.bounds.bottom<=0 || preview.bounds.top>=1
        if(detached) {
            paint.style=Paint.Style.FILL;paint.color=Color.rgb(30,10,10);paint.alpha=alpha*4/5;canvas.drawRect(frame,paint)
        }
        paint.style=Paint.Style.STROKE;paint.color=Color.rgb(255,70,70);paint.alpha=alpha;canvas.drawRect(frame,paint)
        if(detached && size>=20*density) {
            caption.color=Color.rgb(255,125,125);caption.alpha=alpha;caption.textSize=min(10*density,size*.3f)
            canvas.drawText("配置",x+size/2,y+size/2-(caption.ascent()+caption.descent())/2,caption)
        }
    }

    private fun rotationArrow(canvas: Canvas, direction: Int, x: Float, y: Float, size: Float, alpha: Int) {
        // Native angle += vx and screen y += sin(angle): U/-1 is counterclockwise, V/+1 clockwise.
        val saved=canvas.save()
        canvas.clipRect(x,y,x+size,y+size)
        val cx=x+size/2;val cy=y+size/2;val radius=size*.29f
        paint.pathEffect=null;paint.style=Paint.Style.FILL
        paint.color=Color.rgb(18,25,30);paint.alpha=alpha*3/5
        canvas.drawCircle(cx,cy,size*.43f,paint)
        frame.set(cx-radius,cy-radius,cx+radius,cy+radius)
        path.reset();heads.reset()
        for(d in if(direction==2)listOf(-1,1)else listOf(direction)) {
            val start=if(direction==2&&d==1)90f else -90f
            val sweep=d*(if(direction==2)120f else 280f)
            path.addArc(frame,start,sweep)
            val angle=Math.toRadians((start+sweep).toDouble()).toFloat()
            val tipX=cx+cos(angle)*radius;val tipY=cy+sin(angle)*radius
            val tangent=angle+d*(PI/2).toFloat();val length=size*.22f
            heads.moveTo(tipX-cos(tangent-.65f)*length,tipY-sin(tangent-.65f)*length)
            heads.lineTo(tipX,tipY)
            heads.lineTo(tipX-cos(tangent+.65f)*length,tipY-sin(tangent+.65f)*length)
        }
        paint.style=Paint.Style.STROKE;paint.alpha=alpha
        paint.color=Color.rgb(8,12,16);paint.strokeWidth=size*.14f
        canvas.drawPath(path,paint);canvas.drawPath(heads,paint)
        paint.color=Color.WHITE;paint.strokeWidth=size*.075f
        canvas.drawPath(path,paint);canvas.drawPath(heads,paint)
        canvas.restoreToCount(saved)
    }
}
