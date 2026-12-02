package jp.masaomaker

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class Phase5DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun web(v: android.view.View): WebView? = if (v is WebView) v else if (v is android.view.ViewGroup)
        (0 until v.childCount).firstNotNullOfOrNull { web(v.getChildAt(it)) } else null
    private fun canvas(v: android.view.View): StageCanvasView? = if (v is StageCanvasView) v else if (v is android.view.ViewGroup)
        (0 until v.childCount).firstNotNullOfOrNull { canvas(v.getChildAt(it)) } else null
    private fun eval(js: String): String {
        val done = CountDownLatch(1); var result = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js) { result = it; done.countDown() } }
        assertTrue(done.await(5, TimeUnit.SECONDS)); return result
    }
    private fun open(): EditorViewModel {
        val vm = ViewModelProvider(rule.activity)[EditorViewModel::class.java]; rule.waitUntil(30_000) { !vm.state.value.loading }
        val title = "Phase5検証 ${System.nanoTime()}"
        rule.runOnUiThread { vm.dismissError(); vm.create(title, 80, 30) }
        rule.waitUntil(30_000) { vm.state.value.workspace?.project?.title == title && vm.state.value.sprites.isNotEmpty() }
        rule.runOnUiThread {
            val ground = Stroke(0, 0, vm.state.value.workspace!!.project.stages[0].layers[0], TileCode.Number(97))
            ground.line(Cell(0, 29), Cell(79, 29)); vm.execute(ground.command()!!)
            vm.execute(EditCommand.Tiles(0, 0, listOf(CellChange(Cell(2, 28), EMPTY, TileCode.Number(65)), CellChange(Cell(8, 28), EMPTY, TileCode.Number(53))) +
                (14..21).map { CellChange(Cell(it, 27), EMPTY, TileCode.Number(97)) }))
            vm.constructionParameter("time_max", "0"); vm.constructionParameter("game_speed", "16")
        }
        rule.waitUntil(30_000) { vm.state.value.saveStatus == "保存済み" }
        return vm
    }
    private fun play(vm: EditorViewModel, start: Cell? = null) {
        rule.runOnUiThread { vm.telemetry(true); if (start == null) vm.play() else vm.playFromHere(start) }
        rule.waitUntil(30_000) { vm.state.value.runtime?.ready == true }
    }
    private fun stop(vm: EditorViewModel, count: Int): TraceSession {
        rule.runOnUiThread { vm.stopPlay() }
        rule.waitUntil(30_000) { vm.state.value.runtime == null && vm.state.value.analysis.sessions.size == count && !vm.state.value.analysis.deriving && vm.state.value.analysis.statuses.size == count }
        assertTrue(vm.state.value.analysis.errors.toString(), vm.state.value.analysis.errors.isEmpty())
        return vm.state.value.analysis.sessions.first()
    }
    private fun awaitPhysics(vm: EditorViewModel) = rule.waitUntil(30_000) { !vm.state.value.analysis.deriving && vm.state.value.analysis.physics != null }
    private fun clean(vm: EditorViewModel) {
        val id = vm.state.value.workspace!!.project.id
        if (vm.state.value.runtime != null) {
            val recording = vm.state.value.runtime?.plan?.trace != null
            val expected = vm.state.value.analysis.sessions.size + 1
            rule.runOnUiThread { vm.stopPlay() }
            rule.waitUntil(30_000) { vm.state.value.runtime == null && (!recording || vm.state.value.analysis.sessions.size >= expected) }
        }
        rule.runOnUiThread { vm.telemetry(false); vm.back(); vm.delete(id) }; rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
        assertFalse(File(rule.activity.filesDir, "analysis/$id").exists())
    }
    private fun screenshot(name: String) {
        val dir = File(rule.activity.getExternalFilesDir(null), "phase5-screens").apply { mkdirs() }
        Thread.sleep(350)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
    @Test fun realHazardDeathsExposureRevisionFilterUndoAndPfhAreSeparate() {
        val vm = open(); val before = vm.state.value.workspace!!.project; val public = RuntimeExport.json(before)
        try {
        play(vm); eval("game.__mc.masaoJSSAppletEmulator.pressRight2()")
        rule.waitUntil(8000) { eval("RuntimeTelemetry.events.some(e=>e[1]==='Death')||game.__mc.mp.co_j.c>=200") == "true" }
        Thread.sleep(180); val trace = stop(vm, 1); assertTrue("hazard did not produce a death", trace.deaths >= 1)
        rule.runOnUiThread { vm.analysis { it.copy(lab = true, predicted = true, reachability = true, danger = true, selection = "All") } }
        awaitPhysics(vm)
        val area = vm.state.value.analysis.dangerAreas.first { it.deaths > 0 }
        assertTrue(area.estimatedAttempts >= area.deaths); assertNotNull(area.estimatedRatio); assertFalse(area.sufficient)
        println("PHASE5_REAL_DANGER deaths=${area.deaths} exposure=${area.estimatedAttempts} ratio=${area.estimatedRatio} dwellMs=${area.dwellMs} sessions=${area.sessions} observed=true")
        assertEquals(public, RuntimeExport.json(vm.state.value.workspace!!.project))
        rule.runOnUiThread { vm.execute(EditCommand.Tiles(0, 0, listOf(CellChange(Cell(50, 28), EMPTY, TileCode.Number(97))))) }
        awaitPhysics(vm); assertEquals(RevisionStatus.Historical, vm.state.value.analysis.statuses[trace.id])
        rule.runOnUiThread { vm.analysis { it.copy(revisionFilter = RevisionFilter.CurrentOnly) } }; awaitPhysics(vm)
        assertTrue(vm.state.value.analysis.overlay.sessionIds.isEmpty()); assertTrue(vm.state.value.analysis.dangerAreas.isEmpty())
        rule.runOnUiThread { vm.undo() }; rule.waitUntil(30_000) { vm.state.value.analysis.statuses[trace.id] == RevisionStatus.Current && !vm.state.value.analysis.deriving }
        assertEquals(before.stages, vm.state.value.workspace!!.project.stages)
        assertEquals(setOf(trace.id), vm.state.value.analysis.overlay.sessionIds)
        rule.runOnUiThread { vm.redo() }; rule.waitUntil(30_000) { vm.state.value.analysis.statuses[trace.id] == RevisionStatus.Historical && !vm.state.value.analysis.deriving }
        play(vm, Cell(30, 28)); Thread.sleep(250); stop(vm, 2)
        val state = vm.state.value.analysis
        assertEquals(RevisionStatus.Current, state.statuses[state.sessions.first().id])
        assertEquals(TraceLaunchMode.PlayFromHere, state.sessions.first().launchMode)
        assertEquals(2, state.comparisons.size); assertTrue(state.comparisons.any { it.status == RevisionStatus.Historical })
        } finally { clean(vm) }
    }
    @Test fun labUiPredictedOverlayInspectionCancelAndActivityRecreationRemainPure() {
        val vm = open(); val p = vm.state.value.workspace!!.project; val exported = RuntimeExport.json(p)
        try {
        rule.runOnUiThread { vm.analysis { it.copy(panel = true, lab = true, predicted = true, reachability = true, inspectMode = true) } }
        awaitPhysics(vm)
        // Wait for the compact sheet's opening animation before asking LazyColumn to scroll.
        rule.waitForIdle(); Thread.sleep(400)
        rule.onNodeWithContentDescription("解析リスト").performScrollToNode(hasText("Physics Lab")); rule.waitForIdle()
        screenshot("lab-panel"); rule.onNodeWithText("Physics Lab").assertIsDisplayed()
        rule.runOnUiThread { vm.analysis { it.copy(panel = false) }; vm.camera(Camera(0f, 18f, 1f)) }
        rule.waitForIdle()
        if (rule.activity.resources.configuration.screenWidthDp < 1000) rule.onNodeWithContentDescription("解析リスト").assertDoesNotExist()
        screenshot("prediction-overlay")
        rule.runOnUiThread {
            val view = canvas(rule.activity.window.decorView)!!; val t = SystemClock.uptimeMillis()
            MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 150f, 150f, 0).let { view.dispatchTouchEvent(it); it.recycle() }
            MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, 150f, 150f, 0).let { view.dispatchTouchEvent(it); it.recycle() }
        }
        awaitPhysics(vm); assertEquals(p, vm.state.value.workspace!!.project)
        rule.runOnUiThread { vm.analysis { it.copy(request = JumpRequest(TracePoint(16.5f, 26.5f), JumpInput.Standing)) } }; awaitPhysics(vm)
        assertEquals(JumpInput.Standing, vm.state.value.analysis.physics!!.prediction!!.request.input)
        rule.activityRule.scenario.recreate(); rule.waitForIdle()
        assertEquals(p, vm.state.value.workspace!!.project); assertEquals(exported, RuntimeExport.json(vm.state.value.workspace!!.project))
        rule.runOnUiThread { vm.cancelAnalysis() }
        assertNull(vm.state.value.analysis.physics); assertFalse(vm.state.value.analysis.deriving); assertFalse(vm.state.value.analysis.predicted)
        rule.runOnUiThread { vm.analysis { it.copy(lab = true) }; vm.constructionParameter("j_add_tokugi", "7") }; awaitPhysics(vm)
        assertFalse(vm.state.value.analysis.physics!!.context.supported)
        assertEquals(PhysicsConfidence.Unsupported, vm.state.value.analysis.physics!!.prediction!!.confidence)
        } finally { clean(vm) }
    }
}
