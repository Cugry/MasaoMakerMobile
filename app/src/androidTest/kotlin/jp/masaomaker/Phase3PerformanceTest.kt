package jp.masaomaker

import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class Phase3PerformanceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun canvas(v: android.view.View): StageCanvasView? = if (v is StageCanvasView) v else if (v is android.view.ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { canvas(v.getChildAt(it)) } else null
    @Test fun cameraPipelineSeparatesNativeDrawAndComposeAndCommitsOncePerGesture() {
        val vm = ViewModelProvider(rule.activity)[EditorViewModel::class.java]; rule.waitUntil(20_000) { !vm.state.value.loading }
        val p = MasaoProject.blank(width = 1000, height = 200)
        val main = MapLayer(LayerKind.MAIN, List(200) { List(1000) { x -> TileCode.Number(if (x % 20 < 10) 97 else 99) } })
        val bg = MapLayer(LayerKind.MAPCHIP, List(200) { List(1000) { TileCode.Number(1) } })
        val fixture = p.copy(stages = listOf(Stage(1000, 200, listOf(main, bg))))
        val file = File(rule.activity.cacheDir, "phase3-profile.json").apply { writeText(MasaoAdapter.export(fixture)) }
        val previous = vm.state.value.workspace?.project?.id
        rule.runOnUiThread { vm.dismissError(); vm.import(Uri.fromFile(file)); rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitUntil(30_000) { vm.state.value.workspace?.project?.id != previous && vm.state.value.workspace?.project?.stages?.first()?.width == 1000 && "0-0" in vm.state.value.sprites }
        val id = vm.state.value.workspace!!.project.id
        rule.runOnUiThread { vm.camera(Camera(0f, 0f, .5f)); vm.tool(Tool.PAN); vm.save() }; rule.waitUntil(30_000) { vm.state.value.saveStatus == "保存済み" }; rule.waitForIdle()
        val coordinates = IntArray(4)
        rule.runOnUiThread { val v = canvas(rule.activity.window.decorView)!!; val at = IntArray(2); v.getLocationOnScreen(at); coordinates[0] = at[0] + (v.width * .85).toInt(); coordinates[1] = at[1] + v.height / 2; coordinates[2] = at[0] + (v.width * .15).toInt(); coordinates[3] = coordinates[1]; EditorDiagnostics.reset(); EditorDiagnostics.enabled = true }
        val pss = Debug.getPss(); val initialStats = Debug.getRuntimeStats(); val gc = initialStats["art.gc.gc-count"]
        val allocated = initialStats["art.gc.bytes-allocated"]?.toLongOrNull(); val start = SystemClock.elapsedRealtime()
        try {
            repeat(12) { InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input swipe ${coordinates[0]} ${coordinates[1]} ${coordinates[2]} ${coordinates[3]} 300").use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() } }
            rule.waitForIdle()
            assertEquals(12L, EditorDiagnostics.cameraCommits); assertTrue(EditorDiagnostics.draws > EditorDiagnostics.editorCompositions)
            assertEquals(0L, EditorDiagnostics.partsCompositions); assertEquals(0L, EditorDiagnostics.inspectorCompositions)
            val finalStats = Debug.getRuntimeStats(); val finalAllocated = finalStats["art.gc.bytes-allocated"]?.toLongOrNull()
            println("PHASE3_CAMERA_PIPELINE ${EditorDiagnostics.summary()} elapsedMs=${SystemClock.elapsedRealtime()-start} beforePssKb=$pss afterPssKb=${Debug.getPss()} gcBefore=$gc gcAfter=${finalStats["art.gc.gc-count"]} processAllocatedBytes=${if (allocated != null && finalAllocated != null) finalAllocated-allocated else "unavailable"} dp=${rule.activity.resources.configuration.screenWidthDp} coordinates=${coordinates.joinToString()}")
        } finally { rule.runOnUiThread { EditorDiagnostics.enabled = false } }
        val final = vm.state.value.workspace!!; assertTrue(final.session.camera.x > 0); assertEquals(fixture.stages, final.project.stages)
        rule.runOnUiThread { vm.back(); vm.delete(id) }; rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
    }
}
