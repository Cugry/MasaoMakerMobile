package jp.masaomaker

import android.net.Uri
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.webkit.WebView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A controlled Phase3 baseline, run before changing its observer. */
class Phase4BaselineProfileTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun web(v: android.view.View): WebView? = if (v is WebView) v else if (v is android.view.ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { web(v.getChildAt(it)) } else null
    private fun eval(js: String): String {
        val latch = CountDownLatch(1); var result = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js) { result = it; latch.countDown() } }
        assertTrue(latch.await(5, TimeUnit.SECONDS)); return result
    }
    @Test fun phase3OffAnd200msObserverBaseline() {
        val vm = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
        rule.waitUntil(30_000) { !vm.state.value.loading }
        val p = MasaoProject.blank(width = 80, height = 30)
        val rows = List(30) { y -> List(80) { x -> when { y == 29 -> TileCode.Number(97); x == 2 && y == 28 -> TileCode.Number(65); else -> EMPTY } } }
        val fixture = p.replaceLayer(0, 0, MapLayer(LayerKind.MAIN, rows)).copy(parameters = p.parameters + mapOf("time_max" to "0", "game_speed" to "16"))
        val file = File(rule.activity.cacheDir, "phase4-baseline.json").apply { writeText(MasaoAdapter.export(fixture)) }
        val previous = vm.state.value.workspace?.project?.id
        rule.runOnUiThread { vm.dismissError(); vm.import(Uri.fromFile(file)) }
        rule.waitUntil(30_000) { vm.state.value.workspace?.project?.id != previous && vm.state.value.workspace?.project?.stages == fixture.stages }
        val id = vm.state.value.workspace!!.project.id; val original = RuntimeExport.json(vm.state.value.workspace!!.project)
        for (enabled in listOf(false, true)) {
            rule.runOnUiThread { vm.telemetry(enabled); vm.play() }
            rule.waitUntil(30_000) { vm.state.value.runtime?.ready == true }
            eval("game.__mc.masaoJSSAppletEmulator.pressRight()")
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            automation.executeShellCommand("dumpsys gfxinfo jp.masaomaker reset").use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
            val frames = eval("window.__masaoStatus.frames").toLong(); val cpu = Process.getElapsedCpuTime(); val start = SystemClock.elapsedRealtime(); val pss = Debug.getPss()
            Thread.sleep(10_000)
            val elapsed = SystemClock.elapsedRealtime()-start; val delta = eval("window.__masaoStatus.frames").toLong()-frames
            val samples = if (enabled) eval("RuntimeTelemetry.samples.length") else "0"
            val graphics = automation.executeShellCommand("dumpsys gfxinfo jp.masaomaker").use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes().toString(Charsets.UTF_8) }
            File(rule.activity.getExternalFilesDir(null), "phase4-baseline-${if(enabled) "on200" else "off"}-gfxinfo.txt").writeText(graphics)
            println("PHASE4_BASELINE telemetry=$enabled intervalMs=200 elapsedMs=$elapsed frames=$delta cpuMs=${Process.getElapsedCpuTime()-cpu} pssBeforeKb=$pss pssAfterKb=${Debug.getPss()} samples=$samples")
            rule.runOnUiThread { vm.stopPlay() }; rule.waitUntil(20_000) { vm.state.value.runtime == null }
            assertEquals(original, RuntimeExport.json(vm.state.value.workspace!!.project))
        }
        rule.runOnUiThread { vm.telemetry(false); vm.back(); vm.delete(id) }; rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
    }
}
