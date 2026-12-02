package jp.masaomaker

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Zero-pan warm-up. Each pass creates the same geometry and measures three individual pans. */
class Phase6PerformanceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun canvas(v: android.view.View): StageCanvasView? = if (v is StageCanvasView) v else if (v is android.view.ViewGroup)
        (0 until v.childCount).firstNotNullOfOrNull { canvas(v.getChildAt(it)) } else null
    private fun shell(command: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText() }
    }
    @Test fun zeroWarmupFirstSecondThirdPanSeparateLoadDecodeDrawSaveHashAndGc() {
        val model = ViewModelProvider(rule.activity)[EditorViewModel::class.java]; rule.waitUntil(30_000) { !model.state.value.loading }
        val main = MapLayer(LayerKind.MAIN, List(200) { y -> List(1000) { x -> when {
            x == 500 && y == 149 -> TileCode.Number(65)
            y == 150 || y % 4 == 3 && x % 4 in 1..2 -> TileCode.Number(97)
            else -> EMPTY
        } } })
        val bg = MapLayer(LayerKind.MAPCHIP, List(200) { List(1000) { EMPTY } })
        val p = MasaoProject(title = "Phase6 cold performance ${System.nanoTime()}", stages = listOf(Stage(1000, 200, listOf(main, bg))),
            parameters = mapOf("game_speed" to "16", "time_max" to "0", "layer_mode" to "2"))
        val workspace = Workspace(p, EditorSession(camera = Camera(440f, 120f, .5f), tool = Tool.PAN))
        val storage = ProjectRepository(File(rule.activity.filesDir, "projects")); storage.save(workspace)
        val id = p.id
        val tag = InstrumentationRegistry.getArguments().getString("phase6Label") ?: "baseline"
        try {
            rule.runOnUiThread { model.back(); EditorDiagnostics.reset(); EditorDiagnostics.enabled = true; model.open(id) }
            rule.waitUntil(30_000) { model.state.value.workspace?.project?.id == id && model.state.value.sprites.size == 2 }
            rule.waitForIdle()
            val coordinates = IntArray(4)
            rule.runOnUiThread { val view = canvas(rule.activity.window.decorView)!!; val location = IntArray(2); view.getLocationOnScreen(location)
                coordinates[0] = location[0] + (view.width * .8).toInt(); coordinates[1] = location[1] + view.height / 2
                coordinates[2] = location[0] + (view.width * .2).toInt(); coordinates[3] = coordinates[1] }
            println("PHASE6_COLD label=$tag warmupSwipes=0 ${EditorDiagnostics.startupSummary()} runtimeStats=${Debug.getRuntimeStats()}")
            for (pan in 1..3) {
                rule.runOnUiThread { model.camera(Camera(440f, 120f, .5f)) }; rule.waitForIdle()
                val gc = Debug.getRuntimeStats(); val pss = Debug.getPss(); val cpu = Process.getElapsedCpuTime()
                shell("dumpsys gfxinfo jp.masaomaker reset")
                val start = SystemClock.elapsedRealtime()
                shell("input swipe ${coordinates[0]} ${coordinates[1]} ${coordinates[2]} ${coordinates[3]} 600")
                rule.waitForIdle()
                File(rule.activity.getExternalFilesDir(null), "phase6-cold-$tag-pan$pan-gfxinfo.txt").writeText(shell("dumpsys gfxinfo jp.masaomaker"))
                println("PHASE6_COLD_PAN label=$tag pan=$pan elapsedMs=${SystemClock.elapsedRealtime()-start} cpuMs=${Process.getElapsedCpuTime()-cpu} beforePssKb=$pss afterPssKb=${Debug.getPss()} gcBefore=$gc gcAfter=${Debug.getRuntimeStats()} ${EditorDiagnostics.summary()}")
            }
            rule.runOnUiThread { model.analysis { it.copy(lab = true, reachability = true, request = JumpRequest(TracePoint(500.5f,149.5f))) } }
            rule.waitUntil(60_000) { model.state.value.analysis.physics?.graph != null && !model.state.value.analysis.deriving }
            rule.runOnUiThread { model.save() }; rule.waitUntil(30_000) { model.state.value.saveStatus == "保存済み" }
            println("PHASE6_COLD_FINAL label=$tag ${EditorDiagnostics.startupSummary()}")
            assertEquals(p.stages, model.state.value.workspace!!.project.stages)
        } finally {
            rule.runOnUiThread { EditorDiagnostics.enabled = false; model.cancelAnalysis(); model.back(); model.delete(id) }
            rule.waitUntil(30_000) { model.state.value.index.none { it.id == id } }
        }
    }
}
