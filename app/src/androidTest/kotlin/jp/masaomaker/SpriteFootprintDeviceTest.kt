package jp.masaomaker

import android.graphics.*
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import jp.masaomaker.core.Camera
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SpriteFootprintDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun save(bitmap: Bitmap, name: String) {
        File(context.getExternalFilesDir(null),"sprite-footprints-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
    }
    @Test fun initialGeometryAndPixelsMatchOriginalFxAndV28Drawing() {
        val records=Json.parseToJsonElement(instrumentation.context.assets.open("native-footprints/fixtures.json").bufferedReader().use { it.readText() }).jsonArray
        val sheets=RuntimeFamily.entries.associateWith { family ->
            context.assets.open(RuntimeProfiles.get(family).assetPath("pattern.gif")).use(BitmapFactory::decodeStream)!!
        }
        var pixels=0;var groups=0
        try { instrumentation.runOnMainSync {
            val renderer=EditorSpriteRenderer()
            for(element in records) {
                val r=element.jsonObject;val family=RuntimeFamily.valueOf(r.getValue("family").jsonPrimitive.content)
                val code=r.getValue("code").jsonPrimitive.int;val cellX=r.getValue("cellX").jsonPrimitive.int
                val p=MasaoProject.blank(runtimeFamily=family).copy(parameters=MasaoProject.blank(runtimeFamily=family).parameters+
                    mapOf("mcs_screen_size" to "2")+r.getValue("parameters").jsonObject.mapValues { it.value.jsonPrimitive.content })
                val preview=SpritePreviews.catalog(p)[code]!!
                val enlarged=preview.scale!=1f || preview.drawings.orEmpty().any { kotlin.math.hypot(it.matrix[0],it.matrix[1])>1.01f }
                assertEquals("ドッスンスン category $family","仕掛け",Parts.forLayer(p,LayerKind.MAIN).single { it.tile==TileCode.Number(78) }.category)
                if(!r.getValue("pixelCompare").jsonPrimitive.boolean) {
                    val objects=r.getValue("enemies").jsonArray
                    assertEquals(objects.size,preview.copies.size+1)
                    val offsets=listOf(SpriteOffset(preview.offsetX,preview.offsetY))+preview.copies
                    objects.forEachIndexed { i,o ->
                        assertEquals(o.jsonObject.getValue("x").jsonPrimitive.float,offsets[i].x*32,.001f)
                        assertEquals(o.jsonObject.getValue("y").jsonPrimitive.float,offsets[i].y*32,.001f)
                    };groups++;continue
                }
                val name=r.getValue("name").jsonPrimitive.content
                val expected=instrumentation.context.assets.open("native-footprints/$name.png").use(BitmapFactory::decodeStream)!!
                val actual=Bitmap.createBitmap(expected.width,expected.height,Bitmap.Config.ARGB_8888)
                actual.eraseColor(expected.getPixel(0,0))
                renderer.draw(Canvas(actual),sheets.getValue(family),TileCode.Number(code),LayerKind.MAIN,preview,preview.frame,32f,224f,32f,cellX=cellX)
                var mismatch=0
                var colorError=0L;var alphaError=0L;var samples=0
                val expectedBounds=Rect(expected.width,expected.height,0,0)
                val actualBounds=Rect(actual.width,actual.height,0,0)
                for(y in 0 until expected.height) for(x in 0 until expected.width) {
                    // The editor adds a small origin marker only within the stored placement cell.
                    if(x in 32 until 64 && y in 224 until 256)continue
                    val e=expected.getPixel(x,y);val a=actual.getPixel(x,y)
                    if(e!=a)mismatch++
                    if(enlarged) {
                        fun include(rect: Rect) { rect.left=minOf(rect.left,x);rect.top=minOf(rect.top,y);rect.right=maxOf(rect.right,x+1);rect.bottom=maxOf(rect.bottom,y+1) }
                        if(Color.alpha(e)>0)include(expectedBounds)
                        if(Color.alpha(a)>0)include(actualBounds)
                        if(Color.alpha(e)>0 || Color.alpha(a)>0) {
                            // Compare displayed premultiplied colours, independent of transparent RGB storage.
                            colorError+=kotlin.math.abs(Color.red(e)*Color.alpha(e)/255-Color.red(a)*Color.alpha(a)/255)
                            colorError+=kotlin.math.abs(Color.green(e)*Color.alpha(e)/255-Color.green(a)*Color.alpha(a)/255)
                            colorError+=kotlin.math.abs(Color.blue(e)*Color.alpha(e)/255-Color.blue(a)*Color.alpha(a)/255)
                            alphaError+=kotlin.math.abs(Color.alpha(e)-Color.alpha(a));samples++
                        }
                    }
                }
                if(mismatch!=0) {save(expected,"expected-$name");save(actual,"actual-$name")}
                if(!enlarged) assertEquals("original runtime pixels $name",0,mismatch) else {
                    // Chromium and Android software filtering round differently when enlarged.
                    // Position/extent stay exact; average channel differences must stay below 3/255.
                    assertEquals("enlarged native footprint $name",expectedBounds,actualBounds)
                    assertTrue("enlarged native colours $name mean=${colorError/(samples*3.0)}",colorError/(samples*3.0)<=3.0)
                    assertTrue("enlarged native alpha $name mean=${alphaError/samples.toDouble()}",alphaError/samples.toDouble()<=2.0)
                    println("NATIVE_ENLARGED_FOOTPRINT $name bounds=$actualBounds colorMean=${colorError/(samples*3.0)} alphaMean=${alphaError/samples.toDouble()}")
                }
                if(code in setOf(77,78,83,89) && r.getValue("parameters").jsonObject.isEmpty() && cellX==20) save(actual,"verified-$name")
                expected.recycle();actual.recycle();pixels++
            }
        } } finally { sheets.values.forEach(Bitmap::recycle) }
        println("NATIVE_SPRITE_FOOTPRINTS pixelFixtures=$pixels groupedSpawnFixtures=$groups source=original runtimes")
    }
    @Test fun offscreenAnchorsDrawOverAdjacentTerrainAtNativeSize() {
        instrumentation.runOnMainSync {
            val density=context.resources.displayMetrics.density;val step=32*density
            val sheet=Bitmap.createBitmap(320,800,Bitmap.Config.ARGB_8888)
            val paint=Paint();val atlas=Canvas(sheet)
            paint.color=Color.MAGENTA;atlas.drawRect(96f,576f,192f,640f,paint) // Native N composite.
            paint.color=Color.GREEN;atlas.drawRect(0f,608f,96f,640f,paint) // Native moving floor.
            paint.color=Color.BLUE;atlas.drawRect(0f,64f,32f,96f,paint)
            val view=StageCanvasView(context).apply {
                measure(View.MeasureSpec.makeMeasureSpec((step*4).toInt(),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec((step*4).toInt(),View.MeasureSpec.EXACTLY))
                layout(0,0,(step*4).toInt(),(step*4).toInt())
            }
            val bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            fun project(cells: Map<Cell,Int>): MasaoProject {
                val p=MasaoProject.blank(width=30,height=30)
                val layer=p.stages[0].layers[0].copy(rows=List(30) { y -> List(30) { x -> cells[Cell(x,y)]?.let(TileCode::Number) ?: EMPTY } })
                return p.replaceLayer(0,0,layer)
            }
            val p=project(mapOf(Cell(1,2) to 78,Cell(2,2) to 97))
            val w=Workspace(p,EditorSession(camera=Camera(2f,1f),showMinimap=false))
            val before=SnapshotCodec.encode(w)
            view.bind(w,mapOf("0-0" to sheet));view.draw(Canvas(bitmap))
            assertEquals("wide object from left offscreen anchor must cover adjacent map tile",Color.MAGENTA,bitmap.getPixel((step*.5f).toInt(),(step*1.5f).toInt()))
            assertEquals("second row of N remains full-sized",Color.MAGENTA,bitmap.getPixel((step*.5f).toInt(),(step*2.5f).toInt()))
            assertEquals("outside native footprint",Color.rgb(15,30,40),bitmap.getPixel((step*1.5f).toInt(),(step*1.5f).toInt()))
            assertEquals(before,SnapshotCodec.encode(w));save(bitmap,"offscreen-dossunsun")
            val floor=Workspace(project(mapOf(Cell(4,9) to 75)),EditorSession(camera=Camera(4f,2f),showMinimap=false))
            view.bind(floor,mapOf("0-0" to sheet));view.draw(Canvas(bitmap))
            assertEquals("moving floor anchor below viewport still draws its initial position",Color.GREEN,bitmap.getPixel((step*1.5f).toInt(),(step*1.1f).toInt()))
            save(bitmap,"offscreen-moving-floor");bitmap.recycle();sheet.recycle()
        }
    }
}
