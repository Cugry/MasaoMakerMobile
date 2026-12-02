package jp.masaomaker

import android.content.pm.ActivityInfo
import android.view.MotionEvent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import android.net.Uri

@RunWith(AndroidJUnit4::class)
class EditorDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    @Test fun rendererDoesNotPaintOutsideItsBounds() {
        rule.runOnUiThread {
            val view = StageCanvasView(rule.activity); view.layout(0, 0, 100, 100)
            view.bind(Workspace(MasaoProject.blank()), emptyMap())
            val bitmap = android.graphics.Bitmap.createBitmap(300, 300, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            assertEquals(0, bitmap.getPixel(200, 200))
            assertNotEquals(0, bitmap.getPixel(50, 50)); bitmap.recycle()
        }
    }
    @Test fun libraryRenameDuplicateDeleteAndReopen() {
        val vm = model(); rule.waitUntil(15_000) { !vm.state.value.loading }
        rule.runOnUiThread { vm.create("CRUD検証", 60, 30) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.title == "CRUD検証" }
        val id = vm.state.value.workspace!!.project.id
        rule.runOnUiThread { vm.execute(EditCommand.Parameter("日本語", null, "保持")); vm.save() }
        rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" }
        rule.runOnUiThread { vm.back(); vm.rename(id, "改名検証") }
        rule.waitUntil(15_000) { vm.state.value.index.any { it.id == id && it.title == "改名検証" } }
        val existingIds = vm.state.value.index.map { it.id }.toSet()
        val count = existingIds.size
        rule.runOnUiThread { vm.duplicate(id) }
        rule.waitUntil(15_000) { vm.state.value.index.size == count + 1 }
        val copy = vm.state.value.index.single { it.id !in existingIds && it.title == "改名検証 のコピー" }
        assertEquals("保持", ProjectRepository(File(rule.activity.filesDir, "projects")).load(copy.id).workspace.project.parameters["日本語"])
        rule.runOnUiThread { vm.open(id) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.id == id }
        assertEquals("保持", vm.state.value.workspace!!.project.parameters["日本語"])
        rule.runOnUiThread { vm.back(); vm.delete(id); vm.delete(copy.id) }
        rule.waitUntil(15_000) { vm.state.value.index.none { it.id == id || it.id == copy.id } }
    }
    @Test fun contentResolverJsonHtmlImportExportAndManualSave() {
        val vm = model(); rule.waitUntil(15_000) { !vm.state.value.loading }
        rule.runOnUiThread { vm.create("入出力_猫", 30, 30) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.title == "入出力_猫" }
        val project = vm.state.value.workspace!!.project
        val json = File(rule.activity.cacheDir, "端末入出力.json"); val html = File(rule.activity.cacheDir, "端末入出力.html")
        json.delete(); html.delete()
        rule.runOnUiThread { vm.export(project.id, Uri.fromFile(json), false) }
        rule.waitUntil(15_000) { vm.state.value.error?.startsWith("出力しました") == true }
        assertEquals(MasaoAdapter.exportObject(project), MasaoAdapter.exportObject(MasaoAdapter.import(json.readText())))
        rule.runOnUiThread { vm.dismissError(); vm.export(project.id, Uri.fromFile(html), true) }
        rule.waitUntil(15_000) { vm.state.value.error?.startsWith("出力しました") == true }
        assertEquals(MasaoAdapter.exportObject(project), MasaoAdapter.exportObject(MasaoAdapter.import(html.readText())))
        rule.runOnUiThread { vm.dismissError(); vm.import(Uri.fromFile(json)) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.id != project.id }
        val imported = vm.state.value.workspace!!.project
        assertEquals(MasaoAdapter.exportObject(project), MasaoAdapter.exportObject(imported))
        rule.runOnUiThread { vm.save() }
        rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" }
        rule.runOnUiThread { vm.back(); vm.delete(project.id); vm.delete(imported.id) }
        rule.waitUntil(15_000) { vm.state.value.index.none { it.id == project.id || it.id == imported.id } }
    }
    @Test fun strokePanPinchAndCancelHaveNoAccidentalPlacement() {
        rule.runOnUiThread {
            val workspace = Workspace(MasaoProject.blank(width = 180, height = 30), EditorSession(camera = Camera(y = 0f)))
            val view = StageCanvasView(rule.activity); view.layout(0, 0, 1000, 600); view.bind(workspace, emptyMap())
            val commands = mutableListOf<EditCommand>(); view.onCommand = { commands.add(it) }
            var camera = workspace.session.camera; view.onCamera = { camera = it }
            val now = android.os.SystemClock.uptimeMillis()
            fun one(action: Int, x: Float, y: Float) {
                MotionEvent.obtain(now, now + 10, action, x, y, 0).also { view.onTouchEvent(it); it.recycle() }
            }
            one(MotionEvent.ACTION_DOWN, 10f, 100f); one(MotionEvent.ACTION_UP, 10f, 100f)
            assertEquals(1, commands.size); assertEquals(1, (commands.single() as EditCommand.Tiles).changes.size)
            val placed = workspace.execute(commands.single())
            commands.clear(); view.bind(placed.copy(session = placed.session.copy(tool = Tool.ERASE)), emptyMap())
            one(MotionEvent.ACTION_DOWN, 10f, 100f); one(MotionEvent.ACTION_UP, 10f, 100f)
            assertEquals(EMPTY, (commands.single() as EditCommand.Tiles).changes.single().after)
            commands.clear(); view.bind(workspace.copy(session = workspace.session.copy(tool = Tool.PAN)), emptyMap())
            one(MotionEvent.ACTION_DOWN, 700f, 200f); one(MotionEvent.ACTION_MOVE, 300f, 200f); one(MotionEvent.ACTION_UP, 300f, 200f)
            assertTrue(commands.isEmpty()); assertTrue(camera.x > 0f)
            view.bind(workspace, emptyMap()); camera = workspace.session.camera
            one(MotionEvent.ACTION_DOWN, 10f, 100f); one(MotionEvent.ACTION_MOVE, 500f, 100f); one(MotionEvent.ACTION_UP, 500f, 100f)
            assertEquals(1, commands.size); assertTrue((commands[0] as EditCommand.Tiles).changes.size > 1)
            commands.clear()
            one(MotionEvent.ACTION_DOWN, 20f, 100f); one(MotionEvent.ACTION_MOVE, 300f, 100f); one(MotionEvent.ACTION_CANCEL, 300f, 100f)
            assertTrue(commands.isEmpty())
            fun two(action: Int, x1: Float, x2: Float) {
                val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER },
                    MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER })
                val coordinates = arrayOf(MotionEvent.PointerCoords().apply { x = x1; y = 200f; pressure = 1f; size = 1f },
                    MotionEvent.PointerCoords().apply { x = x2; y = 200f; pressure = 1f; size = 1f })
                MotionEvent.obtain(now, now + 20, action, 2, properties, coordinates, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0).also { view.onTouchEvent(it); it.recycle() }
            }
            one(MotionEvent.ACTION_DOWN, 200f, 200f)
            // Start a draft before the second pointer: the draft must be discarded.
            one(MotionEvent.ACTION_MOVE, 250f, 200f)
            two(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 250f, 450f)
            two(MotionEvent.ACTION_MOVE, 150f, 550f)
            two(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 150f, 550f)
            one(MotionEvent.ACTION_UP, 150f, 200f)
            assertTrue(commands.isEmpty()); assertTrue(camera.zoom > 1f)
        }
    }
    @Test fun rotationAndActivityRecreationKeepDocumentCameraAndUndo() {
        val vm = model()
        rule.waitUntil(15_000) { !vm.state.value.loading }
        rule.runOnUiThread { vm.create("端末検証_日本語", 180, 30) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.title == "端末検証_日本語" }
        rule.runOnUiThread {
            val w = vm.state.value.workspace!!
            val stroke = Stroke(0, 0, w.project.stages[0].layers[0], TileCode.Number(97)); stroke.line(Cell(2, 28), Cell(101, 28))
            vm.execute(stroke.command()!!); vm.camera(Camera(10f, 8f, 1.75f)); vm.select(TileCode.Number(57)); vm.save()
        }
        rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" }
        val before = vm.state.value.workspace!!
        rule.runOnUiThread { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitForIdle()
        assertEquals(before, model().state.value.workspace)
        rule.activityRule.scenario.recreate(); rule.waitForIdle()
        assertEquals(before, model().state.value.workspace)
        rule.runOnUiThread { model().back() }
        rule.waitForIdle()
    }
}
