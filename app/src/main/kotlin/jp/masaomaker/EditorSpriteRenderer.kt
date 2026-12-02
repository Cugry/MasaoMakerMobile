package jp.masaomaker

import android.graphics.*
import jp.masaomaker.core.*
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/** Decoded sheets are immutable; scan each source region once, shared by canvas and palette. */
internal object SpriteVisibility {
    private data class Region(val frame: Int, val columns: Int, val width: Int, val height: Int)
    private val cache = WeakHashMap<Bitmap, MutableMap<Region, Boolean>>()
    @Synchronized fun visible(image: Bitmap?, frame: Int?, columns: Int, width: Int = 1, height: Int = 1): Boolean {
        if (image == null || image.isRecycled || frame == null || frame < 0 || columns <= 0 || width <= 0 || height <= 0) return false
        val x = frame % columns * 32; val y = frame / columns * 32
        if (x + width * 32 > image.width || y + height * 32 > image.height) return false
        val region = Region(frame, columns, width, height)
        return cache.getOrPut(image) { mutableMapOf() }.getOrPut(region) {
            val pixels = IntArray(width * height * 32 * 32)
            image.getPixels(pixels, 0, width * 32, x, y, width * 32, height * 32)
            pixels.any { Color.alpha(it) != 0 }
        }
    }
}

