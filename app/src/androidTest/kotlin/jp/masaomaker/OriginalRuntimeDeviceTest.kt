package jp.masaomaker

import android.webkit.*
import android.widget.FrameLayout
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exported HTML + unmodified original binary only. Does not use RuntimeGateway or RuntimeDocument. */
class OriginalRuntimeDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun fixture(): MasaoProject {
        val p = MasaoProject.blank("Standalone", 64, 30)
        val rows = List(30) { y -> List(64) { x -> when { y == 29 -> TileCode.Number(97); x == 2 && y == 28 -> TileCode.Number(65); x == 61 && y == 28 -> TileCode.Number(56); else -> EMPTY } } }
        return p.replaceLayer(0, 0, MapLayer(LayerKind.MAIN, rows)).copy(parameters = p.parameters + mapOf("se_switch" to "2", "fx_bgm_switch" to "0"))
    }
    private fun eval(view: WebView, js: String): String {
        val done = CountDownLatch(1); var value = ""
        rule.runOnUiThread { view.evaluateJavascript(js) { value = it; done.countDown() } }
        check(done.await(5, TimeUnit.SECONDS)) { "JavaScript timeout" }; return value
    }
    @Suppress("SetJavaScriptEnabled")
    private fun runFixture(name: String, project: MasaoProject, expectedStage: Int = 1, extension: Boolean = false, external: Boolean = false) {
        val errors = java.util.concurrent.CopyOnWriteArrayList<String>(); val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        // Assignment exposes an instance to the test; the shipped bootstrap and constructor options stay intact.
        val exported = RuntimeExport.html(project)
        val fixtures = java.io.File(rule.activity.getExternalFilesDir(null), "phase3-original").apply { mkdirs() }
        java.io.File(fixtures, "$name.html").writeText(exported)
        java.io.File(fixtures, "$name.json").writeText(RuntimeExport.json(project))
        val html = exported.replace("new CanvasMasao.Game(", "window.smokeGame=new CanvasMasao.Game(")
        assertFalse(html.contains("masao.local")); assertFalse(html.contains("__masaoStatus")); assertFalse(html.contains("RuntimeTelemetry"))
        lateinit var view: WebView
        rule.runOnUiThread {
            view = WebView(rule.activity); view.settings.javaScriptEnabled = true; view.settings.allowFileAccess = false; view.settings.allowContentAccess = false
            view.webChromeClient = object : WebChromeClient() { override fun onConsoleMessage(message: ConsoleMessage): Boolean { if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) errors += message.message(); return true } }
            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse {
                    requests += request.url.toString()
                    if (request.url.path == "/index.html") return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html.toByteArray()))
                    val file = request.url.lastPathSegment.orEmpty()
                    return try { WebResourceResponse(if (file.endsWith(".js")) "application/javascript" else "image/gif", null, rule.activity.assets.open("masao/$file")) }
                    catch (_: Exception) { WebResourceResponse("text/plain", "UTF-8", 404, "Missing", emptyMap(), ByteArrayInputStream(byteArrayOf())) }
                }
            }
            (rule.activity.window.decorView as android.view.ViewGroup).addView(view, FrameLayout.LayoutParams(-1, -1)); view.loadUrl("https://standalone.example/index.html")
        }
        try {
            rule.waitUntil(20_000) { eval(view, "!!(window.smokeGame&&smokeGame.__mc&&smokeGame.__mc.th_jm<=0&&smokeGame.__mc.mp.ml_mode>=50&&smokeGame.__mc.mp.ml_mode<=60)") == "true" }
            eval(view, "(()=>{let c=document.querySelector('#game>canvas');c.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));c.dispatchEvent(new MouseEvent('mouseup',{bubbles:true}));document.dispatchEvent(new KeyboardEvent('keydown',{keyCode:90,which:90,bubbles:true}));return true})()")
            rule.waitUntil(20_000) { eval(view, "window.smokeGame&&smokeGame.__mc.mp.ml_mode===100") == "true" }
            eval(view, "document.dispatchEvent(new KeyboardEvent('keyup',{keyCode:90,which:90,bubbles:true}))")
            assertEquals(expectedStage.toString(), eval(view, "smokeGame.__mc.mp.stage"))
            assertEquals(project.stages[expectedStage - 1].width.toString(), eval(view, "smokeGame.__mc.mp.mapWidth"))
            if (!external) assertEquals("true", eval(view, "(()=>{let c=document.querySelector('#game>canvas'),a=c.getContext('2d').getImageData(0,0,c.width,c.height).data,s=new Set();for(let i=0;i<a.length;i+=256)s.add((a[i]<<16)|(a[i+1]<<8)|a[i+2]);return s.size>3&&c.getBoundingClientRect().height>100})()"))
            else {
                // The original loader does not opt into CORS: cross-origin images legitimately taint canvas.
                // Verify the compositor screenshot instead of asking browser JavaScript to read pixels.
                assertEquals("true", eval(view, "document.querySelector('#game>canvas').getBoundingClientRect().height>100"))
                val screenshot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
                val colors = mutableSetOf<Int>(); for (y in 80 until minOf(900, screenshot.height) step 8) for (x in 16 until minOf(1200, screenshot.width) step 8) colors += screenshot.getPixel(x, y)
                assertTrue("External image compositor colors=${colors.size}", colors.size > 8)
                java.io.File(rule.activity.getExternalFilesDir(null), "phase3-external-standalone.png").outputStream().use { screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; screenshot.recycle()
            }
            if (extension) { assertEquals("true", eval(view, "window.injected===true&&window.userFrames>1")) }
            if (external) assertTrue(requests.any { it.startsWith("https://external.example/") })
            assertTrue("$name: $errors", errors.isEmpty())
            println("ORIGINAL_RUNTIME_SMOKE $name stage=$expectedStage width=${project.stages[expectedStage-1].width} original=v5.6.3 visibleCanvas=true extension=$extension external=$external")
        } finally { rule.runOnUiThread { evalKill(view); (view.parent as? android.view.ViewGroup)?.removeView(view); view.destroy() } }
    }
    private fun evalKill(view: WebView) { view.evaluateJavascript("window.smokeGame&&smokeGame.kill()", null); view.stopLoading() }
    @Test fun exportedSimpleProjectRunsWithOriginalRuntime() = runFixture("simple", fixture())
    @Test fun exportedFourStagesKeepNativeStageSelection() { val p = fixture(); runFixture("four-stage", p.copy(stages = List(4) { p.stages[0] }, parameters = p.parameters + mapOf("stage_max" to "4", "stage_kaishi" to "3")), 3) }
    @Test fun exportedBackgroundLayersRun() { val p = fixture(); val bg = MapLayer(LayerKind.MAPCHIP, List(30) { List(64) { TileCode.Number(1) } }); runFixture("background", p.copy(stages = listOf(p.stages[0].copy(layers = listOf(p.stages[0].layers[0], bg))), parameters = p.parameters + ("layer_mode" to "2"))) }
    @Test fun exportedCustomPartsRun() { val p = fixture(); val q = p.copy(advancedExtra = buildJsonObject { put("customParts", buildJsonObject { put("turtle", buildJsonObject { put("extends", 5100); put("properties", buildJsonObject { put("speed", 1) }) }) }) }); runFixture("custom-parts", q.replaceLayer(0, 0, q.stages[0].layers[0].patch(mapOf(Cell(20, 28) to TileCode.Custom("turtle"))))) }
    @Test fun exportedUnknownFieldsAndParamsDoNotRequireAndroid() { val p = fixture(); runFixture("unknown", p.copy(parameters = p.parameters + ("unknown_original" to "007"), runtimeExtra = buildJsonObject { put("unknown", "keep") })) }
    @Test fun originalUserCallbackAndInjectExtensionExecute() { val p = fixture(); runFixture("standard-user-js", p.copy(runtimeExtra = buildJsonObject {
        put("userJS", "window.userFrames=0;"); put("userJSCallback", "function(g,m,x,y,ap){window.userFrames++;}")
        put("extensions", buildJsonArray { add("({inject:function(mc,options){window.injected=true;}})") })
    }), extension = true) }
    @Test fun importedLegacyAppletUserJsUsesOriginalOptions() {
        val row = CharArray(60) { '.' }.apply { this[2] = 'A'; this[58] = '8' }.concatToString()
        val html = """<script src="CanvasMasao.js"></script><script>JSMasao.replace("applet1", {userJSCallback:userJS,extensions:[{inject:function(mc,options){window.injected=true;}}]});
function userJS(g,m,x,y,ap){window.userFrames=(window.userFrames||0)+1;}</script><applet id="applet1"><param name="stage_max" value="1"><param name="se_switch" value="2"><param name="fx_bgm_switch" value="0"><param name="map0-28" value="$row"><param name="map0-29" value="${"a".repeat(60)}"></applet>"""
        runFixture("legacy-applet-user-js", MasaoAdapter.import(html), extension = true)
    }
    @Test fun externalImageReferenceIsPassedUnchanged() { val p = fixture(); runFixture("external-assets", p.copy(parameters = p.parameters + ("filename_pattern" to "https://external.example/pattern.gif")), external = true) }
    @Test fun advancedLargeStageRunsWithoutEnginePatch() { val p = fixture(); val main = MapLayer(LayerKind.MAIN, List(200) { y -> List(1000) { x -> when { y == 199 -> TileCode.Number(97); x == 2 && y == 198 -> TileCode.Number(65); else -> EMPTY } } }); runFixture("advanced-1000x200", p.copy(stages = listOf(Stage(1000, 200, listOf(main))))) }
}
