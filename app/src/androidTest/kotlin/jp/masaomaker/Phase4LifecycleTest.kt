package jp.masaomaker

import android.net.Uri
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

/** Explicitly selected orchestration cases. Kill preparation is intentionally interrupted externally. */
class Phase4LifecycleTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private fun vm()=ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun file(name:String)=File(rule.activity.getExternalFilesDir(null),name)
    private fun web(v:android.view.View):WebView?=if(v is WebView)v else if(v is android.view.ViewGroup)(0 until v.childCount).firstNotNullOfOrNull{web(v.getChildAt(it))} else null
    private fun eval(js:String):String{val latch=CountDownLatch(1);var out="";rule.runOnUiThread{web(rule.activity.window.decorView)!!.evaluateJavascript(js){out=it;latch.countDown()}};assertTrue(latch.await(5,TimeUnit.SECONDS));return out}
    private fun fixture(prefix:String):EditorViewModel {
        val model=vm();rule.waitUntil(30_000){!model.state.value.loading}
        val p=MasaoProject.blank(width=80,height=30)
        val rows=List(30){y->List(80){x->when{y==29->TileCode.Number(97);x==2&&y==28->TileCode.Number(65);else->EMPTY}}}
        val fixture=p.replaceLayer(0,0,MapLayer(LayerKind.MAIN,rows)).copy(parameters=p.parameters+mapOf("time_max" to "0","game_speed" to "16"))
        val input=File(rule.activity.cacheDir,"$prefix.json").apply{writeText(MasaoAdapter.export(fixture))};val previous=model.state.value.workspace?.project?.id
        rule.runOnUiThread{model.dismissError();model.import(Uri.fromFile(input))}
        rule.waitUntil(30_000){model.state.value.workspace?.project?.id!=previous&&model.state.value.workspace?.project?.stages==fixture.stages}
        rule.runOnUiThread{model.save()};rule.waitUntil(30_000){model.state.value.saveStatus=="保存済み"}
        val workspace=model.state.value.workspace!!;file("$prefix-id.txt").writeText(workspace.project.id);file("$prefix-public.json").writeText(RuntimeExport.json(workspace.project))
        rule.runOnUiThread{model.telemetry(true);model.play()};rule.waitUntil(30_000){model.state.value.runtime?.ready==true}
        return model
    }
    @Test fun leaveActiveCheckpointForExternalKill() {
        val model=fixture("phase4-interruption");Thread.sleep(8_000)
        val id=model.state.value.workspace!!.project.id
        assertTrue(File(rule.activity.filesDir,"analysis/$id").listFiles().orEmpty().any{it.extension=="partial"})
        println("PHASE4_KILL_READY projectId=$id samples=${model.state.value.runtime?.recorded}")
        Thread.sleep(60_000)
        fail("Orchestration must force-stop the process after PHASE4_KILL_READY")
    }
    @Test fun verifyInterruptedCheckpointAfterExternalKill() {
        assertEquals("true",InstrumentationRegistry.getArguments().getString("verifyPhase4Death"))
        val model=vm();rule.waitUntil(30_000){!model.state.value.loading&&model.state.value.workspace!=null}
        val id=file("phase4-interruption-id.txt").readText();assertEquals(id,model.state.value.workspace!!.project.id)
        rule.waitUntil(30_000){model.state.value.analysis.sessions.isNotEmpty()}
        val s=model.state.value.analysis.sessions.single();assertEquals(TraceEnd.Interrupted,s.end);assertTrue(s.samples.size>=100);assertNull(model.state.value.runtime)
        assertEquals(file("phase4-interruption-public.json").readText(),RuntimeExport.json(model.state.value.workspace!!.project));assertEquals("保存済み",model.state.value.saveStatus)
        println("PHASE4_KILL_RECOVERY projectId=$id end=${s.end} samples=${s.samples.size} durationMs=${s.durationMs} projectExportExact=true")
        rule.runOnUiThread{model.back();model.delete(id)};rule.waitUntil(30_000){model.state.value.index.none{it.id==id}}
    }
    @Test fun prepareAnalysisForWindowValidation() {
        val model=fixture("phase4-window");eval("game.__mc.masaoJSSAppletEmulator.pressRight();game.__mc.masaoJSSAppletEmulator.pressTrigger1()")
        Thread.sleep(180);eval("game.__mc.masaoJSSAppletEmulator.releaseTrigger1()");Thread.sleep(800)
        eval("game.__mc.masaoJSSAppletEmulator.releaseAll();game.__mc.masaoJSSAppletEmulator.setMyMiss(1)");Thread.sleep(120)
        rule.runOnUiThread{model.stopPlay()};rule.waitUntil(30_000){model.state.value.runtime==null&&model.state.value.analysis.sessions.size==1&&!model.state.value.analysis.deriving}
        assertEquals(1,model.state.value.analysis.sessions.single().deaths)
        println("PHASE4_WINDOW_READY projectId=${model.state.value.workspace!!.project.id} samples=${model.state.value.analysis.sessions.single().samples.size}")
    }
    @Test fun verifyWindowProjectAndAnalysisAndCleanup() {
        assertEquals("true",InstrumentationRegistry.getArguments().getString("verifyWindowData"))
        val model=vm();rule.waitUntil(30_000){!model.state.value.loading&&model.state.value.workspace!=null}
        val id=file("phase4-window-id.txt").readText();assertEquals(id,model.state.value.workspace!!.project.id)
        assertEquals(file("phase4-window-public.json").readText(),RuntimeExport.json(model.state.value.workspace!!.project));rule.waitUntil(30_000){model.state.value.analysis.sessions.size==1}
        assertEquals(1,model.state.value.analysis.sessions.single().deaths);println("PHASE4_WINDOW_VERIFY projectExportExact=true samples=${model.state.value.analysis.sessions.single().samples.size}")
        rule.runOnUiThread{model.back();model.delete(id)};rule.waitUntil(30_000){model.state.value.index.none{it.id==id}}
    }
}
