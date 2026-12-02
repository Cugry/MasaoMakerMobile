package jp.masaomaker

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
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
import java.util.concurrent.atomic.AtomicReference

class Phase2DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun create(width: Int = 60, height: Int = 30): EditorViewModel {
        val vm = model(); rule.waitUntil(20_000) { !vm.state.value.loading }
        val title = "Phase2 ${System.nanoTime()}"; rule.runOnUiThread { vm.dismissError(); vm.create(title, width, height) }
        rule.waitUntil(20_000) { vm.state.value.workspace?.project?.title == title }; return vm
    }
    private fun saved(vm: EditorViewModel) { rule.waitUntil(30_000) { !vm.state.value.busy && vm.state.value.saveStatus == "保存済み" || vm.state.value.error != null }; assertNull(vm.state.value.error) }
    private fun cleanup(vm: EditorViewModel, vararg ids: String) { rule.runOnUiThread { vm.stopPlay(); vm.dismissError(); vm.back(); ids.forEach(vm::delete) }; rule.waitUntil(20_000) { vm.state.value.index.none { it.id in ids } } }
    private fun image(name: String, width: Int, height: Int, color: Int): File {
        val file = File(rule.activity.cacheDir, name); val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }; bitmap.recycle(); return file
    }
    @Test fun archiveExportDeleteImportRestoresMultistageMetadataAndLocalImages() {
        val vm = create(); val initialId = vm.state.value.workspace!!.project.id
        val base = vm.state.value.workspace!!.project
        val project = base.copy(stages = base.stages + base.stages, runtimeExtra = buildJsonObject { put("future", "保持") },
            advancedExtra = buildJsonObject { put("customParts", buildJsonObject { put("custom", buildJsonObject { put("extends", 5100) }) }) }, parameters = base.parameters + ("unknown_param" to "猫"))
        val json = File(rule.activity.cacheDir, "archive-input.json").apply { writeText(MasaoAdapter.export(project)) }
        rule.runOnUiThread { vm.import(Uri.fromFile(json)) }; rule.waitUntil(20_000) { vm.state.value.workspace?.project?.id != initialId }
        val originalId = vm.state.value.workspace!!.project.id
        val main = image("local-main.png", 320, 800, Color.BLUE); val background = image("local-bg.png", 512, 512, Color.MAGENTA); val title = image("local-title.png", 16, 16, Color.GREEN)
        rule.runOnUiThread { vm.importSprite(Uri.fromFile(main)) }; rule.waitUntil(20_000) { vm.state.value.workspace!!.project.stages[0].layers[0].editorAsset != null }; saved(vm)
        rule.runOnUiThread { vm.addBackgroundLayer() }; rule.waitUntil(20_000) { vm.state.value.workspace!!.session.layer == 1 }
        rule.runOnUiThread { vm.importSprite(Uri.fromFile(background)) }; rule.waitUntil(20_000) { vm.state.value.sprites["0-1"]?.getPixel(10, 10) == Color.MAGENTA }; saved(vm)
        rule.runOnUiThread { vm.importProjectImage(Uri.fromFile(title)) }; rule.waitUntil(20_000) { vm.state.value.workspace!!.project.localAssets.isNotEmpty() }; saved(vm)
        rule.runOnUiThread { vm.rectangle(CellRect(2, 2, 3, 2)); vm.selection(CellRect(2, 2, 3, 2)); vm.camera(Camera(3f, 4f, 1.5f)); vm.opacity(.4f) }; saved(vm)
        val before = vm.state.value.workspace!!; val archive = File(rule.activity.cacheDir, "complete.masao-project").apply { delete() }
        rule.runOnUiThread { vm.exportArchive(originalId, Uri.fromFile(archive)) }; rule.waitUntil(20_000) { vm.state.value.error?.contains("Archiveを出力") == true }
        cleanup(vm, originalId, initialId); assertFalse(File(rule.activity.filesDir, "projects/$originalId.json").exists())
        rule.runOnUiThread { vm.importArchive(Uri.fromFile(archive)) }; rule.waitUntil(20_000) { vm.state.value.workspace != null && !vm.state.value.loading }; saved(vm)
        val after = vm.state.value.workspace!!; assertNotEquals(originalId, after.project.id)
        assertEquals(before.copy(project = before.project.copy(id = after.project.id)), after)
        rule.waitUntil(20_000) { vm.state.value.sprites["0-1"]?.getPixel(10, 10) == Color.MAGENTA }
        assertEquals(Color.BLUE, vm.state.value.sprites.getValue("0-0").getPixel(10, 10)); assertTrue(SpriteFiles.asset(rule.activity, after.project, after.project.localAssets.values.single()).isFile)
        println("ARCHIVE_DEVICE_ROUNDTRIP all stages, layers, unknown, customParts, selection, opacity, sprites, local images")
        cleanup(vm, after.project.id)
    }
    @Test fun rangeToolsCommitOnUpCancelAndKeyboardClipboard() {
        val vm = create(); val id = vm.state.value.workspace!!.project.id
        rule.runOnUiThread {
            val w = vm.state.value.workspace!!; val view = StageCanvasView(rule.activity); view.layout(0, 0, 1000, 600)
            var current = w.copy(session = w.session.copy(camera = Camera(0f, 0f, 1f), tool = Tool.RECTANGLE, showMinimap = false)); view.bind(current, emptyMap())
            var rect: CellRect? = null; var selected: CellRect? = null; var moved: Cell? = null
            view.onRectangle = { rect = it }; view.onSelection = { selected = it }; view.onMove = { moved = it }
            val size = 32f * rule.activity.resources.displayMetrics.density; val now = SystemClock.uptimeMillis()
            fun one(action: Int, x: Float, y: Float) { MotionEvent.obtain(now, now+10, action, x, y, 0).also { view.onTouchEvent(it); it.recycle() } }
            one(MotionEvent.ACTION_DOWN, size*1.2f, size*1.2f); one(MotionEvent.ACTION_MOVE, size*3.2f, size*2.2f); assertNull(rect)
            one(MotionEvent.ACTION_UP, size*3.2f, size*2.2f); assertEquals(CellRect(1, 1, 3, 2), rect)
            rect = null; one(MotionEvent.ACTION_DOWN, size, size); one(MotionEvent.ACTION_MOVE, size*4, size*3); one(MotionEvent.ACTION_CANCEL, size*4, size*3); assertNull(rect)
            current = current.copy(session = current.session.copy(tool = Tool.SELECT)); view.bind(current, emptyMap())
            one(MotionEvent.ACTION_DOWN, size*1.2f, size*1.2f); one(MotionEvent.ACTION_UP, size*1.2f, size*1.2f); assertEquals(CellRect(1, 1, 1, 1), selected)
            current = current.copy(session = current.session.copy(tool = Tool.MOVE, selection = CellRect(1, 1, 3, 2))); view.bind(current, emptyMap())
            one(MotionEvent.ACTION_DOWN, size*1.2f, size*1.2f); one(MotionEvent.ACTION_MOVE, size*3.2f, size*2.2f); one(MotionEvent.ACTION_UP, size*3.2f, size*2.2f); assertEquals(Cell(3, 2), moved)
            val shortcuts = mutableListOf<String>(); view.onShortcut = { shortcuts += it }
            listOf(KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_V).forEach { code -> view.onKeyDown(code, KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, KeyEvent.META_CTRL_ON)) }
            view.onKeyDown(KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_FORWARD_DEL))
            assertEquals(listOf("copy", "cut", "paste", "delete"), shortcuts)
            vm.rectangle(CellRect(1, 1, 3, 2)); vm.selection(CellRect(1, 1, 3, 2))
        }; saved(vm)
        rule.runOnUiThread { vm.copySelection(true) }; rule.waitUntil(20_000) { vm.state.value.clipboard != null && !vm.state.value.busy && vm.state.value.workspace!!.project.stages[0].layers[0][Cell(1, 1)] == EMPTY }; saved(vm)
        rule.runOnUiThread { vm.paste(Cell(4, 4)) }; saved(vm); assertEquals(TileCode.Number(97), vm.state.value.workspace!!.project.stages[0].layers[0][Cell(6, 5)])
        rule.runOnUiThread { vm.undo() }; saved(vm); assertEquals(EMPTY, vm.state.value.workspace!!.project.stages[0].layers[0][Cell(6, 5)])
        cleanup(vm, id)
    }
    @Test fun localSpriteRuntimeControlsBackAndMissingAssetErrors() {
        val vm = create(); val id = vm.state.value.workspace!!.project.id
        val file = File(rule.activity.cacheDir, "runtime-pattern.gif").apply { outputStream().use { out -> rule.activity.assets.open("masao/pattern.gif").use { it.copyTo(out) } } }
        rule.runOnUiThread { vm.importSprite(Uri.fromFile(file)) }; rule.waitUntil(20_000) { vm.state.value.workspace!!.project.stages[0].layers[0].editorAsset != null }; saved(vm)
        val reservedName = File(rule.activity.cacheDir, "CanvasMasao.js").apply { file.copyTo(this, overwrite = true) }
        rule.runOnUiThread { vm.importProjectImage(Uri.fromFile(reservedName)) }
        rule.waitUntil(20_000) { "CanvasMasao.js" in vm.state.value.workspace!!.project.localAssets }; saved(vm)
        rule.runOnUiThread {
            vm.rectangle(CellRect(0, 29, 60, 1))
        }; saved(vm)
        rule.runOnUiThread { vm.execute(EditCommand.Tiles(0, 0, listOf(CellChange(Cell(1, 28), EMPTY, TileCode.Number(65)), CellChange(Cell(58, 28), EMPTY, TileCode.Number(56))))); vm.selection(CellRect(2, 20, 3, 4)); vm.tool(Tool.SELECT); vm.save() }; saved(vm)
        val before = vm.state.value.workspace!!
        rule.runOnUiThread { vm.play() }; rule.waitUntil(25_000) { vm.state.value.runtime?.ready == true || vm.state.value.runtime?.failures?.isNotEmpty() == true }; assertTrue(vm.state.value.runtime.toString(), vm.state.value.runtime!!.ready); assertTrue(vm.state.value.runtime!!.failures.isEmpty())
        fun web(view: View): WebView? = if (view is WebView) view else if (view is ViewGroup) (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
        val response = AtomicReference<String?>(); val button = AtomicReference<String?>()
        val version = AtomicReference<String?>()
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript("CanvasMasao.version", version::set) }
        rule.waitUntil(5000) { version.get() != null }; assertEquals("\"v5.6.3\"", version.get())
        val location = IntArray(2); var webWidth = 0
        rule.runOnUiThread { val view = web(rule.activity.window.decorView)!!; view.getLocationOnScreen(location); webWidth = view.width
            view.evaluateJavascript("window.__beforeX=game.__mc.mp.co_j.x;var r=document.querySelector('button[data-key=\"39\"]').getBoundingClientRect();JSON.stringify({x:r.left+r.width/2,y:r.top+r.height/2,width:innerWidth})", button::set) }
        rule.waitUntil(5000) { button.get() != null }
        val coordinates = Json.parseToJsonElement(Json.parseToJsonElement(button.get()!!).jsonPrimitive.content).jsonObject
        val factor = webWidth / coordinates.getValue("width").jsonPrimitive.float
        val sx = location[0] + coordinates.getValue("x").jsonPrimitive.float * factor; val sy = location[1] + coordinates.getValue("y").jsonPrimitive.float * factor
        val downTime = SystemClock.uptimeMillis()
        fun inject(action: Int) { MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, sx, sy, 0).also { it.source = android.view.InputDevice.SOURCE_TOUCHSCREEN; assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(it, true)); it.recycle() } }
        inject(MotionEvent.ACTION_DOWN); SystemClock.sleep(500); inject(MotionEvent.ACTION_UP)
        rule.waitUntil(5000) { response.get() == "true" || run { rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript("game.__mc.mp.co_j.x>window.__beforeX", response::set) }; false } }
        assertEquals("true", response.get())
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitUntil(5000) { vm.state.value.runtime == null }; assertEquals(before, vm.state.value.workspace)
        rule.runOnUiThread { vm.parameter("filename_title", "missing-title.gif"); vm.play() }; rule.waitUntil(25_000) { vm.state.value.runtime?.failures?.any { it.kind == RuntimeErrorKind.MISSING_ASSET } == true }
        rule.runOnUiThread { vm.stopPlay(); vm.undo() }; saved(vm); rule.runOnUiThread { vm.play() }; rule.waitUntil(25_000) { vm.state.value.runtime?.ready == true }; assertTrue(vm.state.value.runtime!!.failures.isEmpty())
        println("LOCAL_RUNTIME_DEVICE controls moved player; Android Back preserved selection/history; missing asset classified; restart ready")
        cleanup(vm, id)
    }
    @Test fun tabletThreePaneRotationRecreationAndTypedRawUndoSynchronization() {
        val vm = create(); val id = vm.state.value.workspace!!.project.id
        rule.runOnUiThread { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; vm.selection(CellRect(1, 1, 2, 2)); vm.parameter("game_speed", "100"); vm.tool(Tool.MOVE); vm.save() }; saved(vm)
        rule.waitForIdle(); val before = vm.state.value.workspace!!
        val dp = rule.activity.resources.configuration.screenWidthDp
        if (dp >= 1000) { rule.onNodeWithContentDescription("Inspectorパネル").assertExists(); rule.onNodeWithContentDescription("パーツパネル").assertExists() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bitmap ->
            File(rule.activity.getExternalFilesDir(null), "phase2-landscape.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        }
        rule.activityRule.scenario.recreate(); rule.waitForIdle(); assertEquals(before, model().state.value.workspace)
        rule.runOnUiThread { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }; rule.waitForIdle(); assertEquals(before, model().state.value.workspace)
        rule.runOnUiThread { model().undo() }; saved(model()); assertNull(model().state.value.workspace!!.project.parameters["game_speed"])
        rule.runOnUiThread { model().redo() }; saved(model()); assertEquals("100", model().state.value.workspace!!.project.parameters["game_speed"])
        println("ADAPTIVE_DEVICE landscapeWidthDp=$dp; rotation/recreation/session selection preserved")
        cleanup(model(), id)
    }
    @Test fun invalidArchiveAndUntrustedExtensionPreserveExistingProjects() {
        val vm = create(); val id = vm.state.value.workspace!!.project.id; val before = vm.state.value.workspace!!
        val bytes = java.io.ByteArrayOutputStream(); val image = File(rule.activity.cacheDir, "broken.png").apply { writeText("not an image") }
        val layer = before.project.stages[0].layers[0].copy(editorAsset = "broken")
        val archiveWorkspace = before.copy(project = before.project.replaceLayer(0, 0, layer))
        ProjectArchive.write(archiveWorkspace, mapOf("broken.png" to image), bytes)
        val archive = File(rule.activity.cacheDir, "broken.masao-project").apply { writeBytes(bytes.toByteArray()) }
        val indexBefore = vm.state.value.index.map { it.id }.toSet(); val filesBefore = File(rule.activity.filesDir, "sprites").listFiles().orEmpty().map { it.name }.toSet()
        rule.runOnUiThread { vm.importArchive(Uri.fromFile(archive)) }; rule.waitUntil(20_000) { vm.state.value.error != null }
        assertEquals(before, vm.state.value.workspace); assertEquals(indexBefore, vm.state.value.index.map { it.id }.toSet()); assertEquals(filesBefore, File(rule.activity.filesDir, "sprites").listFiles().orEmpty().map { it.name }.toSet())
        val imported = File(rule.activity.cacheDir, "untrusted.json").apply { writeText(MasaoAdapter.export(before.project.copy(runtimeExtra = buildJsonObject { put("extensions", "evil.js") }))) }
        rule.runOnUiThread { vm.dismissError(); vm.import(Uri.fromFile(imported)) }; rule.waitUntil(20_000) { vm.state.value.workspace?.project?.id != id }
        val unsupported = vm.state.value.workspace!!
        rule.runOnUiThread { vm.play() }; rule.waitUntil(20_000) { vm.state.value.runtime?.failures?.isNotEmpty() == true }
        assertEquals(RuntimeErrorKind.UNSUPPORTED_FEATURE, vm.state.value.runtime!!.failures.single().kind)
        rule.runOnUiThread { vm.stopPlay() }; assertEquals(unsupported, vm.state.value.workspace)
        cleanup(vm, id, unsupported.project.id)
    }
}
