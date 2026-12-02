package jp.masaomaker

import android.content.pm.ActivityInfo
import android.net.Uri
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

class Phase5PerformanceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun canvas(v: android.view.View): StageCanvasView? = if (v is StageCanvasView) v else if (v is android.view.ViewGroup)
        (0 until v.childCount).firstNotNullOfOrNull { canvas(v.getChildAt(it)) } else null
    private fun shell(command: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText() }
    }
    @Test fun largeMapBoundedGraphLongTraceOverlayOffOnAndCancel() {
        val vm = ViewModelProvider(rule.activity)[EditorViewModel::class.java]; rule.waitUntil(30_000) { !vm.state.value.loading }
        val solid = TileCode.Number(97)
        val main = MapLayer(LayerKind.MAIN, List(200) { y -> List(1000) { x -> when {
            x == 500 && y == 149 -> TileCode.Number(65)
            y == 150 || y % 4 == 3 && x % 4 in 1..2 -> solid
            else -> EMPTY
        } } })
        val bg = MapLayer(LayerKind.MAPCHIP, List(200) { List(1000) { EMPTY } })
        val p = MasaoProject(title = "Phase5 performance ${System.nanoTime()}", stages = listOf(Stage(1000, 200, listOf(main, bg))),
            parameters = mapOf("game_speed" to "16", "time_max" to "0", "layer_mode" to "2"))
        val input = File(rule.activity.cacheDir, "phase5-performance.json").apply { writeText(RuntimeExport.json(p)) }
        val old = vm.state.value.workspace?.project?.id
        rule.runOnUiThread { vm.dismissError(); vm.import(Uri.fromFile(input)) }
        rule.waitUntil(30_000) { vm.state.value.workspace?.project?.id != old && vm.state.value.workspace?.project?.stages == p.stages && vm.state.value.sprites.size == 2 }
        val project = vm.state.value.workspace!!.project; val id = project.id
        try {
            rule.runOnUiThread { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; vm.camera(Camera(440f, 120f, .5f)); vm.tool(Tool.PAN) }
            rule.waitForIdle()
            val hashStart = SystemClock.elapsedRealtime(); val revision = GeometryRevision.capture(project)
            val fingerprintMs = SystemClock.elapsedRealtime() - hashStart
            val context = PhysicsContext.from(project); val storage = (rule.activity.application as MakerApplication).traceRepository
            val sessions = List(10) { session ->
                val base = TraceSession(projectId = id, sourceModifiedAt = project.modifiedAt, startedAt = session.toLong(), endedAt = 500000,
                    launchMode = if (session % 2 == 0) TraceLaunchMode.NormalPlay else TraceLaunchMode.PlayFromHere, stage = 0, start = null,
                    widths = intArrayOf(1000), heights = intArrayOf(200), intervalMs = 16, revisions = revision, physicsContext = context)
                val builder = TraceBuilder(base)
                repeat(30_000) { i ->
                    val point = TracePoint(440.5f + i % 120, 149.5f - (if (i % 40 <= 20) i % 40 else 40 - i % 40) / 8f)
                    val raw = RuntimeCoordinateMapper.rawTopLeft(point)
                    builder.add(TraceSample(i * 16L, 0, raw.x, raw.y, 100, 100, if (i % 40 == 0) 1 else 0, i / 120))
                }
                repeat(200) { n -> val raw = RuntimeCoordinateMapper.rawTopLeft(TracePoint(445.5f + n % 100, 149.5f))
                    builder.event(TraceEvent(n * 2000L, TraceEventType.Death, 0, raw.x, raw.y, n, "synthetic stress only")) }
                builder.snapshot(TraceEnd.Stopped, 500000).also { storage.checkpoint(it, false) }
            }
            rule.runOnUiThread { vm.analysis { it.copy(sessions = sessions, selection = "All", inspectMode = true) } }
            for (on in listOf(false, true, false)) {
                val deriveStart = SystemClock.elapsedRealtime()
                rule.runOnUiThread { vm.camera(Camera(440f, 120f, .5f)); vm.analysis { it.copy(lab = on, predicted = on, reachability = on, danger = on,
                    paths = on, deaths = on, heat = on, request = JumpRequest(TracePoint(500.5f, 149.5f))) } }
                if (on) rule.waitUntil(60_000) { !vm.state.value.analysis.deriving && vm.state.value.analysis.physics?.graph != null }
                else rule.waitUntil(15_000) { !vm.state.value.analysis.deriving }
                val deriveMs = SystemClock.elapsedRealtime() - deriveStart
                if (on) {
                    val graph = vm.state.value.analysis.physics!!.graph!!
                    assertTrue(graph.platforms.size <= 512); assertTrue(graph.probes <= 12_000)
                    assertEquals(300_000, vm.state.value.analysis.overlay.sampleCount)
                    println("PHASE5_GRAPH nodes=${graph.platforms.size} edges=${graph.edges.size} probes=${graph.probes} truncated=${graph.truncated} workerMs=${vm.state.value.analysis.physics!!.elapsedMs} totalDeriveMs=$deriveMs fingerprintMs=$fingerprintMs")
                }
                rule.waitForIdle(); Thread.sleep(800)
                val coordinates = IntArray(4)
                rule.runOnUiThread { val v = canvas(rule.activity.window.decorView)!!; val location = IntArray(2); v.getLocationOnScreen(location)
                    coordinates[0] = location[0] + (v.width * .8).toInt(); coordinates[1] = location[1] + v.height / 2
                    coordinates[2] = location[0] + (v.width * .2).toInt(); coordinates[3] = coordinates[1]
                }
                // Separate steady rendering from first-use JIT, asset/upload and import/checkpoint work.
                // Cold runs are retained as separate evidence; use identical warm-up for OFF and ON.
                repeat(6) { shell("input swipe ${coordinates[0]} ${coordinates[1]} ${coordinates[2]} ${coordinates[3]} 300") }
                rule.runOnUiThread { vm.camera(Camera(440f, 120f, .5f)) }
                rule.waitForIdle(); Thread.sleep(800)
                println("PHASE5_WARMUP on=$on unmeasuredSwipes=6")
                rule.runOnUiThread { EditorDiagnostics.reset(); EditorDiagnostics.enabled = true }
                shell("dumpsys gfxinfo jp.masaomaker reset"); val started = SystemClock.elapsedRealtime(); val cpu = Process.getElapsedCpuTime(); val pss = Debug.getPss()
                repeat(12) { shell("input swipe ${coordinates[0]} ${coordinates[1]} ${coordinates[2]} ${coordinates[3]} 300") }
                rule.waitForIdle()
                File(rule.activity.getExternalFilesDir(null), "phase5-overlay-$on-${started}-gfxinfo.txt").writeText(shell("dumpsys gfxinfo jp.masaomaker"))
                println("PHASE5_PERFORMANCE on=$on elapsedMs=${SystemClock.elapsedRealtime() - started} cpuMs=${Process.getElapsedCpuTime() - cpu} beforePssKb=$pss afterPssKb=${Debug.getPss()} deriveMs=$deriveMs ${EditorDiagnostics.summary()}")
                assertEquals(12L, EditorDiagnostics.cameraCommits); assertTrue(EditorDiagnostics.partsCompositions <= 1)
                rule.runOnUiThread { EditorDiagnostics.enabled = false }
            }
            val cancelStart = SystemClock.elapsedRealtime()
            rule.runOnUiThread {
                repeat(40) { n -> vm.analysis { it.copy(lab = true, predicted = true, reachability = true, request = JumpRequest(TracePoint(500.5f + n / 100f, 149.5f))) } }
                vm.cancelAnalysis()
            }
            Thread.sleep(1000); assertNull(vm.state.value.analysis.physics); assertFalse(vm.state.value.analysis.deriving)
            assertEquals(project, vm.state.value.workspace!!.project)
            println("PHASE5_CANCEL requests=40 staleResults=0 elapsedIncluding1000msWait=${SystemClock.elapsedRealtime() - cancelStart} diskBytes=${storage.list(id).bytes}")
        } finally {
            rule.runOnUiThread { EditorDiagnostics.enabled = false; vm.cancelAnalysis(); vm.back(); vm.delete(id) }
            rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
        }
    }
}
