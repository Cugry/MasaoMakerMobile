package jp.masaomaker

import android.net.Uri
import android.webkit.WebView
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Creates separate demonstration projects using real engine observations, never fabricated samples. */
class DemoDataDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val output get() = File(rule.activity.getExternalFilesDir(null), "demo-data-v060").apply { mkdirs() }
    private val created = arrayListOf<String>()
    private val projects = arrayListOf<JsonObject>()
    private fun vm() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun web(view: android.view.View): WebView? = if (view is WebView) view else if (view is android.view.ViewGroup)
        (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
    private fun eval(script: String): String {
        val latch = CountDownLatch(1); var result = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(script) { result = it; latch.countDown() } }
        assertTrue(latch.await(5, TimeUnit.SECONDS)); return result
    }
    private fun open(key: String, title: String, spikes: Set<Int> = emptySet(), stages: Int = 1): EditorViewModel {
        val model = vm(); rule.waitUntil(30_000) { !model.state.value.loading }
        val p = MasaoProject.blank(title, 72, 30)
        val rows = List(30) { y -> List(72) { x -> when {
            x == 12 && y == 24 -> TileCode.Number(65)
            x in spikes && y == 24 -> TileCode.Number(53)
            x == (if (stages == 2) 18 else 65) && y == 24 -> TileCode.Number(56)
            y == 25 -> TileCode.Number(97)
            else -> EMPTY
        } } }
        val main = MapLayer(LayerKind.MAIN, rows)
        val stage = p.stages.first().copy(layers = listOf(main))
        val fixture = p.copy(stages = List(stages) { stage }, parameters = p.parameters + mapOf(
            "time_max" to "1000", "game_speed" to "16", "se_switch" to "2", "jibun_left_shoki" to "20", "stage_max" to stages.toString()))
        val previous = model.state.value.workspace?.project?.id
        val input = File(rule.activity.cacheDir, "$title.json").apply { writeText(RuntimeExport.json(fixture)) }
        rule.runOnUiThread { model.dismissError(); model.import(Uri.fromFile(input)) }
        rule.waitUntil(30_000) { model.state.value.workspace?.project?.id != previous && model.state.value.workspace?.project?.stages == fixture.stages }
        created += model.state.value.workspace!!.project.id
        rule.runOnUiThread { model.camera(Camera(8f, 16f, .55f)); model.save() }
        rule.waitUntil(30_000) { model.state.value.saveStatus == "保存済み" }
        println("DEMO_CREATED key=$key id=${created.last()} title=$title")
        return model
    }
    private fun stop(model: EditorViewModel): TraceSession {
        val id = model.state.value.runtime!!.plan!!.trace!!.id
        rule.runOnUiThread { model.stopPlay() }
        rule.waitUntil(30_000) { model.state.value.runtime == null && model.state.value.analysis.sessions.any { it.id == id } }
        return model.state.value.analysis.sessions.single { it.id == id }.also {
            assertEquals(it.id, ReplayCapability.FullInput, it.replayCapability)
        }
    }
    private fun record(model: EditorViewModel, scenario: String, deaths: Int = 0, start: Cell? = null): TraceSession {
        rule.runOnUiThread { model.telemetry(true); if (start == null) model.play() else model.playFromHere(start) }
        rule.waitUntil(30_000) { model.state.value.runtime?.ready == true || model.state.value.runtime?.failures?.isNotEmpty() == true }
        assertTrue(model.state.value.runtime!!.failures.toString(), model.state.value.runtime!!.failures.isEmpty())
        eval("""(()=>{const previous=game.__mc.options.userJSCallback;const first=RuntimeTelemetry.frames;let after=0,cleared=false;
          window.demoDone=false;game.__mc.options.userJSCallback=function(){previous.apply(this,arguments);
            const n=RuntimeTelemetry.frames-first,a=RuntimeTelemetry.lastState;
            if('$scenario'==='basic'){
              for(const e of [[10,32,true],[11,32,false],[40,39,true],[70,32,true],[75,32,false],[120,39,false],
                [150,37,true],[180,90,true],[185,90,false],[220,37,false],[260,39,true],[268,39,false],
                [269,39,true],[300,32,true],[305,32,false],[350,39,false]])if(n===e[0])RuntimeInput.dispatch(e[1],e[2],'Synthetic');
              if(n>=420)demoDone=true;
            }else{
              if(n===10)RuntimeInput.dispatch(39,true,'Synthetic');
              const reached='$scenario'==='heat'?a&&a.deaths>=$deaths:a&&a.stage===2&&a.playing;
              if(reached&&!cleared){RuntimeInput.clear();cleared=true}
              if(cleared&&a&&a.playing)after++;
              if(after>=10)demoDone=true;
            }
            if(demoDone||n>=1200){RuntimeInput.clear();demoDone=true;game.__mc.options.userJSCallback=previous}
          };return true})()""")
        rule.waitUntil(40_000) { eval("demoDone") == "true" }
        return stop(model).also { trace ->
            if (deaths > 0) assertEquals(deaths, trace.events.count { it.type == TraceEventType.Death })
            if (scenario == "stage") assertTrue(trace.samples.stages.any { it == 1 })
            println("DEMO_RECORD scenario=$scenario id=${trace.id} samples=${trace.samples.size} inputs=${trace.inputs!!.events.size} deaths=${trace.events.count { it.type == TraceEventType.Death }} duration=${trace.durationMs}")
        }
    }
    private fun replay(model: EditorViewModel, source: TraceSession, timestamp: Long): ReplayState {
        val original = File(rule.activity.filesDir, "analysis/${source.projectId}/${source.id}.trace").readBytes()
        rule.runOnUiThread { model.replayTrace(source.id, timestamp) }
        rule.waitUntil(40_000) { model.state.value.runtime?.replay?.phase in setOf(ReplayPhase.HandedOff, ReplayPhase.Diverged) || model.state.value.runtime?.failures?.isNotEmpty() == true }
        val result = model.state.value.runtime!!.replay!!
        assertTrue(model.state.value.runtime!!.failures.toString(), model.state.value.runtime!!.failures.isEmpty())
        assertEquals(result.diagnostic, ReplayPhase.HandedOff, result.phase)
        assertEquals(FidelityResult.Exact, result.fidelity)
        assertArrayEquals(original, File(rule.activity.filesDir, "analysis/${source.projectId}/${source.id}.trace").readBytes())
        return result
    }
    private fun verifyReplay(model: EditorViewModel, source: TraceSession, target: Long): JsonObject {
        val result = replay(model, source, target)
        val emptyValidationChild = stop(model)
        rule.runOnUiThread { model.deleteTrace(emptyValidationChild.id) }
        rule.waitUntil(30_000) { model.state.value.analysis.sessions.none { it.id == emptyValidationChild.id } }
        return buildJsonObject { put("sourceSessionId", source.id); put("targetMs", target); put("result", result.fidelity.name)
            put("checks", result.checks); put("errorCells", result.errorCells ?: -1f); put("comparison", MasaoAdapter.json.parseToJsonElement(result.comparison)) }
    }
    private fun capture(name: String) {
        rule.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(output, "screenshots/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use {
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }; bitmap.recycle()
    }
    private fun export(model: EditorViewModel, key: String, checks: List<JsonObject>, extra: JsonObject = JsonObject(emptyMap())) {
        rule.runOnUiThread { model.save() }; rule.waitUntil(30_000) { model.state.value.saveStatus == "保存済み" }
        val workspace = model.state.value.workspace!!; val p = workspace.project
        File(output, "projects/${p.id}.json").apply { parentFile!!.mkdirs(); writeText(SnapshotCodec.encode(workspace)) }
        File(output, "$key.json").writeText(RuntimeExport.json(p))
        File(output, "$key.masao-project").outputStream().use { ProjectArchive.write(workspace, emptyMap(), it) }
        val sessions = model.state.value.analysis.sessions
        sessions.forEach { trace ->
            File(output, "analysis/${p.id}/${trace.id}.trace").apply { parentFile!!.mkdirs(); TraceCodec.write(trace, this) }
            val csv = File(output, "csv/${trace.id}").apply { parentFile!!.mkdirs() }
            File(csv.path + "-inputs.csv").writeText("sequence,t_ms,frame,key_code,control,action,source\n" +
                trace.inputs!!.events.joinToString("\n") { "${it.sequence},${it.t},${it.frame},${it.keyCode},${it.control},${it.action},${it.source}" } + "\n")
            File(csv.path + "-samples.csv").writeText("t_ms,frame,stage,raw_x_px,raw_y_px,cell_x,cell_y,mode,condition,ground,run,runtime_time,lives,abilities,deaths\n" +
                (0 until trace.samples.size).joinToString("\n") { i -> val s=trace.samples[i];val point=trace.samples.point(i)
                    "${s.t},${s.frame},${s.stage+1},${s.rawX},${s.rawY},${point.x},${point.y},${s.mode},${s.condition},${s.ground},${s.run},${s.runtimeTime},${s.lives},${s.abilities},${s.deathCount}" } + "\n")
        }
        projects += buildJsonObject { put("key", key); put("id", p.id); put("title", p.title); put("publicJson", "$key.json")
            put("projectArchive", "$key.masao-project"); put("snapshot", "projects/${p.id}.json")
            put("sessions", JsonArray(sessions.map { trace -> buildJsonObject {
                put("id", trace.id); put("trace", "analysis/${p.id}/${trace.id}.trace"); put("mode", trace.launchMode.name)
                put("durationMs", trace.durationMs); put("samples", trace.samples.size); put("inputs", trace.inputs!!.events.size)
                put("deaths", trace.events.count { it.type == TraceEventType.Death }); put("parent", trace.replayParent?.sessionId?.let(::JsonPrimitive) ?: JsonNull)
            } })); put("replayChecks", JsonArray(checks)); put("expected", extra) }
        rule.runOnUiThread { model.back() }; rule.waitUntil(30_000) { model.state.value.workspace == null && model.state.value.index.any { it.id == p.id } }
    }
    @Test fun generateActualReplayHeatmapAndStageData() {
        val keep = InstrumentationRegistry.getArguments().getString("demoKeep") == "true"
        val originalIds = vm().let { model -> rule.waitUntil(30_000) { !model.state.value.loading }; model.state.value.index.map { it.id }.toSet() }
        val previousOutput = output
        require(previousOutput.canonicalFile.parentFile == rule.activity.getExternalFilesDir(null)!!.canonicalFile && previousOutput.name == "demo-data-v060")
        require(previousOutput.deleteRecursively()); require(previousOutput.mkdirs())
        try {
            val basic = open("01-replay", "実証01_Replay基本・往復ジャンプ")
            val root = record(basic, "basic")
            assertTrue(TraceAnalysis.jumps(root).count { it.complete } >= 3)
            val target = root.samples.times[root.samples.frames.indexOfFirst { it >= 170 }]
            val result = replay(basic, root, target); capture("01-replay-handoff")
            eval("RuntimeInput.dispatch(37,true,'Synthetic')"); Thread.sleep(700)
            eval("RuntimeInput.dispatch(32,true,'Synthetic')"); Thread.sleep(80)
            eval("RuntimeInput.dispatch(32,false,'Synthetic')"); Thread.sleep(350)
            eval("RuntimeInput.dispatch(37,false,'Synthetic')"); Thread.sleep(250)
            val child = stop(basic); assertEquals(root.id, child.replayParent!!.sessionId)
            val childCheck = verifyReplay(basic, child, child.samples.times.last())
            export(basic, "01-replay", listOf(buildJsonObject { put("sourceSessionId", root.id); put("targetMs", target); put("result", result.fidelity.name); put("checks", result.checks) }, childCheck))

            val heat = open("02-heatmap", "実証02_Death Heatmap・5対3対1", setOf(18, 26, 34))
            val traces = listOf(record(heat, "heat", 5), record(heat, "heat", 3, Cell(20,24)), record(heat, "heat", 1, Cell(28,24)))
            val checks = traces.map { verifyReplay(heat, it, it.samples.times.last()) }
            rule.runOnUiThread { heat.analysis { it.copy(selection = "All", filter = TraceFilter.All, panel = true,
                paths = true, deaths = true, heat = true, jumps = false, inspectMode = true, revisionFilter = RevisionFilter.CurrentOnly) } }
            rule.waitUntil(30_000) { !heat.state.value.analysis.deriving && heat.state.value.analysis.overlay.sessionIds.size == 3 }
            val cells = heat.state.value.analysis.overlay.stages.getValue(0).heatChunks.values.flatten()
            assertEquals(listOf(1,3,5), cells.map { it.count }.sorted())
            capture("02-heatmap-overview")
            export(heat, "02-heatmap", checks, buildJsonObject { put("totalDeaths", 9)
                put("heatCells", JsonArray(cells.sortedBy { it.x }.map { cell -> buildJsonObject { put("x",cell.x);put("y",cell.y);put("count",cell.count) } })) })

            val stages = open("03-stage-transition", "実証03_Stage 1から2へReplay", stages = 2)
            val stageTrace = record(stages, "stage")
            val stageTarget = stageTrace.samples.times[stageTrace.samples.stages.indices.last { stageTrace.samples.stages[it] == 1 && stageTrace.samples.modes[it] == 102 }]
            val stageCheck = verifyReplay(stages, stageTrace, stageTarget)
            assertEquals(2, stageCheck.getValue("comparison").jsonObject.getValue("actual").jsonObject.getValue("stage").jsonPrimitive.int)
            export(stages, "03-stage-transition", listOf(stageCheck))

            val files = output.walkTopDown().filter { it.isFile && it.name != "manifest.json" }.sortedBy { it.relativeTo(output).invariantSeparatorsPath }.toList()
            val manifest = buildJsonObject { put("demoFormatVersion", 1); put("appVersion", "0.6.0"); put("versionCode", 13)
                put("runtimeSha256", ProjectArchive.sha256(rule.activity.assets.open("masao/CanvasMasao.js")))
                put("inputOrigin", "Synthetic normal KeyboardEvent; samples/deaths from original runtime")
                put("projects", JsonArray(projects)); put("files", JsonArray(files.map { file -> buildJsonObject {
                    put("path", file.relativeTo(output).invariantSeparatorsPath); put("bytes", file.length()); put("sha256", file.inputStream().use(ProjectArchive::sha256))
                } })) }
            File(output, "manifest.json").writeText(manifest.toString())
            println("DEMO_DATA_READY projects=${projects.size} sessions=${projects.sumOf { it.getValue("sessions").jsonArray.size }} files=${files.size} keep=$keep")
        } finally {
            val model = vm()
            if (model.state.value.runtime != null) { rule.runOnUiThread { model.stopPlay() }; rule.waitUntil(30_000) { model.state.value.runtime == null } }
            rule.runOnUiThread { model.back() }
            if (!keep) created.forEach { id ->
                assertFalse(id in originalIds); rule.runOnUiThread { model.delete(id) }
                rule.waitUntil(30_000) { model.state.value.index.none { it.id == id } }
            }
        }
    }
    @Test fun verifyInstalledDemoDataAndRemoveOwnedFixtures() {
        val manifest = MasaoAdapter.json.parseToJsonElement(File(rule.activity.getExternalFilesDir(null), "demo-data-v060-manifest.json").readText()).jsonObject
        val demos = manifest.getValue("projects").jsonArray.map { it.jsonObject }
        val model = vm(); rule.waitUntil(30_000) { !model.state.value.loading }
        try {
            for (demo in demos) {
                val id=demo.getValue("id").jsonPrimitive.content
                assertTrue(model.state.value.index.any { it.id==id })
                rule.runOnUiThread { model.open(id) }
                rule.waitUntil(30_000) { model.state.value.workspace?.project?.id==id && !model.state.value.analysis.deriving && model.state.value.analysis.sessions.size==demo.getValue("sessions").jsonArray.size }
                assertEquals(demo.getValue("title").jsonPrimitive.content, model.state.value.workspace!!.project.title)
                val sourceIds=model.state.value.analysis.sessions.map { it.id }.toSet()
                assertTrue(model.state.value.analysis.sessions.all { GeometryRevision.status(it, GeometryRevision.capture(model.state.value.workspace!!.project))==RevisionStatus.Current })
                for(check in demo.getValue("replayChecks").jsonArray.map { it.jsonObject }) {
                    val source=model.state.value.analysis.sessions.single { it.id==check.getValue("sourceSessionId").jsonPrimitive.content }
                    verifyReplay(model,source,check.getValue("targetMs").jsonPrimitive.long)
                }
                assertEquals(sourceIds,model.state.value.analysis.sessions.map { it.id }.toSet())
                if(demo.getValue("key").jsonPrimitive.content=="02-heatmap") {
                    val heat=TraceAnalysis.derive(model.state.value.analysis.sessions).stages.getValue(0).heatChunks.values.flatten()
                    assertEquals(listOf(1,3,5),heat.map { it.count }.sorted())
                }
                rule.runOnUiThread { model.back() }; rule.waitUntil(30_000) { model.state.value.workspace==null }
            }
            println("DEMO_INSTALLED_VERIFIED projects=3 sessions=6 replay=Exact heat=5/3/1")
        } finally {
            if(model.state.value.runtime!=null){rule.runOnUiThread{model.stopPlay()};rule.waitUntil(30_000){model.state.value.runtime==null}}
            rule.runOnUiThread { model.back() }
            demos.forEach { demo -> val id=demo.getValue("id").jsonPrimitive.content; rule.runOnUiThread { model.delete(id) }
                rule.waitUntil(30_000){model.state.value.index.none { it.id==id }} }
        }
    }
}
