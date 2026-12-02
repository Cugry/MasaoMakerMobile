package jp.masaomaker

import android.graphics.*
import android.view.View
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import jp.masaomaker.core.Camera
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

class FxAthleticPreviewDeviceTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private fun save(bitmap: Bitmap,name: String) {File(rule.activity.getExternalFilesDir(null),"athletic-$name.png").outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}}
    @Test fun alternativesMatchUnmodifiedFxImagesShapesSizeAndPlacement() {
        val sheet=rule.activity.assets.open("masao/pattern.gif").use(BitmapFactory::decodeStream)!!
        try {rule.runOnUiThread {
            val renderer=EditorSpriteRenderer()
            for(type in listOf(2,4,7,18,19,25,29,32,51,67,71,83,84,96,98,119,123,127,131,133,151,155,173,183,187,191,193,201,205,219,227,237,245,253,256,258,259,263)) {
                val p=MasaoProject.blank().copy(parameters=mapOf("coin1_type" to "$type","firebar_red1" to "201","firebar_green1" to "11","firebar_blue1" to "17","firebar_red2" to "19","firebar_green2" to "207","firebar_blue2" to "23"))
                val preview=SpritePreviews.catalog(p)[107]!!
                val expected=instrumentation.context.assets.open("native-athletics/$type.png").use(BitmapFactory::decodeStream)!!
                val actual=Bitmap.createBitmap(expected.width,expected.height,Bitmap.Config.ARGB_8888)
                renderer.draw(Canvas(actual),sheet,TileCode.Number(107),LayerKind.MAIN,preview,preview.frame,512f,768f,32f)
                val e=IntArray(expected.width*expected.height);val a=IntArray(e.size)
                expected.getPixels(e,0,expected.width,0,0,expected.width,expected.height);actual.getPixels(a,0,actual.width,0,0,actual.width,actual.height)
                var error=0L;var alphaError=0L;var samples=0;var different=0
                val eb=Rect(expected.width,expected.height,0,0);val ab=Rect(actual.width,actual.height,0,0)
                for(i in e.indices) {
                    val x=i%expected.width;val y=i/expected.width
                    if(x in 512 until 544 && y in 768 until 800)continue // Editor placement marker / invisible-part placeholder.
                    fun bounds(rect: Rect){rect.left=minOf(rect.left,x);rect.top=minOf(rect.top,y);rect.right=maxOf(rect.right,x+1);rect.bottom=maxOf(rect.bottom,y+1)}
                    if(Color.alpha(e[i])>0)bounds(eb)
                    if(Color.alpha(a[i])>0)bounds(ab)
                    if(e[i]!=a[i])different++
                    if(Color.alpha(e[i])>0 || Color.alpha(a[i])>0) {
                        for(channel in listOf<(Int)->Int>(Color::red,Color::green,Color::blue))error+=abs(channel(e[i])*Color.alpha(e[i])/255-channel(a[i])*Color.alpha(a[i])/255)
                        alphaError+=abs(Color.alpha(e[i])-Color.alpha(a[i]));samples++
                    }
                }
                val colorMean=error/maxOf(1.0,samples*3.0);val alphaMean=alphaError/maxOf(1.0,samples.toDouble())
                val imageOnly=preview.drawings.orEmpty().all {it.kind=="drawImage" && abs(it.matrix[0])<=1f && abs(it.matrix[3])<=1f}
                // Chromium/Android rasterize subpixel outlines differently; filled art remains tightly bounded.
                val limit=if(preview.drawings.orEmpty().any {it.kind=="drawLine"})6.0 else 3.0
                if((imageOnly && different>0) || colorMean>limit || alphaMean>limit) {save(expected,"expected-$type");save(actual,"actual-$type")}
                if(imageOnly)assertEquals("native image pixels type $type",0,different)
                else {
                    assertTrue("native colour type $type mean=$colorMean",colorMean<=limit)
                    assertTrue("native alpha type $type mean=$alphaMean",alphaMean<=limit)
                    // Raster edge antialiasing can occupy one extra pixel on Android.
                    for((v1,v2) in listOf(eb.left to ab.left,eb.top to ab.top,eb.right to ab.right,eb.bottom to ab.bottom))assertTrue("native extent $type $eb / $ab",abs(v1-v2)<=1)
                }
                println("FX_NATIVE_PREVIEW type=$type pixelDifferences=$different colorMean=$colorMean alphaMean=$alphaMean bounds=$ab")
                expected.recycle();actual.recycle()
            }
            val custom=Bitmap.createBitmap(320,800,Bitmap.Config.ARGB_8888)
            val paint=Paint();val atlas=Canvas(custom)
            paint.color=Color.MAGENTA;atlas.drawRect(32f,96f,64f,128f,paint) // Raw31 must not replace the native empty bank alias.
            paint.color=Color.CYAN;atlas.drawRect(0f,192f,16f,224f,paint);atlas.drawRect(32f,192f,48f,224f,paint)
            val p=MasaoProject.blank().copy(parameters=mapOf("coin1_type" to "183"))
            val preview=SpritePreviews.catalog(p)[107]!!
            val bitmap=Bitmap.createBitmap(32,64,Bitmap.Config.ARGB_8888)
            renderer.draw(Canvas(bitmap),custom,TileCode.Number(107),LayerKind.MAIN,preview,preview.frame,0f,0f,32f)
            assertEquals("transparent imported pipe region keeps native empty alias",0,bitmap.getPixel(16,8))
            assertEquals("native rotated imported pipe",Color.CYAN,bitmap.getPixel(16,24))
            assertEquals("transparent piece does not get a yellow placeholder",0,bitmap.getPixel(16,40))
            custom.recycle();bitmap.recycle()
        }}finally {sheet.recycle()}
    }
    @Test fun parameterUndoAndTerrainEditsUpdateEditorWithoutChangingTileCodes() {
        val vm=ViewModelProvider(rule.activity)[EditorViewModel::class.java]
        rule.waitUntil(20_000){!vm.state.value.loading}
        val title="FX差し替え検証 ${System.nanoTime()}"
        rule.runOnUiThread {vm.create(title,60,30)}
        rule.waitUntil(20_000){vm.state.value.workspace?.project?.title==title && "0-0" in vm.state.value.sprites}
        val id=vm.state.value.workspace!!.project.id
        try {
            rule.runOnUiThread {
                vm.execute(EditCommand.Tiles(0,0,listOf(CellChange(Cell(4,18),EMPTY,TileCode.Number(75)),CellChange(Cell(16,18),EMPTY,TileCode.Number(78)),CellChange(Cell(10,23),EMPTY,TileCode.Number(107)),CellChange(Cell(22,18),EMPTY,TileCode.Number(85)),CellChange(Cell(25,24),EMPTY,TileCode.Number(117)))))
                vm.parameter("ugokuyuka1_type","25");vm.parameter("dossunsun_type","98");vm.parameter("coin1_type","53");vm.parameter("firebar1_type","19");vm.parameter("dokan1_type","183")
                vm.camera(Camera(0f,10f,.55f))
            }
            rule.waitForIdle()
            instrumentation.uiAutomation.takeScreenshot()?.let {save(it,"editor");it.recycle()}
            val original=vm.state.value.workspace!!
            rule.runOnUiThread {
                val density=rule.activity.resources.displayMetrics.density;val step=32*density
                val view=StageCanvasView(rule.activity).apply {measure(View.MeasureSpec.makeMeasureSpec((step*6).toInt(),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec((step*6).toInt(),View.MeasureSpec.EXACTLY));layout(0,0,(step*6).toInt(),(step*6).toInt())}
                val bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
                val blank=MasaoProject.blank(width=40,height=30)
                val p=blank.replaceLayer(0,0,blank.stages[0].layers[0].patch(mapOf(Cell(4,22) to TileCode.Number(108)))).copy(parameters=mapOf("coin3_type" to "53"))
                val w=Workspace(p,EditorSession(camera=Camera(2f,5f),showMinimap=false))
                val unchanged=SnapshotCodec.encode(w)
                view.bind(w,vm.state.value.sprites);view.draw(Canvas(bitmap))
                var red=0
                for(y in (step*1).toInt() until (step*5).toInt())for(x in (step*2).toInt() until (step*3).toInt()){val c=bitmap.getPixel(x,y);if(Color.red(c)>180&&Color.green(c)<145&&Color.blue(c)<145)red++}
                assertTrue("wall-to-wall motion from offscreen placement stays visible",red>20)
                assertEquals(unchanged,SnapshotCodec.encode(w));save(bitmap,"offscreen-wall-range")
                bitmap.recycle()
                vm.undo()
            }
            rule.waitForIdle()
            assertEquals(original.project.stages,vm.state.value.workspace!!.project.stages)
            assertNull(vm.state.value.workspace!!.project.parameters["dokan1_type"])
            rule.runOnUiThread {vm.redo()};rule.waitForIdle()
            assertEquals("183",vm.state.value.workspace!!.project.parameters["dokan1_type"])
            assertEquals(183,SpritePreviews.catalog(vm.state.value.workspace!!.project)[117]!!.athleticType)
            println("FX_PREVIEW_UI settings/Undo/Redo/offscreen-range/map-preservation PASS")
        }finally {rule.runOnUiThread {vm.back();vm.delete(id)}}
    }
    @Test fun terrainGuidesMatchOriginalFxStoppingPositions() {
        val fixtures=Json.parseToJsonElement(instrumentation.context.assets.open("native-athletics/wall-trajectories.json").bufferedReader().use {it.readText()}).jsonArray
        fixtures.forEach { value ->
            val r=value.jsonObject;val type=r.getValue("type").jsonPrimitive.int
            var p=MasaoProject.blank(width=r.getValue("width").jsonPrimitive.int,height=r.getValue("height").jsonPrimitive.int).copy(parameters=mapOf("coin1_type" to "$type"))
            val cells=r.getValue("cells").jsonArray.associate { cell -> val a=cell.jsonArray;Cell(a[0].jsonPrimitive.int,a[1].jsonPrimitive.int) to TileCode.Number(a[2].jsonPrimitive.int) }
            p=p.replaceLayer(0,0,p.stages[0].layers[0].patch(cells))
            val catalog=SpritePreviews.catalog(p);val base=catalog[107]!!
            val anchor=r.getValue("anchor").jsonArray
            val guide=FxAthleticMotionResolver(p,0,catalog).resolve(107,anchor[0].jsonPrimitive.int,anchor[1].jsonPrimitive.int)!!
            val points=guide.motions.flatMap {it.points};val initial=r.getValue("initial").jsonArray
            val dx=(base.bounds.left+base.bounds.right)*16-initial[0].jsonPrimitive.float
            val dy=(base.bounds.top+base.bounds.bottom)*16-initial[1].jsonPrimitive.float
            assertEquals("native minX type $type",r.getValue("minX").jsonPrimitive.float+dx,points.minOf {it.x}*32,.001f)
            assertEquals("native maxX type $type",r.getValue("maxX").jsonPrimitive.float+dx,points.maxOf {it.x}*32,.001f)
            assertEquals("native minY type $type",r.getValue("minY").jsonPrimitive.float+dy,points.minOf {it.y}*32,.001f)
            assertEquals("native maxY type $type",r.getValue("maxY").jsonPrimitive.float+dy,points.maxOf {it.y}*32,.001f)
        }
        println("FX_NATIVE_WALL_RANGES fixtures=${fixtures.size} framesPerObject=800 PASS")
    }
}
