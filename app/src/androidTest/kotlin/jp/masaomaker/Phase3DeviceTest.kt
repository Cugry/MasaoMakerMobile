package jp.masaomaker

import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class Phase3DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun fixture(): MasaoProject {
        val p = MasaoProject.blank("Phase3 ${System.nanoTime()}", 64, 30)
        return p.replaceLayer(0, 0, MapLayer(LayerKind.MAIN, List(30) { y -> List(64) { x -> when {
            y == 29 -> TileCode.Number(97); x == 2 && y == 28 -> TileCode.Number(65); x == 60 && y == 28 -> TileCode.Number(56); else -> EMPTY
        } } }))
    }
    private fun open(p: MasaoProject = fixture()): EditorViewModel {
        val vm = model(); rule.waitUntil(20_000) { !vm.state.value.loading }
        val input = File(rule.activity.cacheDir, "phase3.json").apply { writeText(MasaoAdapter.export(p)) }
        val previousId = vm.state.value.workspace?.project?.id
        rule.runOnUiThread { vm.dismissError(); vm.import(Uri.fromFile(input)) }
        rule.waitUntil(30_000) { vm.state.value.workspace?.project?.id != previousId && vm.state.value.workspace?.project?.title == "phase3" && vm.state.value.workspace?.project?.stages == p.stages }
        rule.waitUntil(20_000) { !vm.state.value.loading }; return vm
    }
    private fun clean(vm: EditorViewModel, id: String) {
        rule.runOnUiThread { vm.stopPlay(); vm.dismissError(); vm.dismissExportPreview(); vm.back() }
        rule.waitUntil(30_000) { vm.state.value.workspace == null }
        rule.runOnUiThread { vm.delete(id) }; rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
    }
    private fun web(view: android.view.View): WebView? = if (view is WebView) view else if (view is android.view.ViewGroup) (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
    private fun eval(js: String): String {
        val done = CountDownLatch(1); var result = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js) { result = it; done.countDown() } }
        check(done.await(5, TimeUnit.SECONDS)); return result
    }
    private fun ready(vm: EditorViewModel) {
        rule.waitUntil(25_000) { vm.state.value.runtime?.let { it.ready || it.failures.isNotEmpty() } == true }
        assertTrue(vm.state.value.runtime!!.failures.toString(), vm.state.value.runtime!!.failures.isEmpty()); assertTrue(vm.state.value.runtime!!.ready)
    }
    @Test fun exportPreviewBlocksFiveStagesAndArchiveKeepsThem() {
        val p = fixture(); val vm = open(p.copy(stages = List(5) { p.stages[0] })); val id = vm.state.value.workspace!!.project.id
        rule.runOnUiThread { vm.previewExport(id, false) }; rule.waitUntil(20_000) { vm.state.value.exportPreview != null }
        assertEquals(CompatibilityStatus.Incompatible, vm.state.value.exportPreview!!.report.status)
        rule.onNodeWithText("JSONを書き出す").assertIsNotEnabled()
        val file = File(rule.activity.cacheDir, "phase3-five.masao-project")
        rule.runOnUiThread { vm.dismissExportPreview(); vm.exportArchive(id, Uri.fromFile(file)) }
        rule.waitUntil(20_000) { vm.state.value.error != null }
        val staging = File(rule.activity.cacheDir, "phase3-five-assets-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        assertEquals(5, file.inputStream().use { ProjectArchive.read(it, staging).workspace.project.stages.size })
        clean(vm, id)
    }
    @Test fun standardExtensionExportSucceedsWhileAndroidExecutionIsRestricted() {
        val vm = open(fixture().copy(runtimeExtra = buildJsonObject { put("userJSCallback", "function(g,m,x,y,ap){window.nativeApi=!!ap;}") })); val id = vm.state.value.workspace!!.project.id
        rule.runOnUiThread { vm.previewExport(id, true) }; rule.waitUntil(20_000) { vm.state.value.exportPreview != null }
        assertEquals(CompatibilityStatus.CompatibleWithStandardExtension, vm.state.value.exportPreview!!.report.status)
        val output = File(rule.activity.cacheDir, "phase3-extension.html")
        rule.runOnUiThread { vm.dismissExportPreview(); vm.export(id, Uri.fromFile(output), true) }
        rule.waitUntil(20_000) { vm.state.value.error != null }; assertTrue(output.readText().contains("userJSCallback"))
        rule.runOnUiThread { vm.dismissError(); vm.play() }; rule.waitUntil(20_000) { vm.state.value.runtime?.failures?.isNotEmpty() == true }
        assertEquals(RuntimeErrorKind.UNSUPPORTED_FEATURE, vm.state.value.runtime!!.failures.single().kind); clean(vm, id)
    }
    @Test fun temporaryStartRestartsRespawnsAndReturnsExactEditorState() {
        val vm = open(); val id = vm.state.value.workspace!!.project.id
        rule.runOnUiThread { vm.parameter("time_max", "600"); vm.camera(Camera(4f, 20f)); vm.selection(CellRect(4, 20, 3, 2)); vm.save() }
        rule.waitUntil(20_000) { vm.state.value.saveStatus == "保存済み" }; val before = vm.state.value.workspace!!; val exported = RuntimeExport.json(before.project)
        rule.runOnUiThread { vm.playFromHere(Cell(30, 28)) }; ready(vm)
        assertEquals("30", eval("game.__mc.masaoJSSAppletEmulator.getMyX()")); assertEquals("28", eval("game.__mc.masaoJSSAppletEmulator.getMyY()"))
        rule.onNodeWithText("Test from 30,28").assertExists()
        val plan = vm.state.value.runtime!!.plan; rule.onNodeWithText("再起動").performClick()
        rule.waitUntil(25_000) { vm.state.value.runtime?.let { it.plan !== plan && it.ready } == true }
        assertEquals("30", eval("game.__mc.masaoJSSAppletEmulator.getMyX()"))
        assertEquals("true", eval("game.__mc.masaoJSSAppletEmulator.setMyMiss(1)"))
        rule.waitUntil(20_000) { eval("game.__mc.masaoJSSAppletEmulator.getMyX()===30&&game.__mc.mp.co_j.c>=100&&game.__mc.mp.co_j.c<200") == "true" }
        assertEquals("28", eval("game.__mc.masaoJSSAppletEmulator.getMyY()")); println("PLAY_FROM_HERE native death/respawn start=30,28 original start=2,28")
        rule.runOnUiThread { vm.stopPlay() }; rule.waitForIdle(); assertEquals(before, vm.state.value.workspace); assertEquals(exported, RuntimeExport.json(vm.state.value.workspace!!.project))
        rule.runOnUiThread { vm.play() }; ready(vm); assertEquals("2", eval("game.__mc.masaoJSSAppletEmulator.getMyX()")); clean(vm, id)
    }
    @Test fun unsupportedTemporaryStartKeepsDocumentAndNormalPlayWorks() {
        val vm = open(); val id = vm.state.value.workspace!!.project.id; val before = vm.state.value.workspace!!
        rule.runOnUiThread { vm.playFromHere(Cell(20, 27)) }
        rule.waitUntil(20_000) { vm.state.value.runtime?.failures?.isNotEmpty() == true }; assertEquals(before, vm.state.value.workspace)
        rule.runOnUiThread { vm.stopPlay(); vm.play() }; ready(vm); clean(vm, id)
    }
    @Test fun rawTypedParametersUndoAndInvalidValueWarningsSurviveDeviceSave() {
        val vm = open(); val id = vm.state.value.workspace!!.project.id
        rule.runOnUiThread { vm.parameter("dengeki_mkf", "5"); vm.parameter("future_param", "007"); vm.parameter("j_fire_mkf", "true") }
        assertTrue(ConstructionParameters.issues(vm.state.value.workspace!!.project).any { it.message.contains("true") })
        rule.runOnUiThread { vm.previewExport(id, false) }; rule.waitUntil(20_000) { vm.state.value.exportPreview != null }
        val warning = vm.state.value.exportPreview!!.report.findings.single { it.code == "parameter-value" }
        assertEquals("j_fire_mkf", warning.parameter)
        rule.runOnUiThread { vm.navigateCompatibility(id, warning) }
        rule.waitUntil(20_000) { vm.state.value.focusedParameter == "j_fire_mkf" && vm.state.value.exportPreview == null }
        rule.runOnUiThread { vm.undo() }; rule.waitUntil(20_000) { !vm.state.value.busy }; assertNull(vm.state.value.workspace!!.project.parameters["j_fire_mkf"])
        rule.runOnUiThread { vm.redo() }; rule.waitUntil(20_000) { !vm.state.value.busy }; assertEquals("true", vm.state.value.workspace!!.project.parameters["j_fire_mkf"])
        rule.runOnUiThread { vm.parameter("j_fire_mkf", "2"); vm.save() }; rule.waitUntil(20_000) { vm.state.value.saveStatus == "保存済み" }
        val w = vm.state.value.workspace!!; assertEquals("007", MasaoAdapter.import(RuntimeExport.json(w.project)).parameters["future_param"])
        rule.activityRule.scenario.recreate(); rule.waitForIdle(); assertEquals(w, model().state.value.workspace); clean(model(), id)
    }
    @Test fun parameterWarningsOpenCatalogAndTextFocusDoesNotPlay() {
        val vm = open(); val id = vm.state.value.workspace!!.project.id
        rule.runOnUiThread { vm.navigateCompatibility(id, CompatibilityFinding("parameter", "game_speed", parameter = "game_speed")) }
        rule.waitUntil(20_000) { vm.state.value.focusedParameter == "game_speed" }
        val speed = rule.onNode(hasSetTextAction() and hasText("設定値"))
        speed.performScrollTo(); speed.performTextClearance(); speed.performTextInput("100")
        rule.onNodeWithText("この値を適用").performScrollTo().performClick()
        rule.waitUntil(20_000) { vm.state.value.workspace!!.project.parameters["game_speed"] == "100" }
        speed.performTextClearance(); speed.performTextInput("999")
        rule.onNodeWithText("この値を適用").assertIsNotEnabled()
        speed.performTextClearance(); speed.performTextInput("p")
        assertNull(vm.state.value.runtime); assertEquals("100", vm.state.value.workspace!!.project.parameters["game_speed"])
        rule.onNodeWithContentDescription("設定一覧へ戻る").performClick()
        rule.onNodeWithContentDescription("設定一覧を閉じる").performClick()
        println("SETTINGS_UI catalog=100 warning routing invalid=999 rejected text p does not start play")
        clean(vm, id)
    }
    @Test fun syntheticStylusFingerPalmMouseKeyboardAndGestureCommit() {
        val vm = open(); val id = vm.state.value.workspace!!.project.id
        rule.runOnUiThread {
            val v = StageCanvasView(rule.activity); v.layout(0, 0, 800, 600); val w = Workspace(MasaoProject.blank(width = 100, height = 100), EditorSession(camera = Camera(10f, 10f), showMinimap = false))
            v.bind(w, emptyMap()); v.stylusDraw = true
            val commands = mutableListOf<EditCommand>(); val cameras = mutableListOf<Camera>(); val shortcuts = mutableListOf<String>(); var inspected: Cell? = null
            v.onCommand = { commands += it }; v.onCamera = { cameras += it }; v.onShortcut = { shortcuts += it }; v.onInspect = { inspected = it }
            val now = SystemClock.uptimeMillis()
            fun event(action: Int, tool: Int, x: Float, button: Int = 0) {
                val pp = MotionEvent.PointerProperties().apply { this.id = 0; toolType = tool }; val pc = MotionEvent.PointerCoords().apply { this.x = x; y = 120f; pressure = 1f }
                MotionEvent.obtain(now, now + 10, action, 1, arrayOf(pp), arrayOf(pc), 0, button, 1f, 1f, 0, 0, if (tool == MotionEvent.TOOL_TYPE_MOUSE) android.view.InputDevice.SOURCE_MOUSE else android.view.InputDevice.SOURCE_TOUCHSCREEN, 0).also { v.onTouchEvent(it); it.recycle() }
            }
            event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, 10f); event(MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_STYLUS, 180f)
            event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, 300f) // palm contact must not replace the pen stroke
            event(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_STYLUS, 220f); assertEquals(1, commands.size)
            event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, 300f); repeat(30) { event(MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_FINGER, 300f - it * 5) }
            assertTrue(cameras.isEmpty()); event(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_FINGER, 155f); assertEquals(1, cameras.size); assertEquals(1, commands.size)
            event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_MOUSE, 100f, MotionEvent.BUTTON_SECONDARY); event(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_MOUSE, 100f); assertNotNull(inspected); assertEquals(1, commands.size)
            event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_MOUSE, 250f, MotionEvent.BUTTON_TERTIARY); event(MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_MOUSE, 150f, MotionEvent.BUTTON_TERTIARY); event(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_MOUSE, 150f); assertEquals(2, cameras.size)
            v.onKeyDown(KeyEvent.KEYCODE_P, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_P)); v.onKeyDown(KeyEvent.KEYCODE_P, KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_P, 0, KeyEvent.META_SHIFT_ON)); assertEquals(listOf("play", "playHere"), shortcuts)
            fun wheel(delta: Float, meta: Int = 0) {
                val pp = MotionEvent.PointerProperties().apply { this.id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
                val pc = MotionEvent.PointerCoords().apply { x = 200f; y = 120f; setAxisValue(MotionEvent.AXIS_VSCROLL, delta) }
                MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_SCROLL, 1, arrayOf(pp), arrayOf(pc), meta, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0).also { assertTrue(v.onGenericMotionEvent(it)); it.recycle() }
                event(MotionEvent.ACTION_CANCEL, MotionEvent.TOOL_TYPE_MOUSE, 200f)
            }
            val beforeWheel = cameras.last(); wheel(-1f); assertEquals(beforeWheel.y + 2f, cameras.last().y, .001f)
            val beforeZoom = cameras.last(); wheel(1f, KeyEvent.META_CTRL_ON); assertTrue(cameras.last().zoom > beforeZoom.zoom)
            val beforeArrow = cameras.last(); v.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)); event(MotionEvent.ACTION_CANCEL, MotionEvent.TOOL_TYPE_MOUSE, 200f); assertEquals(beforeArrow.x + 1f, cameras.last().x, .001f)
            listOf(KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_4).forEach { v.onKeyDown(it, KeyEvent(KeyEvent.ACTION_DOWN, it)) }
            assertEquals(listOf("draw", "erase", "select", "pan"), shortcuts.takeLast(4))
            v.stylusDraw = false; v.onKeyDown(KeyEvent.KEYCODE_SPACE, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE))
            event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, 300f); event(MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_FINGER, 180f); event(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_FINGER, 180f); assertEquals(1, commands.size)
            assertTrue(v.onKeyUp(KeyEvent.KEYCODE_SPACE, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE)))
            event(MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_FINGER, 300f); event(MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_FINGER, 300f); assertEquals(2, commands.size)
            println("INPUT synthetic stylus/finger/palm/right+middle mouse/wheel/Ctrl-wheel/P/ShiftP/arrows/1-4/Space one gesture=one camera commit")
        }
        clean(vm, id)
    }
    @Test fun telemetryIsOffByDefaultAndBoundedWhenEnabled() {
        val vm = open(); val id = vm.state.value.workspace!!.project.id; val before = vm.state.value.workspace!!
        rule.runOnUiThread { vm.telemetry(false); vm.play() }; ready(vm); assertEquals("true", eval("typeof RuntimeTelemetry==='undefined'"))
        val offFrames = eval("window.__masaoStatus.frames").toLong(); val offStart = SystemClock.elapsedRealtime(); Thread.sleep(2000); val offDelta = eval("window.__masaoStatus.frames").toLong() - offFrames; val offMs = SystemClock.elapsedRealtime() - offStart
        rule.runOnUiThread { vm.stopPlay(); vm.telemetry(true); vm.play() }; ready(vm)
        val onFrames = eval("window.__masaoStatus.frames").toLong(); val onStart = SystemClock.elapsedRealtime(); Thread.sleep(2000); val onDelta = eval("window.__masaoStatus.frames").toLong() - onFrames
        assertEquals("true", eval("RuntimeTelemetry.samples.length>=5&&RuntimeTelemetry.samples.length<=128&&RuntimeTelemetry.samples.every(s=>Number.isFinite(s.t)&&s.stage===1&&Number.isFinite(s.x)&&Number.isFinite(s.y))"))
        assertFalse(RuntimeExport.json(before.project).contains("RuntimeTelemetry")); assertEquals(before, vm.state.value.workspace)
        println("TELEMETRY_FRAME_SAMPLE offFrames=$offDelta offMeasuredMs=$offMs onFrames=$onDelta onMeasuredMs=${SystemClock.elapsedRealtime()-onStart} sampleCount=${eval("RuntimeTelemetry.samples.length")}")
        rule.runOnUiThread { vm.telemetry(false) }; clean(vm, id)
    }
}
