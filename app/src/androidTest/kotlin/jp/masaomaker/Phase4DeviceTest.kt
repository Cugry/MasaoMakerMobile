package jp.masaomaker

import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class Phase4DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun vm() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun web(v: android.view.View): WebView? = if (v is WebView) v else if (v is android.view.ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { web(v.getChildAt(it)) } else null
    private fun canvas(v: android.view.View): StageCanvasView? = if (v is StageCanvasView) v else if (v is android.view.ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { canvas(v.getChildAt(it)) } else null
    private fun eval(js: String): String {
        val latch = CountDownLatch(1); var output = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js) { output = it; latch.countDown() } }
        assertTrue(latch.await(5, TimeUnit.SECONDS)); return output
    }
    private fun open(stages: Int = 1): EditorViewModel {
        val model = vm(); rule.waitUntil(30_000) { !model.state.value.loading }
        val p = MasaoProject.blank(width = 80, height = 30)
        val rows = List(30) { y -> List(80) { x -> when { y == 29 -> TileCode.Number(97); x == 2 && y == 28 -> TileCode.Number(65); else -> EMPTY } } }
        val fixture = p.replaceLayer(0, 0, MapLayer(LayerKind.MAIN, rows)).copy(parameters = p.parameters + mapOf("time_max" to "0", "game_speed" to "16", "stage_max" to stages.toString()), stages = List(stages) { p.stages[0].copy(layers = listOf(MapLayer(LayerKind.MAIN, rows))) })
        val input = File(rule.activity.cacheDir, "phase4.json").apply { writeText(MasaoAdapter.export(fixture)) }; val previous = model.state.value.workspace?.project?.id
        rule.runOnUiThread { model.dismissError(); model.import(Uri.fromFile(input)) }
        rule.waitUntil(30_000) { model.state.value.workspace?.project?.id != previous && model.state.value.workspace?.project?.stages == fixture.stages }
        return model
    }
    private fun play(model: EditorViewModel, start: Cell? = null) {
        rule.runOnUiThread { model.telemetry(true); if (start == null) model.play() else model.playFromHere(start) }
        rule.waitUntil(30_000) { model.state.value.runtime?.ready == true || model.state.value.runtime?.failures?.isNotEmpty() == true }
        assertTrue(model.state.value.runtime!!.failures.toString(), model.state.value.runtime!!.failures.isEmpty())
    }
    private fun stop(model: EditorViewModel, expected: Int): TraceSession {
        rule.runOnUiThread { model.stopPlay() }
        rule.waitUntil(30_000) { model.state.value.runtime == null && model.state.value.analysis.sessions.size == expected && !model.state.value.analysis.deriving }
        assertTrue(model.state.value.analysis.errors.toString(), model.state.value.analysis.errors.isEmpty())
        return model.state.value.analysis.sessions.first()
    }
    private fun clean(model: EditorViewModel) {
        val id = model.state.value.workspace!!.project.id
        rule.runOnUiThread { model.dismissError(); model.telemetry(false); model.analysis { AnalysisState() }; model.back(); model.delete(id) }
        rule.waitUntil(30_000) { model.state.value.index.none { it.id == id } }
        assertFalse(File(rule.activity.filesDir, "analysis/$id").exists())
    }
    @Test fun realPixelsJumpDeathRespawnAndPublicPurity() {
        val model = open(); val before = model.state.value.workspace!!; val exported = RuntimeExport.json(before.project)
        play(model)
        assertEquals("true", eval("(function(){let a=game.__mc.masaoJSSAppletEmulator;return a.getMyXReal()===game.__mc.mp.co_j.x&&a.getMyYReal()===game.__mc.mp.co_j.y})()"))
        eval("game.__mc.masaoJSSAppletEmulator.pressRight();game.__mc.masaoJSSAppletEmulator.pressTrigger1()")
        Thread.sleep(180); eval("game.__mc.masaoJSSAppletEmulator.releaseTrigger1()")
        Thread.sleep(1100); eval("game.__mc.masaoJSSAppletEmulator.releaseAll()")
        val deathRaw = eval("JSON.stringify([game.__mc.mp.co_j.x,game.__mc.mp.co_j.y])")
        assertEquals("true", eval("game.__mc.masaoJSSAppletEmulator.setMyMiss(1)"))
        Thread.sleep(2500)
        val session = stop(model, 1)
        assertTrue(session.samples.size > 20); assertEquals(1, session.deaths)
        assertTrue(session.events.any { it.type == TraceEventType.Respawn }); assertTrue(session.events.any { it.type == TraceEventType.StageStart })
        assertEquals(TraceEnd.Stopped, session.end)
        val jump = TraceAnalysis.jumps(session).firstOrNull(); assertNotNull("ground API jump was not captured", jump)
        assertTrue(jump!!.complete); assertTrue(jump.maximumHeight > 1f); assertTrue(jump.distance > 1f)
        assertEquals(before, model.state.value.workspace); assertEquals(exported, RuntimeExport.json(model.state.value.workspace!!.project))
        val death = session.events.single { it.type == TraceEventType.Death }
        println("PHASE4_ACCURACY deathBefore=$deathRaw deathObservedRaw=${death.rawX},${death.rawY} center=${death.point} samples=${session.samples.size} jumpMs=${jump.durationMs} jumpHeight=${jump.maximumHeight} events=${session.events.map { it.type }}")
        assertEquals(session.samples.point(0).x, (session.samples.xs[0]-32+16)/32)
        clean(model)
    }
    @Test fun stageChangeClearAreSeparateSourceConfirmedEvents() {
        val model = open(2); play(model)
        eval("game.__mc.masaoJSSAppletEmulator.setStageClear()")
        rule.waitUntil(10_000) { eval("game.__mc.mp.stage===2&&game.__mc.mp.ml_mode===100") == "true" }
        Thread.sleep(300)
        eval("game.__mc.masaoJSSAppletEmulator.setStageClear()")
        Thread.sleep(1000)
        val session = stop(model, 1)
        assertEquals(2, session.events.count { it.type == TraceEventType.StageClear })
        assertTrue(session.events.any { it.type == TraceEventType.StageChange && it.stage == 1 }); assertTrue(session.events.any { it.type == TraceEventType.GameClear })
        assertTrue(session.samples.stages.toSet().containsAll(setOf(0,1)))
        println("PHASE4_STAGE events=${session.events.map { "${it.type}:${it.stage+1}" }}")
        clean(model)
    }
    @Test fun normalAndPfhSessionsCompareAndInspectionDoesNotPlaceTiles() {
        val model = open(); val before = model.state.value.workspace!!.project
        play(model); eval("game.__mc.masaoJSSAppletEmulator.setMyMiss(1)"); Thread.sleep(120); stop(model, 1)
        rule.runOnUiThread { model.analysis { it.copy(filter = TraceFilter.Normal) } }
        play(model, Cell(30,28)); eval("game.__mc.masaoJSSAppletEmulator.setMyMiss(1)"); Thread.sleep(120)
        val pfh = stop(model, 2); assertEquals(TraceLaunchMode.PlayFromHere, pfh.launchMode)
        assertEquals(setOf(pfh.id),model.state.value.analysis.overlay.sessionIds)
        assertTrue(pfh.events.any { it.type == TraceEventType.PlayFromHereStart }); assertEquals(TracePoint(30.5f,28.5f), pfh.samples.point(0))
        rule.runOnUiThread { model.analysis { it.copy(selection = "All", heat = true, deaths = true, inspectMode = true) } }
        rule.waitUntil(10_000) { !model.state.value.analysis.deriving && model.state.value.analysis.overlay.sessionIds.size == 2 }
        assertEquals(2, model.state.value.analysis.overlay.stages.getValue(0).deaths.size)
        rule.runOnUiThread {
            val v = canvas(rule.activity.window.decorView)!!; val t = SystemClock.uptimeMillis()
            MotionEvent.obtain(t,t,MotionEvent.ACTION_DOWN,100f,100f,0).let { v.dispatchTouchEvent(it); it.recycle() }
            MotionEvent.obtain(t,t+20,MotionEvent.ACTION_UP,100f,100f,0).let { v.dispatchTouchEvent(it); it.recycle() }
        }
        assertEquals(before, model.state.value.workspace!!.project)
        rule.runOnUiThread { model.analysis { it.copy(filter = TraceFilter.PlayFromHere) } }
        rule.waitUntil(10_000) { !model.state.value.analysis.deriving }; assertEquals(setOf(pfh.id), model.state.value.analysis.overlay.sessionIds)
        clean(model)
    }
    @Test fun activityRecreationKeepsTraceAndCorruptionDoesNotBlockProject() {
        var model = open(); val id = model.state.value.workspace!!.project.id; play(model); Thread.sleep(450)
        rule.activityRule.scenario.recreate(); model = vm()
        rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }; Thread.sleep(450)
        val s = stop(model, 1); assertTrue(s.events.any { it.type == TraceEventType.Gap }); assertEquals(TraceEnd.Stopped, s.end)
        val file = File(rule.activity.filesDir, "analysis/$id/${s.id}.trace"); file.writeBytes(byteArrayOf(0,1,2))
        rule.runOnUiThread { model.back(); model.open(id) }
        rule.waitUntil(30_000) { model.state.value.workspace?.project?.id == id && model.state.value.analysis.errors.isNotEmpty() }
        assertEquals(80, model.state.value.workspace!!.project.stages[0].width); assertTrue(model.state.value.analysis.sessions.isEmpty()); assertEquals("保存済み", model.state.value.saveStatus)
        clean(model)
    }
    @Test fun restartClosesOldSessionAndOffHasNoTrace() {
        val model = open(); play(model); Thread.sleep(300); val plan = model.state.value.runtime!!.plan
        rule.runOnUiThread { model.restartPlay() }
        rule.waitUntil(30_000) { model.state.value.runtime?.ready == true && model.state.value.runtime?.plan !== plan }
        Thread.sleep(300); stop(model, 2)
        assertTrue(model.state.value.analysis.sessions.any { it.end == TraceEnd.Restarted })
        rule.runOnUiThread { model.telemetry(false); model.play() }; rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
        assertEquals("undefined", eval("typeof RuntimeTelemetry").trim('"'))
        rule.runOnUiThread { model.stopPlay() }; rule.waitUntil(20_000) { model.state.value.runtime == null }
        assertEquals(2, model.state.value.analysis.sessions.size); clean(model)
    }
    @Test fun backgroundClosesWithoutWaitingForResumeAndRuntimeErrorCloses() {
        val model = open(); play(model); Thread.sleep(350)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        rule.waitUntil(20_000) { model.state.value.runtime == null && model.state.value.analysis.sessions.size == 1 }
        assertEquals(TraceEnd.Background, model.state.value.analysis.sessions.first().end)
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        instrumentation.targetContext.startActivity(android.content.Intent(instrumentation.targetContext,MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        rule.waitUntil(20_000) { rule.activity.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED }
        play(model); Thread.sleep(300); eval("console.error('phase4 intentional wrapper error')")
        rule.waitUntil(20_000) { model.state.value.runtime == null && model.state.value.analysis.sessions.size == 2 }
        assertEquals(TraceEnd.RuntimeError,model.state.value.analysis.sessions.first().end); clean(model)
    }
    @Test fun analysisPanelDisplaysJumpAndDeathWithCollidingNativeIndices() {
        val model=open();val p=model.state.value.workspace!!.project
        val base=TraceSession(projectId=p.id,sourceModifiedAt=p.modifiedAt,startedAt=1,endedAt=2,launchMode=TraceLaunchMode.NormalPlay,stage=0,start=null,widths=intArrayOf(80),heights=intArrayOf(30),intervalMs=33)
        val builder=TraceBuilder(base)
        listOf(28f,28f,28f,26f,25f,28f).forEachIndexed{i,y->val raw=RuntimeCoordinateMapper.rawTopLeft(TracePoint(i+2.5f,y));builder.add(TraceSample(i*33L,0,raw.x,raw.y,100,100,if(i in 3..4)0 else 1,1))}
        builder.event(TraceEvent(0,TraceEventType.PlayStart,0,96f,1216f));builder.event(TraceEvent(0,TraceEventType.StageStart,0,96f,1216f));builder.event(TraceEvent(200,TraceEventType.Death,0,96f,1216f))
        val s=builder.snapshot(TraceEnd.Stopped,2);val overlay=TraceAnalysis.derive(listOf(s));assertEquals(2,overlay.stages.getValue(0).jumps.single().first);assertEquals(2,overlay.stages.getValue(0).deaths.single().eventIndex)
        val app=rule.activity.application as MakerApplication
        kotlinx.coroutines.runBlocking{app.storage{app.traceRepository.save(s)}}
        rule.runOnUiThread{model.back()};rule.waitUntil(30_000){model.state.value.workspace==null}
        rule.runOnUiThread{model.open(p.id)}
        rule.waitUntil(30_000){model.state.value.workspace?.project?.id==p.id&&model.state.value.analysis.sessions.singleOrNull()?.id==s.id&&!model.state.value.analysis.deriving&&model.state.value.analysis.overlay.stages[0]?.jumps?.size==1}
        rule.runOnUiThread{model.analysis{it.copy(panel=true)}};rule.waitForIdle()
        rule.onNodeWithContentDescription("解析リスト").performScrollToNode(hasText("記録されたジャンプ 1"))
        rule.onNodeWithText("記録されたジャンプ 1").assertIsDisplayed()
        rule.onNodeWithContentDescription("解析リスト").performScrollToNode(hasText("死亡一覧 1"))
        rule.onNodeWithText("死亡一覧 1").assertIsDisplayed()
        rule.runOnUiThread{model.analysis{it.copy(panel=false)}};clean(model)
    }
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun actualRendererTerminationClosesTraceAndKeepsProject() {
        val model=open();val before=model.state.value.workspace!!;play(model);Thread.sleep(600)
        rule.runOnUiThread{assertTrue(web(rule.activity.window.decorView)!!.webViewRenderProcess!!.terminate())}
        rule.waitUntil(30_000){model.state.value.runtime==null&&model.state.value.analysis.sessions.size==1}
        assertEquals(TraceEnd.RuntimeError,model.state.value.analysis.sessions.single().end);assertEquals(before,model.state.value.workspace)
        assertTrue(model.state.value.analysis.sessions.single().events.last().detail.contains("renderer"));assertNotNull(model.state.value.error)
        println("PHASE4_RENDERER_TERMINATED samples=${model.state.value.analysis.sessions.single().samples.size} projectExact=true closed=RuntimeError")
        clean(model)
    }
}
