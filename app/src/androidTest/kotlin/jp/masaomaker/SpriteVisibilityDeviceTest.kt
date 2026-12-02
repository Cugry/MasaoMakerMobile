package jp.masaomaker

import android.graphics.*
import android.net.Uri
import androidx.compose.ui.graphics.asAndroidBitmap
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import jp.masaomaker.core.Camera
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SpriteVisibilityDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun create(): EditorViewModel {
        val vm = model(); rule.waitUntil(30_000) { !vm.state.value.loading }
        val title = "Sprite visibility ${System.nanoTime()}"
        rule.runOnUiThread { vm.create(title, 30, 30) }
        rule.waitUntil(30_000) { vm.state.value.workspace?.project?.title == title && "0-0" in vm.state.value.sprites }
        return vm
    }
    private fun clean(vm: EditorViewModel, id: String) {
        if (vm.state.value.runtime != null) { rule.runOnUiThread { vm.stopPlay() }; rule.waitUntil(30_000) { vm.state.value.runtime == null } }
        rule.runOnUiThread { vm.back(); vm.delete(id) }; rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
    }
    private fun save(bitmap: Bitmap, name: String) {
        File(rule.activity.getExternalFilesDir(null), "sprite-visibility-$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
    private fun screenshot(name: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!.also { save(it, name); it.recycle() }
    }
    private fun web(view: View): WebView? = if (view is WebView) view else if (view is ViewGroup) (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
    private fun eval(script: String): String {
        val done = CountDownLatch(1); var value = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(script) { value = it; done.countDown() } }
        assertTrue(done.await(5, TimeUnit.SECONDS)); return MasaoAdapter.json.parseToJsonElement(value).jsonPrimitive.content
    }
    private fun ready(vm: EditorViewModel) {
        rule.waitUntil(30_000) { vm.state.value.runtime?.ready == true || vm.state.value.runtime?.failures?.isNotEmpty() == true }
        assertTrue(vm.state.value.runtime.toString(), vm.state.value.runtime!!.ready)
    }
    private fun yellow(bitmap: Bitmap, x: Int = 0, y: Int = 0, width: Int = bitmap.width, height: Int = bitmap.height): Int {
        var count = 0
        for (py in y until y + height) for (px in x until x + width) {
            val color = bitmap.getPixel(px, py)
            if (Color.red(color) > 100 && Color.green(color) > 100 && Color.blue(color) < 140 && Color.alpha(color) > 0) count++
        }
        return count
    }
    @Test fun standardFloorLadderStarCoinAndCandleMatchOriginalRuntimePixels() {
        val vm = create(); val id = vm.state.value.workspace!!.project.id
        try {
            val codes = listOf(91,93,56,57,55)
            val changes = codes.mapIndexed { x, code -> CellChange(Cell(x + 1,22), EMPTY, TileCode.Number(code)) } +
                (0 until 30).map { CellChange(Cell(it,25),EMPTY,TileCode.Number(97)) } + CellChange(Cell(12,24),EMPTY,TileCode.Number(65))
            rule.runOnUiThread { vm.execute(EditCommand.Tiles(0,0,changes)); vm.camera(Camera(0f,20f)); vm.telemetry(false) }
            rule.waitForIdle(); screenshot("standard-editor")
            val w = vm.state.value.workspace!!; val sheet = vm.state.value.sprites.getValue("0-0")
            rule.runOnUiThread { vm.play() }; ready(vm)
            // Read the engine's actual post-setBank bitmap, rather than copying its index arithmetic into the oracle.
            val runtimeFrames = listOf(15,10,94,90,96)
            val comparison = Bitmap.createBitmap(320,64,Bitmap.Config.ARGB_8888)
            val montage = Canvas(comparison); val renderer = EditorSpriteRenderer()
            codes.forEachIndexed { i, code ->
                val dataUrl = eval("game.__mc.gg.spt_img[0][${runtimeFrames[i]}]._dat.toDataURL('image/png')")
                val bytes = Base64.decode(dataUrl.substringAfter(','),Base64.DEFAULT)
                val runtime = BitmapFactory.decodeByteArray(bytes,0,bytes.size)!!
                val expected = Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(15,30,40)) }
                Canvas(expected).drawBitmap(runtime,0f,0f,null)
                val actual = Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(15,30,40)) }
                val preview = SpritePreviews.catalog(w.project)[code]!!
                rule.runOnUiThread { renderer.draw(Canvas(actual),sheet,TileCode.Number(code),LayerKind.MAIN,preview,preview.frame,0f,0f,32f) }
                var mismatch = 0
                for (y in 0 until 32) for (x in 0 until 32) if (expected.getPixel(x,y) != actual.getPixel(x,y)) mismatch++
                assertEquals("tile $code must match original runtime pixels",0,mismatch)
                montage.drawBitmap(expected,i*64f,0f,null); montage.drawBitmap(actual,i*64f,32f,null)
                expected.recycle(); actual.recycle(); runtime.recycle()
            }
            save(comparison,"runtime-pixel-comparison"); comparison.recycle()
            screenshot("standard-runtime")
            assertTrue(vm.state.value.runtime!!.failures.isEmpty())
            println("SPRITE_RUNTIME_PIXEL_MATCH floor91=35 ladder93=30 star56=94 coin57=90 candle55=96 allPixelsExact=true")
        } finally { clean(vm,id) }
    }
    @Test fun fullyTransparentImportedSheetShowsMarkersInCanvasPaletteAndEditingPreviews() {
        val vm = create(); val id = vm.state.value.workspace!!.project.id
        try {
            val codes = listOf(91,93,56,57,55,1002)
            rule.runOnUiThread { vm.execute(EditCommand.Tiles(0,0,codes.mapIndexed { x, code -> CellChange(Cell(x+1,22),EMPTY,TileCode.Number(code)) })); vm.camera(Camera(0f,20f)) }
            val input = File(rule.activity.cacheDir,"fully-transparent-pattern.png")
            val transparent = Bitmap.createBitmap(320,800,Bitmap.Config.ARGB_8888)
            input.outputStream().use { assertTrue(transparent.compress(Bitmap.CompressFormat.PNG,100,it)) }; transparent.recycle()
            rule.runOnUiThread { vm.importSprite(Uri.fromFile(input)) }
            rule.waitUntil(20_000) { vm.state.value.workspace!!.project.stages[0].layers[0].editorAsset != null && vm.state.value.sprites["0-0"]?.getPixel(0,0) == Color.TRANSPARENT && vm.state.value.saveStatus == "保存済み" }
            rule.waitForIdle(); screenshot("transparent-editor")
            val original = vm.state.value.workspace!!; val images = vm.state.value.sprites
            rule.runOnUiThread {
                val step = (32 * rule.activity.resources.displayMetrics.density).toInt()
                val view = StageCanvasView(rule.activity).apply { measure(View.MeasureSpec.makeMeasureSpec(step*9,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(step*6,View.MeasureSpec.EXACTLY)); layout(0,0,step*9,step*6) }
                val output = Bitmap.createBitmap(step*9,step*6,Bitmap.Config.ARGB_8888)
                fun draw(w: Workspace) { view.bind(w.copy(session=w.session.copy(showMinimap=false)),images); view.draw(Canvas(output)) }
                fun marker(x: Int, y: Int): Boolean = yellow(output,x*step,y*step,step,step) > step
                draw(original)
                for (x in 1..6) assertTrue("placed transparent tile $x",marker(x,2))
                assertFalse("empty cell outside any sprite footprint",marker(0,2))
                fun event(action: Int,x: Float,y: Float) { MotionEvent.obtain(SystemClock.uptimeMillis(),SystemClock.uptimeMillis(),action,x,y,0).also { view.onTouchEvent(it); it.recycle() } }
                val drawing = original.copy(session=original.session.copy(selected=TileCode.Number(91),tool=Tool.DRAW))
                draw(drawing); event(MotionEvent.ACTION_DOWN,step*7.5f,step*3.5f); event(MotionEvent.ACTION_MOVE,step*8.5f,step*3.5f); view.draw(Canvas(output))
                assertTrue("stroke draft",marker(7,3)); assertTrue("stroke draft end",marker(8,3)); event(MotionEvent.ACTION_CANCEL,step*8.5f,step*3.5f)
                draw(original.copy(session=original.session.copy(selected=TileCode.Number(91),tool=Tool.RECTANGLE)))
                event(MotionEvent.ACTION_DOWN,step*7.5f,step*3.5f); event(MotionEvent.ACTION_MOVE,step*8.5f,step*4.5f); view.draw(Canvas(output))
                assertTrue("rectangle draft",marker(7,3)); assertTrue("rectangle draft end",marker(8,4)); event(MotionEvent.ACTION_CANCEL,step*8.5f,step*4.5f)
                draw(original.copy(session=original.session.copy(tool=Tool.MOVE,selection=CellRect(1,22,1,1))))
                event(MotionEvent.ACTION_DOWN,step*1.5f,step*2.5f); event(MotionEvent.ACTION_MOVE,step*7.5f,step*4.5f); view.draw(Canvas(output))
                assertTrue("move draft",marker(7,4)); event(MotionEvent.ACTION_CANCEL,step*7.5f,step*4.5f)
                save(output,"transparent-preview-check"); output.recycle()
            }
            rule.onNodeWithText("パーツ").performClick(); rule.onAllNodes(hasSetTextAction()).onLast().performTextInput("下から通れる")
            closeSoftKeyboard(); rule.waitForIdle()
            val node = rule.onAllNodesWithContentDescription("下から通れる床").onLast().performScrollTo().captureToImage()
            val palette = node.asAndroidBitmap()
            save(palette,"transparent-palette-item"); screenshot("transparent-palette"); assertTrue("palette marker ${palette.width}x${palette.height} yellow=${yellow(palette)}",yellow(palette) > 20)
            screenshot("transparent-palette"); pressBack(); rule.waitForIdle()
            assertEquals(original.project.stages,vm.state.value.workspace!!.project.stages)
            rule.activityRule.scenario.recreate(); rule.waitUntil(30_000) { model().state.value.workspace?.project?.id == id && "0-0" in model().state.value.sprites }
            assertFalse(SpriteVisibility.visible(model().state.value.sprites["0-0"],35,10))
            println("SPRITE_TRANSPARENT_MARKERS placed=true palette=true stroke=true rectangle=true move=true emptyCellUnmarked=true reopen=true mapUnchanged=true")
        } finally { clean(model(),id) }
    }
    @Test fun partialCompositeMissingAndBackgroundImagesRespectVisibilityAndEmptyCodes() {
        rule.runOnUiThread {
            val renderer = EditorSpriteRenderer()
            val sheet = Bitmap.createBitmap(320,800,Bitmap.Config.ARGB_8888).apply {
                setPixel(0,64,Color.BLUE) // a single visible pixel in frame20
                setPixel(1,64,Color.argb(1,255,255,255))
                Canvas(this).drawRect(64f,128f,96f,160f,Paint().apply { color=Color.MAGENTA }) // item42, transparent question frame40
            }
            assertFalse(SpriteVisibility.visible(sheet,35,10)); assertTrue(SpriteVisibility.visible(sheet,20,10))
            val missingRegion = Bitmap.createBitmap(320,32,Bitmap.Config.ARGB_8888)
            assertFalse(SpriteVisibility.visible(missingRegion,35,10))
            val bg = Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888)
            val bitmap = Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
            fun draw(image: Bitmap?,tile: TileCode,kind: LayerKind,preview: SpritePreview?,frame: Int?) {
                bitmap.eraseColor(Color.TRANSPARENT); renderer.draw(Canvas(bitmap),image,tile,kind,preview,frame,0f,0f,64f)
            }
            val p = MasaoProject.blank()
            draw(sheet,TileCode.Number(97),LayerKind.MAIN,SpritePreviews.catalog(p)[97],20)
            assertEquals("partially visible images do not get marker",0,yellow(bitmap))
            assertTrue((0 until 64).any { y -> (0 until 64).any { x -> Color.blue(bitmap.getPixel(x,y)) > 200 } })
            draw(sheet,TileCode.Number(109),LayerKind.MAIN,SpritePreviews.catalog(p)[109],40)
            assertEquals("visible item still identifies a transparent question block",0,yellow(bitmap)); assertEquals(Color.MAGENTA,bitmap.getPixel(32,32))
            val composite = sheet.copy(Bitmap.Config.ARGB_8888,true)
            Canvas(composite).drawRect(0f,128f,32f,160f,Paint().apply { color=Color.GREEN })
            draw(composite,TileCode.Number(109),LayerKind.MAIN,SpritePreviews.catalog(p)[109],40)
            val blended = bitmap.getPixel(32,32)
            assertTrue(kotlin.math.abs(Color.red(blended)-178)<=1 && kotlin.math.abs(Color.green(blended)-77)<=1 && kotlin.math.abs(Color.blue(blended)-178)<=1)
            composite.recycle()
            for (image in listOf<Bitmap?>(null,missingRegion,sheet)) {
                draw(image,TileCode.Number(91),LayerKind.MAIN,SpritePreviews.catalog(p)[91],35); assertTrue(yellow(bitmap)>100)
            }
            draw(sheet,EMPTY,LayerKind.MAIN,null,0); assertEquals(0,yellow(bitmap))
            draw(sheet,TileCode.Number(46),LayerKind.MAIN,null,46); assertEquals(0,yellow(bitmap))
            draw(bg,EMPTY,LayerKind.MAPCHIP,null,0); assertEquals(0,yellow(bitmap))
            draw(bg,TileCode.Number(46),LayerKind.MAPCHIP,null,46); assertTrue(yellow(bitmap)>100)
            draw(null,TileCode.Custom("unknown"),LayerKind.MAIN,null,null); assertTrue(yellow(bitmap)>100)
            sheet.recycle(); bg.recycle(); missingRegion.recycle(); bitmap.recycle()
            println("SPRITE_VISIBILITY_EDGE_CASES partialPixelPreserved=true visibleItemPreserved=true questionBlockOverlayAlpha30Percent=true missingAndShortSheetsMarked=true mapchipMarked=true empty0+main46Unmarked=true unknownMarked=true")
        }
    }
}
