package jp.masaomaker

import android.content.pm.ActivityInfo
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

class Phase4PerformanceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun vm() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun web(v: android.view.View): WebView? = if (v is WebView) v else if (v is android.view.ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { web(v.getChildAt(it)) } else null
    private fun canvas(v: android.view.View): StageCanvasView? = if (v is StageCanvasView) v else if (v is android.view.ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { canvas(v.getChildAt(it)) } else null
    private fun eval(js: String): String {
        val latch = CountDownLatch(1); var output = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js) { output = it; latch.countDown() } }
        assertTrue(latch.await(5, TimeUnit.SECONDS)); return output
    }
    private fun shell(command: String) = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes().toString(Charsets.UTF_8) }
    private fun open(large: Boolean = false): EditorViewModel {
        val model = vm(); rule.waitUntil(30_000) { !model.state.value.loading }
        val width = if (large) 1000 else 80; val height = if (large) 200 else 30; val p = MasaoProject.blank(width = width, height = height)
        val rows = List(height) { y -> List(width) { x -> when { large -> TileCode.Number(if (x % 20 < 10) 97 else 99); y == height-1 -> TileCode.Number(97); x == 2 && y == height-2 -> TileCode.Number(65); else -> EMPTY } } }
        val layers = listOf(MapLayer(LayerKind.MAIN, rows)) + if (large) listOf(MapLayer(LayerKind.MAPCHIP, List(height) { List(width) { TileCode.Number(1) } })) else emptyList()
        val fixture = p.copy(stages = listOf(Stage(width,height,layers)), parameters = p.parameters + mapOf("time_max" to "0", "game_speed" to "16"))
        val file = File(rule.activity.cacheDir, "phase4-performance.json").apply { writeText(MasaoAdapter.export(fixture)) }; val previous = model.state.value.workspace?.project?.id
        rule.runOnUiThread { model.dismissError(); model.import(Uri.fromFile(file)) }
        rule.waitUntil(30_000) { model.state.value.workspace?.project?.id != previous && model.state.value.workspace?.project?.stages == fixture.stages && "0-0" in model.state.value.sprites }
        return model
    }
    private fun start(model: EditorViewModel, enabled: Boolean, interval: Int) {
        rule.runOnUiThread { model.telemetry(enabled); model.telemetryInterval(interval); model.play() }
        rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
    }
    private fun stop(model: EditorViewModel, count: Int): TraceSession? {
        rule.runOnUiThread { model.stopPlay() }; rule.waitUntil(30_000) { model.state.value.runtime == null && model.state.value.analysis.sessions.size == count && !model.state.value.analysis.deriving }
        assertTrue(model.state.value.analysis.errors.toString(), model.state.value.analysis.errors.isEmpty()); return model.state.value.analysis.sessions.firstOrNull()
    }
    private fun clean(model: EditorViewModel) {
        val id = model.state.value.workspace!!.project.id
        rule.runOnUiThread { model.telemetry(false); model.telemetryInterval(33); model.analysis { AnalysisState() }; model.back(); model.delete(id) }
        rule.waitUntil(30_000) { model.state.value.index.none { it.id == id } }
    }
    // Test-only controls and RAF reference. Neither appears in the application APK or exported projects.
    private fun reference() = eval("""(function(){window.__reference={frames:0,minY:Infinity,groundY:game.__mc.mp.co_j.y};function tick(){if(!window.game)return;let r=__reference,a=game.__mc.masaoJSSAppletEmulator,m=game.__mc.mp;r.frames++;if(r.frames%90===1)a.pressTrigger1();if(r.frames%90===9)a.releaseTrigger1();if(m.co_j.x<100){a.releaseLeft();a.pressRight()}if(m.co_j.x>2100){a.releaseRight();a.pressLeft()}r.minY=Math.min(r.minY,m.co_j.y);requestAnimationFrame(tick)}game.__mc.masaoJSSAppletEmulator.pressRight();requestAnimationFrame(tick);return true})()""")
    @Test fun samplingIntervalsMeasuredAgainstOffAndRealApex() {
        val model = open(); var sessions = 0
        for (interval in listOf(0,16,33,50,100,200)) {
            start(model, interval != 0, if (interval == 0) 33 else interval); reference()
            shell("dumpsys gfxinfo jp.masaomaker reset")
            val frames = eval("__masaoStatus.frames").toLong(); val cpu = Process.getElapsedCpuTime(); val elapsed = SystemClock.elapsedRealtime(); val pss = Debug.getPss()
            Thread.sleep(10_000)
            val duration = SystemClock.elapsedRealtime()-elapsed; val delta = eval("__masaoStatus.frames").toLong()-frames
            val referenceHeight = eval("(__reference.groundY-__reference.minY)/32").toFloat()
            val observer = if (interval == 0) "OFF" else eval("JSON.stringify({frames:RuntimeTelemetry.frames,cpuMs:RuntimeTelemetry.cpuMs,maxCpuMs:RuntimeTelemetry.maxCpuMs,total:RuntimeTelemetry.total,dropped:RuntimeTelemetry.dropped})")
            File(rule.activity.getExternalFilesDir(null), "phase4-sampling-$interval-gfxinfo.txt").writeText(shell("dumpsys gfxinfo jp.masaomaker"))
            val cpuMs = Process.getElapsedCpuTime()-cpu; val after = Debug.getPss()
            val trace = stop(model, if (interval == 0) sessions else ++sessions)
            val measured = if (interval == 0) null else TraceAnalysis.jumps(trace!!).maxOfOrNull { it.maximumHeight }
            println("PHASE4_SAMPLING intervalMs=$interval elapsedMs=$duration frames=$delta cpuMs=$cpuMs pssBeforeKb=$pss pssAfterKb=$after samples=${if(interval==0) 0 else trace!!.samples.size} referenceApexCells=$referenceHeight recordedApexCells=$measured observer=$observer")
            if (interval != 0) { assertNotNull(measured); assertEquals(referenceHeight, measured!!, .15f) }
        }
        clean(model)
    }
    @Test fun fiveMinuteActualPlayIsBoundedAndStopsWithAnalysis() {
        val model = open(); start(model,true,33); reference(); shell("dumpsys gfxinfo jp.masaomaker reset")
        val start = SystemClock.elapsedRealtime(); val cpu = Process.getElapsedCpuTime(); val id = model.state.value.workspace!!.project.id
        repeat(5) { minute ->
            Thread.sleep(60_000)
            val dir = File(rule.activity.filesDir,"analysis/$id")
            println("PHASE4_LONG_RUN minute=${minute+1} actualElapsedMs=${SystemClock.elapsedRealtime()-start} pssKb=${Debug.getPss()} samples=${model.state.value.runtime?.recorded} diskBytes=${dir.listFiles().orEmpty().sumOf { it.length() }} cpuMs=${Process.getElapsedCpuTime()-cpu} observer=${eval("JSON.stringify({total:RuntimeTelemetry.total,dropped:RuntimeTelemetry.dropped,cpuMs:RuntimeTelemetry.cpuMs})")}")
        }
        val elapsed = SystemClock.elapsedRealtime()-start; assertTrue(elapsed>=300_000)
        File(rule.activity.getExternalFilesDir(null),"phase4-long-run-gfxinfo.txt").writeText(shell("dumpsys gfxinfo jp.masaomaker"))
        val trace = stop(model,1); assertNotNull(trace); assertTrue(trace!!.samples.size in 5000..TraceLimits.SAMPLES); assertEquals(TraceEnd.Stopped,trace.end)
        assertTrue(model.state.value.analysis.paths); assertEquals(setOf(trace.id),model.state.value.analysis.overlay.sessionIds)
        println("PHASE4_LONG_RUN_STOP elapsedMs=$elapsed traceDurationMs=${trace.durationMs} samples=${trace.samples.size} bytes=${model.state.value.analysis.bytes} pssKb=${Debug.getPss()} jumps=${TraceAnalysis.jumps(trace).size}")
        clean(model)
    }
    @Test fun tenSessionThreeHundredThousandSampleOverlayOnFortyTenThousandCells() {
        val model = open(true); val p = model.state.value.workspace!!.project
        rule.runOnUiThread { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; model.camera(Camera(0f,0f,.5f)); model.tool(Tool.PAN); model.save() }
        rule.waitUntil(30_000) { model.state.value.saveStatus == "保存済み" }
        val repository = (rule.activity.application as MakerApplication).traceRepository
        val storageStart = SystemClock.elapsedRealtime()
        val sessions = List(10) { si ->
            val base = TraceSession(projectId=p.id,sourceModifiedAt=p.modifiedAt,startedAt=si.toLong(),endedAt=1000,launchMode=if(si%2==0) TraceLaunchMode.NormalPlay else TraceLaunchMode.PlayFromHere,stage=0,start=null,widths=intArrayOf(1000),heights=intArrayOf(200),intervalMs=16)
            val b = TraceBuilder(base)
            repeat(30_000) { i -> val x=(i%990).toFloat()+.5f; val y=10f+(i%50)/10f; val raw=RuntimeCoordinateMapper.rawTopLeft(TracePoint(x,y)); b.add(TraceSample(i*16L,0,raw.x,raw.y,100,100,if(i%50==0) 1 else 0,i/990)) }
            repeat(200) { n -> val raw=RuntimeCoordinateMapper.rawTopLeft(TracePoint((n%80)+.5f,(n%20)+.5f)); b.event(TraceEvent(n*1000L,TraceEventType.Death,0,raw.x,raw.y,0,"synthetic renderer stress")) }
            b.snapshot(TraceEnd.Stopped,1000).also { repository.checkpoint(it,false) }
        }
        val deriveStart = SystemClock.elapsedRealtime(); val overlay=TraceAnalysis.derive(sessions); val deriveMs=SystemClock.elapsedRealtime()-deriveStart
        assertEquals(300_000,overlay.sampleCount); assertEquals(10,repository.list(p.id).sessions.size)
        rule.runOnUiThread { model.analysis { it.copy(sessions=sessions,overlay=overlay,selection="All",inspectMode=true) } }; rule.waitForIdle()
        for (on in listOf(false,true)) {
            rule.runOnUiThread { model.camera(Camera(0f,0f,.5f)); model.analysis { it.copy(paths=on,deaths=on,heat=on,jumps=on) } }; rule.waitForIdle(); Thread.sleep(800)
            val positions=IntArray(4)
            rule.runOnUiThread { val v=canvas(rule.activity.window.decorView)!!;val at=IntArray(2);v.getLocationOnScreen(at);positions[0]=at[0]+(v.width*.85).toInt();positions[1]=at[1]+v.height/2;positions[2]=at[0]+(v.width*.15).toInt();positions[3]=positions[1];EditorDiagnostics.reset();EditorDiagnostics.enabled=true }
            shell("dumpsys gfxinfo jp.masaomaker reset"); val cpu=Process.getElapsedCpuTime(); val pss=Debug.getPss(); val start=SystemClock.elapsedRealtime()
            repeat(12) { shell("input swipe ${positions[0]} ${positions[1]} ${positions[2]} ${positions[3]} 300") }; rule.waitForIdle()
            File(rule.activity.getExternalFilesDir(null),"phase4-overlay-$on-gfxinfo.txt").writeText(shell("dumpsys gfxinfo jp.masaomaker"))
            println("PHASE4_OVERLAY on=$on ${EditorDiagnostics.summary()} elapsedMs=${SystemClock.elapsedRealtime()-start} cpuMs=${Process.getElapsedCpuTime()-cpu} beforePssKb=$pss afterPssKb=${Debug.getPss()} deriveMs=$deriveMs storageMs=${deriveStart-storageStart} samples=300000 deaths=2000 dp=${rule.activity.resources.configuration.screenWidthDp}")
            assertEquals(12L,EditorDiagnostics.cameraCommits); assertTrue(EditorDiagnostics.partsCompositions <= 1)
            rule.runOnUiThread { EditorDiagnostics.enabled=false }
        }
        assertEquals(p,model.state.value.workspace!!.project); clean(model)
    }
}
