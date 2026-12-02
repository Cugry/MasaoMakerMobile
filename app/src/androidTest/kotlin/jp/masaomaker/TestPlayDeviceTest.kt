package jp.masaomaker

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TestPlayDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun web(view: android.view.View): android.webkit.WebView? = if (view is android.webkit.WebView) view else if (view is android.view.ViewGroup) (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
    private fun waitForVisibleGame() {
        val result = java.util.concurrent.atomic.AtomicReference<String?>()
        try { rule.waitUntil(10_000) {
            val previous = result.getAndSet(null)
            rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript("(()=>{let c=document.querySelector('#game>canvas'),d=c.getContext('2d').getImageData(0,0,c.width,c.height).data,s=new Set(),n=0;for(let i=0;i<d.length;i+=256){if(d[i+3]>0)n++;s.add((d[i]<<16)|(d[i+1]<<8)|d[i+2])}return game.__mc.mp.ml_mode===100&&n>100&&s.size>3&&c.getBoundingClientRect().height>100})()", result::set) }
            previous == "true"
        } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val diagnostic = java.util.concurrent.atomic.AtomicReference<String?>()
            rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript("JSON.stringify((()=>{let c=document.querySelector('#game>canvas'),r=c.getBoundingClientRect(),m=game.__mc;function stats(c){let d=c.getContext('2d').getImageData(0,0,c.width,c.height).data,s=new Set(),n=0;for(let i=0;i<d.length;i+=256){if(d[i+3]>0)n++;s.add((d[i]<<16)|(d[i+1]<<8)|d[i+2])}return {n,colors:s.size,w:c.width,h:c.height}}return {main:stats(c),app:stats(m.__appimg._dat),os:stats(m.gg.os_img._dat),rect:[r.x,r.y,r.width,r.height],style:getComputedStyle(c).display,lock:m.mp.draw_lock_f,mode:m.getMode(),init:m.th_jm,status:window.__masaoStatus}})())", diagnostic::set) }
            rule.waitUntil(5000) { diagnostic.get() != null }
            fail("Runtime draw diagnostics: ${diagnostic.get()}")
        }
        val drawn = java.util.concurrent.atomic.AtomicBoolean()
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.postVisualStateCallback(1, object : android.webkit.WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) { drawn.set(true) }
        }) }
        rule.waitUntil(5000) { drawn.get() }; rule.waitForIdle()
        println("TEST_PLAY_RENDERED_CANVAS opaque pixels, multiple colors, visible bounds, compositor confirmed")
    }
    @Test fun knownStageRunsRestartsAndReturnsWithoutEditingStateLoss() {
        val vm = model(); rule.waitUntil(15_000) { !vm.state.value.loading }
        val title = "Phase2 Test Play ${System.nanoTime()}"
        rule.runOnUiThread { vm.create(title, 60, 30) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.title == title }
        rule.runOnUiThread {
            val w = vm.state.value.workspace!!; val layer = w.project.stages[0].layers[0]
            val ground = Stroke(0, 0, layer, TileCode.Number(98)); ground.line(Cell(0, 29), Cell(59, 29)); vm.execute(ground.command()!!)
            vm.execute(EditCommand.Tiles(0, 0, listOf(CellChange(Cell(1, 28), EMPTY, TileCode.Number(65)), CellChange(Cell(58, 28), EMPTY, TileCode.Number(56)))))
            vm.camera(Camera(3f, 18f, 1.25f)); vm.select(TileCode.Number(57)); vm.tool(Tool.ERASE); vm.save()
        }
        rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" }
        val before = vm.state.value.workspace!!
        repeat(2) {
            rule.runOnUiThread { vm.play() }
            rule.waitUntil(25_000) { vm.state.value.runtime?.ready == true || vm.state.value.runtime?.failures?.isNotEmpty() == true }
            assertEquals(emptyList<RuntimeFailure>(), vm.state.value.runtime!!.failures)
            assertTrue(vm.state.value.runtime!!.ready)
            waitForVisibleGame()
            println("TEST_PLAY_READY ${vm.state.value.runtime!!.launchMs}ms")
            if (it == 0) {
                val previousPlan = vm.state.value.runtime!!.plan
                rule.onNodeWithText("再起動").performClick()
                rule.waitUntil(25_000) { vm.state.value.runtime?.let { state -> state.plan !== previousPlan && (state.ready || state.failures.isNotEmpty()) } == true }
                assertTrue(vm.state.value.runtime!!.ready); assertTrue(vm.state.value.runtime!!.failures.isEmpty())
                println("TEST_PLAY_QUICK_RESTART_NEW_PLAN_CONFIRMED")
            }
            val stopStart = android.os.SystemClock.elapsedRealtime()
            rule.runOnUiThread { vm.stopPlay() }
            rule.waitForIdle(); assertEquals(before, vm.state.value.workspace)
            println("TEST_PLAY_STOP_RETURN ${android.os.SystemClock.elapsedRealtime()-stopStart}ms")
        }
        rule.runOnUiThread { vm.back(); vm.delete(before.project.id) }
        rule.waitUntil(15_000) { vm.state.value.index.none { it.id == before.project.id } }
    }
    @Test fun selectedSecondStageRunsWithBackgroundAndExactEditorReturn() {
        val vm = model(); rule.waitUntil(20_000) { !vm.state.value.loading }
        val base = MasaoProject.blank("Stage 2 Test", 60, 30)
        fun stage(startX: Int): Stage {
            val source = base.stages[0]; val cells = mutableMapOf<Cell, TileCode>()
            for (x in 0 until 60) cells[Cell(x, 29)] = TileCode.Number(98)
            cells[Cell(startX, 28)] = TileCode.Number(65); cells[Cell(58, 28)] = TileCode.Number(56)
            return source.copy(layers = listOf(source.layers[0].patch(cells)))
        }
        val file = java.io.File(rule.activity.cacheDir, "stage2-runtime.json").apply { writeText(MasaoAdapter.export(base.copy(stages = listOf(stage(1), stage(15))))) }
        val previousId = vm.state.value.workspace?.project?.id
        rule.runOnUiThread { vm.import(android.net.Uri.fromFile(file)) }; rule.waitUntil(20_000) {
            vm.state.value.workspace?.project?.let { it.id != previousId && it.stages.size == 2 && it.title == file.nameWithoutExtension } == true
        }
        rule.runOnUiThread { vm.switchStage(1); vm.addBackgroundLayer() }; rule.waitUntil(20_000) { vm.state.value.workspace!!.session.layer == 1 }
        rule.runOnUiThread { vm.camera(Camera(10f, 18f, 1.25f)); vm.selection(CellRect(2, 20, 3, 4)); vm.tool(Tool.SELECT); vm.opacity(.6f); vm.lock(true); vm.save() }
        rule.waitUntil(20_000) { vm.state.value.saveStatus == "保存済み" }; val before = vm.state.value.workspace!!
        rule.runOnUiThread { vm.play() }; rule.waitUntil(25_000) { vm.state.value.runtime?.ready == true || vm.state.value.runtime?.failures?.isNotEmpty() == true }
        assertTrue(vm.state.value.runtime.toString(), vm.state.value.runtime!!.ready); assertTrue(vm.state.value.runtime!!.failures.isEmpty())
        val result = java.util.concurrent.atomic.AtomicReference<String?>()
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript("game.__mc.mp.stage", result::set) }; rule.waitUntil(5000) { result.get() != null }; assertEquals("2", result.get())
        waitForVisibleGame()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bitmap ->
            java.io.File(rule.activity.getExternalFilesDir(null), "phase2-runtime.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        }
        rule.runOnUiThread { vm.stopPlay() }; rule.waitForIdle(); assertEquals(before, vm.state.value.workspace)
        println("TEST_PLAY_CURRENT_STAGE_2_CONFIRMED layer, selection, opacity, lock, camera, tool, history preserved")
        rule.runOnUiThread { vm.back(); vm.delete(before.project.id) }; rule.waitUntil(20_000) { vm.state.value.index.none { it.id == before.project.id } }
    }
}