/** Editor-only representation. Never changes the sheet, map codes, or runtime images. */
internal class EditorSpriteRenderer {
    private val paint = Paint().apply { isFilterBitmap = false }
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 216, 64) }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 230, 112); textAlign = Paint.Align.CENTER; typeface = Typeface.MONOSPACE }
    private val source = Rect()
    private val destination = RectF()
    private val nativeMatrix = Matrix()
    private val nativePath = Path()

    fun draw(canvas: Canvas, image: Bitmap?, tile: TileCode, kind: LayerKind, preview: SpritePreview?, frame: Int?,
             x: Float, y: Float, size: Float, alpha: Int = 255, waterAlpha: Int = 255, mirrorOverride: Boolean? = null,
             fitInCell: Boolean = false, cellX: Int = 0) {
        if (tile.isEmpty(kind)) return
        val columns = if (kind == LayerKind.MAIN) 10 else 16
        val pw = preview?.width ?: 1; val ph = preview?.height ?: 1
        val baseVisible = SpriteVisibility.visible(image, frame, columns, pw, ph)
        val itemFrame = preview?.containedItemFrame
        val itemVisible = SpriteVisibility.visible(image, itemFrame, columns)
        paint.isFilterBitmap = false
        val bounds = preview?.bounds
        val unit = if (fitInCell) size / max(bounds?.width ?: 1f, bounds?.height ?: 1f) else size
        val originX = if (fitInCell && bounds != null) x + (size - bounds.width * unit) / 2 - bounds.left * unit
            else x + (preview?.anchorShift(cellX) ?: 0f) * size
        val originY = if (fitInCell && bounds != null) y + (size - bounds.height * unit) / 2 - bounds.top * unit else y
        preview?.drawings?.let { commands ->
            val saved=canvas.save();canvas.translate(originX,originY);canvas.scale(unit,unit)
            fun missingPiece(width: Float,height: Float){val savedPiece=canvas.save();canvas.scale(1/unit,1/unit);missing(canvas,tile,0f,0f,width*unit,height*unit,alpha);canvas.restoreToCount(savedPiece)}
            if(mirrorOverride==true){canvas.translate(preview.bounds.left+preview.bounds.right,0f);canvas.scale(-1f,1f)}
            val visibleArt=commands.any { it.kind!="drawImage" || SpriteVisibility.visible(image,it.frame,columns,it.width,it.height) }
            if(!visibleArt){canvas.translate(preview.bounds.left,preview.bounds.top);missingPiece(preview.bounds.width,preview.bounds.height);canvas.translate(-preview.bounds.left,-preview.bounds.top)}
            commands.forEach { command ->
                val m=command.matrix
                nativeMatrix.setValues(floatArrayOf(m[0],m[2],m[4],m[1],m[3],m[5],0f,0f,1f))
                val piece=canvas.save();canvas.concat(nativeMatrix)
                if(command.kind=="drawImage") {
                    if(SpriteVisibility.visible(image,command.frame,columns,command.width,command.height)) {
                        region(command.frame,columns,command.width,command.height)
                        destination.set(0f,0f,command.width.toFloat(),command.height.toFloat())
                        paint.alpha=alpha;paint.isFilterBitmap=kotlin.math.abs(m[0])>1.01f || kotlin.math.abs(m[3])>1.01f
                        if(command.mirror){canvas.translate(command.width.toFloat(),0f);canvas.scale(-1f,1f)}
                        canvas.drawBitmap(image!!,source,destination,paint)
                    }
                }else {
                    paint.isAntiAlias=true;paint.color=command.color;paint.alpha=Color.alpha(command.color)*alpha/255
                    paint.style=if(command.kind.startsWith("draw"))Paint.Style.STROKE else Paint.Style.FILL
                    paint.strokeWidth=1.6f/32;paint.strokeCap=Paint.Cap.ROUND
                    val a=command.args
                    when(command.kind) {
                        "fillRect","drawRect" -> canvas.drawRect(a[0],a[1],a[0]+a[2],a[1]+a[3],paint)
                        "fillOval","drawOval" -> {destination.set(a[0],a[1],a[0]+a[2],a[1]+a[3]);canvas.drawOval(destination,paint)}
                        "fillArc","drawArc" -> {destination.set(a[0],a[1],a[0]+a[2],a[1]+a[3]);canvas.drawArc(destination,Math.toDegrees(a[4].toDouble()).toFloat(),Math.toDegrees(a[5].toDouble()).toFloat(),command.kind=="fillArc",paint)}
                        "fillPolygon","drawPolygon" -> {
                            nativePath.reset();nativePath.moveTo(a[0],a[1]);for(i in 2 until a.size step 2)nativePath.lineTo(a[i],a[i+1]);nativePath.close();canvas.drawPath(nativePath,paint)
                        }
                        "drawLine" -> canvas.drawLine(a[0],a[1],a[2],a[3],paint)
                        "drawString" -> {paint.style=Paint.Style.FILL;paint.textSize=12/32f;canvas.drawText(command.text,a[0],a[1],paint)}
                    }
                    paint.isAntiAlias=false
                }
                canvas.restoreToCount(piece)
            }
            canvas.restoreToCount(saved)
            if(!fitInCell && (bounds!!.right<=0 || bounds.left>=1 || bounds.bottom<=0 || bounds.top>=1)) {
                marker.color=Color.rgb(122,228,207);marker.style=Paint.Style.STROKE;marker.alpha=alpha;marker.strokeWidth=max(1f,size*.025f)
                canvas.drawRect(x+size*.12f,y+size*.12f,x+size*.88f,y+size*.88f,marker)
            }
            return
        }
        if (itemVisible) {
            val inset = unit * SpritePreviews.ITEM_ICON_INSET
            destination.set(originX + inset, originY + inset, originX + unit - inset, originY + unit - inset)
            region(itemFrame!!, columns, 1, 1); paint.alpha = alpha
            canvas.drawBitmap(image!!, source, destination, paint)
        }
        fun piece(dx: Float, dy: Float) {
            val px = originX + dx * unit; val py = originY + dy * unit
            val rw = (preview?.renderWidth ?: 1f) * unit; val rh = (preview?.renderHeight ?: 1f) * unit
            if (!baseVisible) {
                if (!itemVisible) missing(canvas,tile,px,py,rw,rh,alpha)
                return
            }
            region(frame!!, columns, pw, ph)
            val scale = preview?.scale ?: 1f
            // Native enlarged rotating objects use Canvas image smoothing; ordinary tile art stays sharp.
            paint.isFilterBitmap = scale != 1f
            val dw = pw * unit * scale; val dh = ph * unit * scale
            val cx = px + rw / 2; val cy = py + rh / 2
            destination.set(cx - dw/2, cy - dh/2, cx + dw/2, cy + dh/2)
            paint.alpha = when {
                itemVisible -> (alpha * SpritePreviews.ITEM_BLOCK_ALPHA).roundToInt()
                kind == LayerKind.MAIN && tile == TileCode.Number(52) -> alpha * waterAlpha / 255
                else -> alpha
            }
            val saved = canvas.save()
            if (preview?.rotation != null && preview.rotation != 0) canvas.rotate(preview.rotation.toFloat(),cx,cy)
            if (mirrorOverride ?: (preview?.mirror == true)) canvas.scale(-1f, 1f, cx,cy)
            canvas.drawBitmap(image!!, source, destination, paint); canvas.restoreToCount(saved)
        }
        piece(preview?.offsetX ?: 0f, preview?.offsetY ?: 0f)
        preview?.copies?.forEach { piece(it.x,it.y) }
        if (!fitInCell && bounds != null && (bounds.right <= 0 || bounds.left >= 1 || bounds.bottom <= 0 || bounds.top >= 1 || preview.anchorShift(cellX) != 0f)) {
            // The stored cell remains the editing anchor even for distant native starting positions.
            marker.color = Color.rgb(122,228,207); marker.style=Paint.Style.STROKE; marker.alpha=alpha
            marker.strokeWidth=max(1f,size*.025f)
            canvas.drawRect(x+size*.12f,y+size*.12f,x+size*.88f,y+size*.88f,marker)
        }
        if (preview != null && preview.firebar != 0) {
            // Native aMove at angle 0: centre(16,16), outer radius25..140, half-width16.
            paint.color = preview.firebarOuterColor; paint.alpha = alpha; paint.style=Paint.Style.FILL
            canvas.drawRect(originX+unit*41/32,originY,originX+unit*156/32,originY+unit,paint)
            paint.color = preview.firebarInnerColor; paint.alpha = alpha
            canvas.drawRect(originX+unit*47/32,originY+unit*6/32,originX+unit*150/32,originY+unit*26/32,paint)
        }
    }
    private fun region(frame: Int, columns: Int, width: Int, height: Int) {
        val x = frame % columns * 32; val y = frame / columns * 32
        source.set(x, y, x + width * 32, y + height * 32)
    }
    private fun missing(canvas: Canvas, tile: TileCode, x: Float, y: Float, width: Float, height: Float, alpha: Int) {
        val size = minOf(width,height)
        val inset = size * .035f
        destination.set(x + inset, y + inset, x + width - inset, y + height - inset)
        marker.color = Color.rgb(255,216,64)
        marker.style = Paint.Style.FILL; marker.alpha = alpha / 10
        canvas.drawRect(destination, marker)
        val saved = canvas.save(); canvas.clipRect(destination)
        marker.style = Paint.Style.STROKE; marker.strokeWidth = max(1f, size * .022f); marker.alpha = alpha * 3 / 4
        var hx = x - height
        while (hx < x + width) { canvas.drawLine(hx, y, hx + height, y + height, marker); hx += size / 5 }
        canvas.restoreToCount(saved)
        marker.alpha = alpha; marker.strokeWidth = max(1.5f, size * .04f)
        canvas.drawRect(destination, marker)
        if (size >= 32f) {
            label.alpha = alpha; label.textSize = size * .3f
            canvas.drawText(Parts.label(tile).take(4), x + width / 2, y + height / 2 - (label.ascent() + label.descent()) / 2, label)
        }
    }
}
