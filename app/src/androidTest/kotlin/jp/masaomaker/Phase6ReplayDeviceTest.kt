package jp.masaomaker

import android.net.Uri
import android.webkit.WebView
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.lifecycle.ViewModelProvider
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry

class Phase6ReplayDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun vm() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun web(v: android.view.View): WebView? = if (v is WebView) v else if (v is android.view.ViewGroup)
        (0 until v.childCount).firstNotNullOfOrNull { web(v.getChildAt(it)) } else null
    private fun eval(js: String): String {
        val done = CountDownLatch(1); var result = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js) { result = it; done.countDown() } }
        assertTrue(done.await(5, TimeUnit.SECONDS)); return result
    }
    private fun touchLeftAfterHandoff() {
        val encoded = MasaoAdapter.json.parseToJsonElement(eval("JSON.stringify((()=>{const r=document.querySelector('button[data-key=\"37\"]').getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2,w:innerWidth}})())")).jsonPrimitive.content
        val rect = MasaoAdapter.json.parseToJsonElement(encoded).jsonObject
        var x = 0f; var y = 0f
        rule.runOnUiThread { val view=web(rule.activity.window.decorView)!!;val location=IntArray(2);view.getLocationOnScreen(location)
            val scale=view.width/rect.getValue("w").jsonPrimitive.float
            x=location[0]+rect.getValue("x").jsonPrimitive.float*scale;y=location[1]+rect.getValue("y").jsonPrimitive.float*scale;view.requestFocus() }
        val automation=InstrumentationRegistry.getInstrumentation().uiAutomation;val start=SystemClock.uptimeMillis()
        android.view.MotionEvent.obtain(start,start,android.view.MotionEvent.ACTION_DOWN,x,y,0).also { assertTrue(automation.injectInputEvent(it,true));it.recycle() }
        Thread.sleep(220)
        android.view.MotionEvent.obtain(start,SystemClock.uptimeMillis(),android.view.MotionEvent.ACTION_UP,x,y,0).also { assertTrue(automation.injectInputEvent(it,true));it.recycle() }
    }
    private fun open(terrain: String = "flat", stages: Int = 1): EditorViewModel {
        val model = vm(); rule.waitUntil(30_000) { !model.state.value.loading }
        val p = MasaoProject.blank("Phase6 Replay $terrain", 120, 30)
        val rows = List(30) { y -> List(120) { x -> when {
            x == 40 && y == 24 -> TileCode.Number(65)
            terrain == "death" && x == 46 && y == 24 -> TileCode.Number(53)
            terrain == "stage" && x == 45 && y == 24 -> TileCode.Number(56)
            y == 25 -> TileCode.Number(97)
            else -> EMPTY
        } } }
        val fixture = p.replaceLayer(0, 0, MapLayer(LayerKind.MAIN, rows)).let { edited -> edited.copy(
            stages = List(stages) { edited.stages[0] }, parameters = edited.parameters + mapOf("time_max" to "1000", "game_speed" to "16", "se_switch" to "2", "jibun_left_shoki" to "8")) }
        val previous = model.state.value.workspace?.project?.id
        val input = File(rule.activity.cacheDir, "phase6-replay.json").apply { writeText(RuntimeExport.json(fixture)) }
        rule.runOnUiThread { model.dismissError(); model.import(Uri.fromFile(input)) }
        rule.waitUntil(30_000) { model.state.value.workspace?.project?.id != previous && model.state.value.workspace?.project?.stages == fixture.stages }
        return model
    }
    private fun cleanup(model: EditorViewModel) {
        val id = model.state.value.workspace?.project?.id ?: return
        if (model.state.value.runtime != null) { rule.runOnUiThread { model.stopPlay() }; rule.waitUntil(30_000) { model.state.value.runtime == null } }
        rule.runOnUiThread { model.back(); model.delete(id) }
        rule.waitUntil(30_000) { model.state.value.index.none { it.id == id } }
    }
    private fun stop(model: EditorViewModel): TraceSession {
        val id = model.state.value.runtime!!.plan!!.trace!!.id
        rule.runOnUiThread { model.stopPlay() }
        rule.waitUntil(30_000) { model.state.value.runtime == null && model.state.value.analysis.sessions.any { it.id == id } }
        return model.state.value.analysis.sessions.single { it.id == id }
    }
    private fun record(model: EditorViewModel, scenario: String, endFrame: Int = 220): TraceSession {
        rule.runOnUiThread { model.telemetry(true); model.play() }
        rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
        eval("""(()=>{const prior=game.__mc.options.userJSCallback;window.phase6Done=false;const start=RuntimeTelemetry.frames;
          game.__mc.options.userJSCallback=function(){prior.apply(this,arguments);const n=RuntimeTelemetry.frames-start;
            if(n===10&&'$scenario'!=='standing')RuntimeInput.dispatch(39,true,'Synthetic');
            if(n===18&&'$scenario'==='running')RuntimeInput.dispatch(39,false,'Synthetic');
            if(n===19&&'$scenario'==='running')RuntimeInput.dispatch(39,true,'Synthetic');
            if(n===40&&['walking','running','standing'].includes('$scenario'))RuntimeInput.dispatch(32,true,'Synthetic');
            if(n===41&&['walking','running','standing'].includes('$scenario'))RuntimeInput.dispatch(32,false,'Synthetic');
            if(n===90&&'$scenario'!=='death'&&'$scenario'!=='stage')RuntimeInput.dispatch(39,false,'Synthetic');
            if(n===$endFrame){RuntimeInput.clear();phase6Done=true;game.__mc.options.userJSCallback=prior}
          };return true})()""")
        rule.waitUntil(35_000) { eval("phase6Done") == "true" }
        return stop(model).also { source ->
            println("PHASE6_RECORD scenario=$scenario inputs=${source.inputs?.events?.size} samples=${source.samples.size} events=${source.events.map { it.type }} last=${source.samples[source.samples.size-1]}")
            TraceCodec.write(source, File(rule.activity.getExternalFilesDir(null), "phase6-$scenario.trace"))
        }
    }
    private fun replay(model: EditorViewModel, source: TraceSession, target: Long): ReplayState {
        rule.runOnUiThread { model.replayTrace(source.id, target) }
        try { rule.waitUntil(30_000) {
            model.state.value.runtime?.replay?.phase in setOf(ReplayPhase.HandedOff, ReplayPhase.Diverged) || model.state.value.runtime?.failures?.isNotEmpty() == true
        } } catch (error: Exception) {
            println("PHASE6_REPLAY_TIMEOUT error=${model.state.value.error} runtime=${model.state.value.runtime} sourceCapability=${source.replayCapability}")
            throw error
        }
        assertTrue(model.state.value.runtime!!.failures.toString(), model.state.value.runtime!!.failures.isEmpty())
        val result = model.state.value.runtime!!.replay!!
        println("PHASE6_REPLAY source=${source.id} target=$target phase=${result.phase} fidelity=${result.fidelity} error=${result.errorCells} checks=${result.checks} diagnostic=${result.diagnostic}")
        val evidence = File(rule.activity.getExternalFilesDir(null), "phase6-replay-results.jsonl")
        evidence.appendText(buildJsonObject { put("source", source.id); put("target", target); put("phase", result.phase.name); put("fidelity", result.fidelity.name)
            put("errorCells", result.errorCells?.let(::JsonPrimitive) ?: JsonNull); put("checks", result.checks); put("diagnostic", result.diagnostic)
            put("comparison", result.comparison.takeIf { it.isNotEmpty() }?.let { MasaoAdapter.json.parseToJsonElement(it) } ?: JsonNull) }.toString() + "\n")
        assertEquals(result.diagnostic, ReplayPhase.HandedOff, result.phase)
        assertTrue(result.fidelity in setOf(FidelityResult.Exact, FidelityResult.Close))
        return result
    }
    @Test fun recordReplayTwiceSeekAndManualChildPreserveSourceAndExports() {
        val model = open()
        try {
            val before = model.state.value.workspace!!
            val source = record(model, "walking")
            assertEquals(ReplayCapability.FullInput, source.replayCapability); assertTrue(source.inputs!!.events.size >= 4)
            assertTrue(source.samples.frames.first() == 0); assertTrue(source.samples.times.first() == 0L)
            val file = File(rule.activity.filesDir, "analysis/${source.projectId}/${source.id}.trace"); val original = file.readBytes()
            val target = source.samples.times[source.samples.frames.indexOfFirst { it >= 170 }]
            repeat(2) {
                replay(model, source, target); assertEquals("0", eval("RuntimeInput.held.size"))
                if (it == 0) touchLeftAfterHandoff()
                eval("RuntimeInput.dispatch(37,true,'Synthetic')")
                Thread.sleep(350); eval("RuntimeInput.dispatch(37,false,'Synthetic')")
                val child = stop(model); assertEquals(source.id, child.replayParent!!.sessionId)
                assertEquals(ReplayCapability.FullInput, child.replayCapability); assertTrue(child.inputs!!.events.size >= 2)
                if (it == 0) assertTrue("Native touch did not return after handoff", child.inputs!!.events.any { event -> event.source == InputSource.Touch })
                assertArrayEquals(original, file.readBytes())
            }
            val child = model.state.value.analysis.sessions.first { it.replayParent != null }
            replay(model, child, child.samples.times.last()); stop(model)
            assertEquals(before, model.state.value.workspace)
            assertEquals(RuntimeExport.json(before.project), RuntimeExport.json(model.state.value.workspace!!.project))
        } finally { cleanup(model) }
    }
    @Test fun standingRunningDeathAndStageBoundariesReplayThroughOriginalEngine() {
        for (scenario in listOf("standing", "running", "death", "stage")) {
            val model = open(scenario, if (scenario == "stage") 2 else 1)
            try {
                val source = record(model, scenario, if (scenario in setOf("death", "stage")) 600 else 220)
                if (scenario == "death") { assertTrue("Death missing: ${source.events}", source.events.any { it.type == TraceEventType.Death }); assertTrue("Respawn missing: ${source.events}", source.events.any { it.type == TraceEventType.Respawn }) }
                if (scenario == "stage") assertTrue(source.events.any { it.type == TraceEventType.StageChange })
                val targetIndex = if (scenario == "stage") source.samples.stages.indices.lastOrNull {
                    source.samples.stages[it] == 1 && source.samples.modes[it] == 102 && source.samples.conditions[it] in 100..199
                } ?: error("No observed Stage 2 gameplay") else source.samples.size - 1
                val result = replay(model, source, source.samples.times[targetIndex])
                if (scenario == "stage") assertEquals(2, MasaoAdapter.json.parseToJsonElement(result.comparison).jsonObject.getValue("actual").jsonObject.getValue("stage").jsonPrimitive.int)
                stop(model)
            } finally { cleanup(model) }
        }
    }
    @Test fun cancelAndRecreationDoNotResumeReplayOrSavePartialSourceCopy() {
        val model = open()
        try {
            val source = record(model, "flat")
            rule.runOnUiThread { model.replayTrace(source.id, source.samples.times.last()) }
            rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
            eval("RuntimeInput.dispatch(37,true,'Synthetic')"); assertEquals("false", eval("RuntimeInput.held.has(37)"))
            eval("RuntimeReplay.abort('Cancelled')"); rule.runOnUiThread { model.stopPlay() }
            rule.waitUntil(30_000) { model.state.value.runtime == null }; assertEquals(1, model.state.value.analysis.sessions.size)
            rule.runOnUiThread { model.replayTrace(source.id, source.samples.times.last()) }
            rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
            rule.activityRule.scenario.recreate()
            rule.waitUntil(30_000) { vm().state.value.runtime == null }; assertEquals(1, vm().state.value.analysis.sessions.size)
        } finally { cleanup(vm()) }
    }
    @Test fun nativeTimelineSeekButtonHandsOffAndShowsFidelity() {
        val model = open()
        try {
            val source = record(model, "walking")
            rule.runOnUiThread { model.analysis { it.copy(panel = true, selection = source.id) } }
            rule.waitUntil(30_000) { model.state.value.analysis.statuses[source.id] == RevisionStatus.Current && !model.state.value.analysis.deriving }
            val target = ReplayTarget.select(source, 2000)
            val list = rule.onNodeWithContentDescription("解析リスト")
            list.performScrollToNode(hasContentDescription("Replay到達時刻"))
            rule.onNodeWithContentDescription("Replay到達時刻").performSemanticsAction(SemanticsActions.SetProgress) { set -> assertTrue(set(target.timestamp.toFloat())) }
            list.performScrollToNode(hasText("この地点から再テスト"))
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            automation.takeScreenshot().also { bitmap -> File(rule.activity.getExternalFilesDir(null), "phase6-timeline.png").outputStream().use {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }; bitmap.recycle() }
            rule.onNodeWithText("この地点から再テスト").performClick()
            rule.waitUntil(30_000) { model.state.value.runtime?.replay?.phase in setOf(ReplayPhase.HandedOff, ReplayPhase.Diverged) }
            assertEquals(ReplayPhase.HandedOff, model.state.value.runtime!!.replay!!.phase)
            assertEquals(target.timestamp, model.state.value.runtime!!.plan!!.replay!!.sourceTarget.timestamp)
            rule.onNodeWithText("ここから操作できます · Exact").assertExists()
            rule.onNode(isDialog()).assertDoesNotExist()
            automation.takeScreenshot().also { bitmap -> File(rule.activity.getExternalFilesDir(null), "phase6-handoff.png").outputStream().use {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }; bitmap.recycle() }
            touchLeftAfterHandoff()
            val child = stop(model); assertEquals(source.id, child.replayParent!!.sessionId)
            assertTrue(child.inputs!!.events.any { it.source == InputSource.Touch })
            println("PHASE6_NATIVE_TIMELINE target=${target.timestamp} slider/button/Exact/touch-child confirmed")
        } finally { cleanup(model) }
    }
    private fun shell(command: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText() }
    }
    @Test fun divergenceRuntimeErrorAndRestartPreserveOriginalTraceAndProject() {
        val model = open()
        try {
            val before = model.state.value.workspace!!
            val source = record(model, "walking")
            val sourceFile = File(rule.activity.filesDir, "analysis/${source.projectId}/${source.id}.trace")
            val original = sourceFile.readBytes()
            rule.runOnUiThread { model.replayTrace(source.id, source.samples.times.last()) }
            rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
            // Perturb only test-owned expected data. The real runtime remains untouched.
            eval("RuntimeReplay.config.samples[RuntimeReplay.sample][3]+=32")
            rule.waitUntil(30_000) { model.state.value.runtime?.replay?.phase == ReplayPhase.Diverged }
            val failure = model.state.value.runtime!!.replay!!
            assertTrue(failure.diagnostic.contains("position")); assertTrue(failure.diagnostic.contains("expected"))
            assertEquals("0", eval("RuntimeInput.held.size"))
            println("PHASE6_DIVERGENCE $failure")
            rule.runOnUiThread { model.stopPlay() }; rule.waitUntil(30_000) { model.state.value.runtime == null }
            assertEquals(1, model.state.value.analysis.sessions.size)
            assertTrue(File(rule.activity.filesDir, "replay-diagnostics/${source.projectId}").listFiles().orEmpty().isNotEmpty())
            rule.runOnUiThread { model.replayTrace(source.id, source.samples.times.last()) }
            rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
            eval("setTimeout(function(){throw new Error('Phase6 test-only replay error')},0);true")
            rule.waitUntil(30_000) { model.state.value.runtime == null }
            // evaluateJavascript may report an opaque-origin "Script error." to window.onerror.
            // Both WebView variants must stop safely and retain the runtime error notice.
            assertTrue("Runtime error was not preserved: ${model.state.value.error}", model.state.value.error?.let {
                it.startsWith("Test Play:") && (it.contains("MASAO_ERROR:") || it.contains("replay error"))
            } == true)
            rule.runOnUiThread { model.dismissError() }
            assertEquals(1, model.state.value.analysis.sessions.size)
            replay(model, source, source.samples.times.last())
            Thread.sleep(250)
            rule.runOnUiThread { model.restartPlay() }
            rule.waitUntil(30_000) { model.state.value.runtime?.ready == true && model.state.value.runtime?.plan?.replay == null }
            assertTrue(model.state.value.analysis.sessions.any { it.end == TraceEnd.Restarted && it.replayParent?.sessionId == source.id })
            val restarted = stop(model); assertNull(restarted.replayParent)
            assertEquals(before, model.state.value.workspace); assertArrayEquals(original, sourceFile.readBytes())
            println("PHASE6_ERROR_RESTART original preserved; error aborted; handoff restart created separate normal recording")
        } finally { cleanup(model) }
    }
    @Test fun fourPerformanceModesUseSameFiveSecondStandingScene() {
        val model = open()
        try {
            fun measure(kind: String, run: () -> Unit) {
                shell("dumpsys gfxinfo jp.masaomaker reset")
                val start = SystemClock.elapsedRealtime(); val cpu = Process.getElapsedCpuTime(); val pss = Debug.getPss()
                run()
                File(rule.activity.getExternalFilesDir(null), "phase6-perf-$kind-gfxinfo.txt").writeText(shell("dumpsys gfxinfo jp.masaomaker"))
                println("PHASE6_PLAY_PERF kind=$kind elapsedMs=${SystemClock.elapsedRealtime()-start} cpuMs=${Process.getElapsedCpuTime()-cpu} pssBeforeKb=$pss pssAfterKb=${Debug.getPss()}")
            }
            rule.runOnUiThread { model.telemetry(false); model.play() }; rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
            measure("manual-equal") { Thread.sleep(5000) }
            rule.runOnUiThread { model.stopPlay() }; rule.waitUntil(30_000) { model.state.value.runtime == null }
            rule.runOnUiThread { model.telemetry(true); model.play() }; rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
            measure("record-equal") { Thread.sleep(5000) }; val source = stop(model)
            assertEquals(ReplayCapability.FullInput, source.replayCapability)
            for (targetOnly in listOf(true, false)) {
                rule.runOnUiThread { model.replayTrace(source.id, source.samples.times.last()) }
                rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
                if (targetOnly) eval("RuntimeReplay.config.samples=RuntimeReplay.config.samples.slice(-1);RuntimeReplay.sample=0;true")
                measure(if (targetOnly) "replay-target-only-research" else "replay-fidelity-equal") {
                    rule.waitUntil(30_000) { model.state.value.runtime?.replay?.phase in setOf(ReplayPhase.HandedOff, ReplayPhase.Diverged) }
                }
                assertEquals(ReplayPhase.HandedOff, model.state.value.runtime!!.replay!!.phase)
                assertEquals(FidelityResult.Exact, model.state.value.runtime!!.replay!!.fidelity)
                println("PHASE6_PERF_CHECK targetOnly=$targetOnly checks=${model.state.value.runtime!!.replay!!.checks}")
                stop(model)
            }
        } finally { cleanup(model) }
    }
    @Test fun threeMinuteRecordReplaySeekHandoffAndPerformanceRemainBounded() {
        val model=open()
        rule.runOnUiThread { rule.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        try {
            val before=model.state.value.workspace!!
            rule.runOnUiThread { model.telemetry(false);model.play() };rule.waitUntil(30_000){model.state.value.runtime?.ready==true}
            shell("dumpsys gfxinfo jp.masaomaker reset");var start=SystemClock.elapsedRealtime();var cpu=Process.getElapsedCpuTime();val manualPss=Debug.getPss()
            Thread.sleep(5000)
            File(rule.activity.getExternalFilesDir(null),"phase6-manual-gfxinfo.txt").writeText(shell("dumpsys gfxinfo jp.masaomaker"))
            println("PHASE6_PLAY_PERF kind=manual elapsedMs=${SystemClock.elapsedRealtime()-start} cpuMs=${Process.getElapsedCpuTime()-cpu} pssBeforeKb=$manualPss pssAfterKb=${Debug.getPss()}")
            rule.runOnUiThread { model.stopPlay() };rule.waitUntil(30_000){model.state.value.runtime==null}
            rule.runOnUiThread { model.telemetry(true);model.play() };rule.waitUntil(30_000){model.state.value.runtime?.ready==true}
            eval("""(()=>{const prior=game.__mc.options.userJSCallback;window.phase6LongDone=false;
                game.__mc.options.userJSCallback=function(){prior.apply(this,arguments);const n=RuntimeTelemetry.frames;
                  if(n%120===0)RuntimeInput.dispatch(32,true,'Synthetic');if(n%120===1)RuntimeInput.dispatch(32,false,'Synthetic');
                  if(RuntimeTelemetry.lastState&&RuntimeTelemetry.lastState.t>=180000){RuntimeInput.clear();phase6LongDone=true;game.__mc.options.userJSCallback=prior}};return true})()""")
            shell("dumpsys gfxinfo jp.masaomaker reset");start=SystemClock.elapsedRealtime();cpu=Process.getElapsedCpuTime();var next=60000L
            while(eval("phase6LongDone")!="true"){
                Thread.sleep(1000);val elapsed=SystemClock.elapsedRealtime()-start
                if(elapsed>=next){println("PHASE6_LONG_RECORD elapsed=$elapsed pssKb=${Debug.getPss()} recorded=${model.state.value.runtime?.recorded} inputs=${eval("RuntimeInput.total")}");next+=60000}
                assertTrue("long record timeout",elapsed<200000)
            }
            val recordingMs=SystemClock.elapsedRealtime()-start;val recordingCpu=Process.getElapsedCpuTime()-cpu
            File(rule.activity.getExternalFilesDir(null),"phase6-recording-gfxinfo.txt").writeText(shell("dumpsys gfxinfo jp.masaomaker"))
            val source=stop(model);assertTrue(source.durationMs>=180000);assertEquals(ReplayCapability.FullInput,source.replayCapability)
            val file=File(rule.activity.filesDir,"analysis/${source.projectId}/${source.id}.trace");val original=file.readBytes()
            println("PHASE6_PLAY_PERF kind=telemetry-input elapsedMs=$recordingMs cpuMs=$recordingCpu pssAfterKb=${Debug.getPss()} samples=${source.samples.size} inputs=${source.inputs!!.events.size} bytes=${file.length()}")
            val target=ReplayTarget.select(source,170000)
            rule.runOnUiThread { model.replayTrace(source.id,target.timestamp) };rule.waitUntil(30_000){model.state.value.runtime?.ready==true}
            shell("dumpsys gfxinfo jp.masaomaker reset");start=SystemClock.elapsedRealtime();cpu=Process.getElapsedCpuTime();next=60000
            while(model.state.value.runtime?.replay?.phase !in setOf(ReplayPhase.HandedOff,ReplayPhase.Diverged)){
                Thread.sleep(1000);val elapsed=SystemClock.elapsedRealtime()-start
                if(elapsed>=next){println("PHASE6_LONG_REPLAY elapsed=$elapsed pssKb=${Debug.getPss()} state=${model.state.value.runtime?.replay}");next+=60000}
                assertTrue("long replay timeout",elapsed<200000)
            }
            val result=model.state.value.runtime!!.replay!!;assertEquals(result.diagnostic,ReplayPhase.HandedOff,result.phase)
            File(rule.activity.getExternalFilesDir(null),"phase6-replay-fidelity-gfxinfo.txt").writeText(shell("dumpsys gfxinfo jp.masaomaker"))
            println("PHASE6_PLAY_PERF kind=replay-fidelity elapsedMs=${SystemClock.elapsedRealtime()-start} cpuMs=${Process.getElapsedCpuTime()-cpu} pssAfterKb=${Debug.getPss()} checks=${result.checks} fidelity=${result.fidelity} error=${result.errorCells}")
            eval("RuntimeInput.dispatch(39,true,'Synthetic')");Thread.sleep(500);eval("RuntimeInput.dispatch(39,false,'Synthetic')")
            val child=stop(model);assertEquals(source.id,child.replayParent!!.sessionId);assertTrue(child.inputs!!.events.size>=2)
            assertArrayEquals(original,file.readBytes());assertEquals(before,model.state.value.workspace)
            TraceCodec.write(source,File(rule.activity.getExternalFilesDir(null),"phase6-long.trace"))
        }finally{rule.runOnUiThread { rule.activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) };cleanup(model)}
    }
    @Test fun publicSpeedParameterResearchCannotBeAdoptedWithoutRestoringManualClock() {
        val model=open()
        var researchView:WebView?=null;val gateway=RuntimeGateway(rule.activity.applicationContext)
        try {
            rule.runOnUiThread { model.parameter("game_speed","70") }
            val source=record(model,"standing",100);val project=model.state.value.workspace!!.project
            val target=ReplayTarget.select(source,source.samples.times.last())
            val request=ReplayRequest(source,source,target)
            val data=RuntimeDocument.data(project.copy(parameters=project.parameters+("game_speed" to "16")),0)
            val plan=RuntimePlan(RuntimeDocument.html(data,true,source.intervalMs,ReplayController(request).script()),emptyMap(),true)
            val start=SystemClock.elapsedRealtime()
            rule.runOnUiThread { val view=WebView(rule.activity);researchView=view;rule.activity.setContentView(view);gateway.attach(view,plan,{}) { _,_,failure -> assertNull(failure) } }
            rule.waitUntil(30_000){eval("window.RuntimeReplay&&RuntimeReplay.status==='HandedOff'")=="true"}
            val raw=MasaoAdapter.json.parseToJsonElement(eval("JSON.stringify(RuntimeReplay.summary())")).jsonPrimitive.content
            val result=MasaoAdapter.json.parseToJsonElement(raw).jsonObject;assertEquals("Exact",result["fidelity"]!!.jsonPrimitive.content)
            val speed=eval("game.__mc.th_interval")
            println("PHASE6_FAST_RESEARCH sourceMs=${target.timestamp} elapsedMs=${SystemClock.elapsedRealtime()-start} manualInterval=$speed fidelity=${result["fidelity"]} adopted=false reason=no-public-clock-restoration")
            File(rule.activity.getExternalFilesDir(null),"phase6-fast-research.json").writeText(buildJsonObject {put("sourceMs",target.timestamp);put("elapsedMs",SystemClock.elapsedRealtime()-start);put("manualInterval",speed);put("adopted",false);put("fidelity",result)}.toString())
            assertEquals("70",project.parameters["game_speed"])
        }finally{
            val done=CountDownLatch(1);rule.runOnUiThread { researchView?.let { view -> gateway.finish(view,{}) { gateway.dispose(view);done.countDown() } }?:done.countDown() };assertTrue(done.await(5,TimeUnit.SECONDS));cleanup(model)
        }
    }
}
