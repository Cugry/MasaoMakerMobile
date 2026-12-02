package jp.masaomaker

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Debug
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import android.net.Uri

/** Device measurements, not an fps guarantee. Operations execute through the production ViewModel. */
class Phase2PerformanceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun largeStageEditingRenderingAndHistoryMemory() {
        val vm = ViewModelProvider(rule.activity)[EditorViewModel::class.java]; rule.waitUntil(20_000) { !vm.state.value.loading }
        val p = MasaoProject.blank("Performance ${System.nanoTime()}", 1000, 200)
        val stage = p.stages[0]; val fixture = p.copy(stages = listOf(stage.copy(layers = stage.layers + MapLayer(LayerKind.MAPCHIP, stage.layers[0].rows))))
        val file = File(rule.activity.cacheDir, "performance.json").apply { writeText(MasaoAdapter.export(fixture)) }
        val previousId = vm.state.value.workspace?.project?.id
        rule.runOnUiThread { vm.dismissError(); vm.import(Uri.fromFile(file)); rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitUntil(30_000) { vm.state.value.workspace?.project?.id != previousId && vm.state.value.workspace?.project?.stages?.get(0)?.width == 1000 && !vm.state.value.loading }
        val id = vm.state.value.workspace!!.project.id
        val beforePss = Debug.getPss(); val beforeGc = Debug.getRuntimeStats()["art.gc.gc-count"]
        println("PERF_DEVICE ${android.os.Build.MODEL} sdk=${android.os.Build.VERSION.SDK_INT} display=${rule.activity.resources.displayMetrics.widthPixels}x${rule.activity.resources.displayMetrics.heightPixels} stage=1000x200x2 beforePssKb=$beforePss gc=$beforeGc")
        fun operation(name: String, action: () -> Unit) {
            val start = SystemClock.elapsedRealtime(); rule.runOnUiThread(action)
            rule.waitUntil(60_000) { !vm.state.value.busy || vm.state.value.error != null }; assertNull(vm.state.value.error)
            println("PERF_OPERATION $name commandCommitMs=${SystemClock.elapsedRealtime()-start} pssKb=${Debug.getPss()} first=${vm.state.value.workspace!!.project.stages[0].layers[0].rows[3][0]}")
        }
        operation("fill200000") { vm.fill(Cell(0, 0)) }
        assertEquals(TileCode.Number(97), vm.state.value.workspace!!.project.stages[0].layers[0].rows[3][0])
        operation("rectangle60000") { vm.select(TileCode.Number(69)); vm.rectangle(CellRect(0, 0, 600, 100)) }
        operation("flip100000") { vm.selection(CellRect(0, 0, 1000, 100)); vm.flipSelection(true) }
        operation("move100000") { vm.moveSelection(Cell(0, 100)) }
        val copyStart = SystemClock.elapsedRealtime(); rule.runOnUiThread { vm.copySelection() }; rule.waitUntil(30_000) { vm.state.value.clipboard != null }
        println("PERF_OPERATION copy100000 elapsedMs=${SystemClock.elapsedRealtime()-copyStart}")
        operation("paste100000") { vm.paste(Cell(0, 0)) }
        val undoStart = SystemClock.elapsedRealtime(); rule.runOnUiThread { vm.undo() }; rule.waitUntil(30_000) { !vm.state.value.busy }; rule.runOnUiThread { vm.redo() }; rule.waitUntil(30_000) { !vm.state.value.busy }; println("PERF_OPERATION undoRedo elapsedMs=${SystemClock.elapsedRealtime()-undoStart}")
        val minimapStart = SystemClock.elapsedRealtime(); val overview = Overviews.create(vm.state.value.workspace!!.project.stages[0]); assertEquals(8000, overview.colors.size)
        println("PERF_OPERATION overview400000 elapsedMs=${SystemClock.elapsedRealtime()-minimapStart}")
        rule.runOnUiThread {
            val view = StageCanvasView(rule.activity); view.layout(0, 0, 1280, 800)
            val w = vm.state.value.workspace!!.copy(session = vm.state.value.workspace!!.session.copy(camera = Camera(0f, 0f, .5f), showMinimap = false))
            view.bind(w, vm.state.value.sprites); val bitmap = Bitmap.createBitmap(1280, 800, Bitmap.Config.ARGB_8888); val canvas = android.graphics.Canvas(bitmap)
            val times = mutableListOf<Double>()
            repeat(60) { i -> view.bind(w.copy(session = w.session.copy(camera = Camera(i.toFloat(), 0f, .5f))), vm.state.value.sprites); val start = System.nanoTime(); view.draw(canvas); times += (System.nanoTime()-start)/1_000_000.0 }
            times.sort(); println("PERF_DRAW software1280x800 visibleCells avgMs=${times.average()} p50Ms=${times[30]} p95Ms=${times[57]} maxMs=${times.last()}")
            val commands = mutableListOf<EditCommand>(); view.onCommand = { commands += it }
            view.bind(w.copy(session = w.session.copy(tool = Tool.DRAW)), vm.state.value.sprites)
            println("PERF_INPUT_CONTEXT ${runCatching { view.javaClass.declaredMethods.first { it.name.startsWith("inputDiagnostic") }.invoke(view) }.getOrDefault("v0.2.0 baseline")}")
            val now = SystemClock.uptimeMillis(); fun event(action: Int, x: Float) { MotionEvent.obtain(now, now+10, action, x, 120f, 0).also { view.onTouchEvent(it); it.recycle() } }
            val start = System.nanoTime(); event(MotionEvent.ACTION_DOWN, 10f); repeat(30) { event(MotionEvent.ACTION_MOVE, 10f+it*35) }; event(MotionEvent.ACTION_UP, 1050f)
            println("PERF_INPUT stroke30Moves elapsedMs=${(System.nanoTime()-start)/1_000_000.0} commands=${commands.size}"); assertEquals(1, commands.size)
            bitmap.recycle()
        }
        rule.waitUntil(60_000) { vm.state.value.saveStatus == "保存済み" || vm.state.value.error != null }; assertNull(vm.state.value.error)
        val history = vm.state.value.workspace!!.session.history
        println("PERF_MEMORY afterPssKb=${Debug.getPss()} nativeHeapBytes=${Debug.getNativeHeapAllocatedSize()} gc=${Debug.getRuntimeStats()["art.gc.gc-count"]} historyCommands=${history.undo.size} historyCells=${history.undo.filterIsInstance<EditCommand.Tiles>().sumOf { it.changes.size }}")
        rule.runOnUiThread { vm.camera(Camera(0f, 0f, .5f)); vm.tool(Tool.PAN); vm.save() }; rule.waitUntil(60_000) { vm.state.value.saveStatus == "保存済み" }
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("keepPerformanceFixture") != null) return
        rule.runOnUiThread { vm.back(); vm.delete(id) }; rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
    }
}
