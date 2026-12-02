package jp.masaomaker

import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

class Phase10RuntimeFamiliesDeviceTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private fun vm()=ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun web(v:android.view.View):WebView?=if(v is WebView)v else if(v is android.view.ViewGroup)(0 until v.childCount).firstNotNullOfOrNull { web(v.getChildAt(it)) } else null
    private fun eval(js:String):String {
        val done=CountDownLatch(1);var result=""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js) { result=it;done.countDown() } }
        assertTrue(done.await(5,TimeUnit.SECONDS));return result
    }
    private fun fixture(f:RuntimeFamily):MasaoProject {
        val p=MasaoProject.blank("Phase10 Device ${f.label}",runtimeFamily=f)
        return p.replaceLayer(0,0,p.stages[0].layers[0].copy(rows=List(30) { y -> List(180) { x -> when {
            y==29 -> TileCode.Number(97);y==28&&x==2 -> TileCode.Number(65);y==28&&x==160 -> TileCode.Number(56);else -> EMPTY
        } } })).copy(parameters=p.parameters+mapOf("game_speed" to "20","time_max" to "1000"))
    }
    private fun ready(model:EditorViewModel) {
        rule.waitUntil(25_000) { model.state.value.runtime?.let { it.ready||it.failures.isNotEmpty() }==true }
        assertTrue(model.state.value.runtime!!.failures.toString(),model.state.value.runtime!!.failures.isEmpty())
        assertTrue(model.state.value.runtime!!.ready)
    }
    @Test fun selectorSettingsAndReopenRespectV28Target() {
        val model=vm();rule.waitUntil(20_000) { !model.state.value.loading }
        rule.runOnUiThread { model.back() };rule.waitUntil(20_000) { model.state.value.workspace==null }
        rule.onNodeWithText("新しいステージ",useUnmergedTree=true).performClick()
        rule.onNodeWithText("作品形式").assertExists()
        rule.onNodeWithText("Version 2.8",useUnmergedTree=false).performClick()
        rule.onNodeWithText("作成").performClick()
        rule.waitUntil(20_000) { model.state.value.workspace?.project?.runtimeFamily==RuntimeFamily.V28 }
        val p=model.state.value.workspace!!.project
        assertFalse(Parts.forLayer(p,LayerKind.MAIN).any { it.tile==TileCode.Number(91) })
        rule.onNodeWithContentDescription("その他").performClick()
        rule.onNodeWithText("設定項目一覧（まさおコンストラクション）").performClick()
        rule.onNodeWithText("Version 2.8 · 156対応項目").assertExists()
        rule.onNodeWithText("名前・説明・初期値を検索").performTextInput("se_switch")
        rule.onNodeWithText("一致する設定項目はありません。").assertExists()
        rule.onNodeWithContentDescription("設定一覧を閉じる").performClick()
        rule.runOnUiThread { model.back() };rule.waitUntil(20_000) { model.state.value.workspace==null }
        rule.runOnUiThread { model.open(p.id) };rule.waitUntil(20_000) { model.state.value.workspace?.project?.id==p.id&&!model.state.value.loading }
        assertEquals(RuntimeFamily.V28,model.state.value.workspace!!.project.runtimeFamily)
        rule.runOnUiThread { model.back();model.delete(p.id) }
    }
    @Test fun familyUiFitsCompactMediumExpandedAndLocalImportKeepsV28() {
        val model=vm();rule.waitUntil(20_000) { !model.state.value.loading }
        rule.runOnUiThread { model.back() };rule.waitUntil(20_000) { model.state.value.workspace==null }
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val device=UiDevice.getInstance(instrumentation)
        val output=File(rule.activity.getExternalFilesDir(null),"phase10").apply { mkdirs() }
        fun screenshot(name:String) { rule.waitForIdle();device.takeScreenshot(File(output,"$name.png")) }
        try {
            for((name,size) in listOf("compact" to "1080x1920","medium" to "1800x2400","expanded" to "2208x1840")) {
                device.executeShellCommand("wm size $size");device.executeShellCommand("wm density 420");Thread.sleep(1200)
                rule.onNodeWithText("新しいステージ",useUnmergedTree=true).performClick()
                rule.onNodeWithText("Version 2.8").performScrollTo().performClick()
                rule.onNodeWithText("作成").assertIsDisplayed();screenshot("selector-$name")
                rule.onNodeWithText("キャンセル").performClick()
            }
        } finally { device.executeShellCommand("wm size reset");device.executeShellCommand("wm density reset") }
        val source=File(rule.activity.cacheDir,"Phase10-V28-import.html")
        instrumentation.context.assets.open("phase10/game01.html").use { input -> source.outputStream().use(input::copyTo) }
        rule.runOnUiThread { model.import(android.net.Uri.fromFile(source)) }
        rule.waitUntil(25_000) { model.state.value.workspace?.project?.runtimeFamily==RuntimeFamily.V28&&!model.state.value.loading }
        assertNull(model.state.value.localImport)
        val p=model.state.value.workspace!!.project
        rule.onNodeWithContentDescription("その他").performClick();rule.onNodeWithText("レイヤー・ステージ・設定").performClick()
        rule.onNodeWithText("作品形式：Version 2.8").assertExists();screenshot("v28-project-info")
        rule.runOnUiThread { model.back();model.delete(p.id) };source.delete()
    }
    @Test fun bothOriginalRuntimesMoveJumpRecordRestartPublishAndArchiveWithoutMutatingEditor() {
        val model=vm();rule.waitUntil(20_000) { !model.state.value.loading }
        val app=rule.activity.application as MakerApplication
        val output=File(rule.activity.getExternalFilesDir(null),"phase10").apply { mkdirs() }
        val results=mutableListOf<JsonObject>()
        for(f in RuntimeFamily.entries) {
            val p=fixture(f);runBlocking { app.storage { ProjectRepository(File(app.filesDir,"projects")).save(Workspace(p)) } }
            rule.runOnUiThread { model.open(p.id) };rule.waitUntil(20_000) { model.state.value.workspace?.project?.id==p.id&&!model.state.value.loading }
            val before=SnapshotCodec.encode(model.state.value.workspace!!)
            rule.runOnUiThread { model.telemetry(true);model.play() };ready(model)
            assertEquals(f,model.state.value.runtime!!.plan!!.runtimeFamily)
            assertEquals("true",eval("Array.from(document.scripts).some(s=>s.src.endsWith('${p.runtimeProfile.runtimeFile}'))"))
            val x=eval("game.__mc.mp.co_j.x").toDouble()
            eval("RuntimeInput.dispatch(39,true,'Touch')");Thread.sleep(700);eval("RuntimeInput.dispatch(39,false,'Touch')")
            assertTrue(eval("game.__mc.mp.co_j.x").toDouble()>x)
            val y=eval("game.__mc.mp.co_j.y").toDouble();eval("RuntimeInput.dispatch(32,true,'Touch')")
            rule.waitUntil(5000) { eval("game.__mc.mp.co_j.y").toDouble()<y-16 };eval("RuntimeInput.dispatch(32,false,'Touch')");Thread.sleep(900)
            val launch=model.state.value.runtime!!.launchMs
            rule.runOnUiThread { model.stopPlay() }
            rule.waitUntil(25_000) { model.state.value.runtime==null&&model.state.value.analysis.sessions.isNotEmpty() }
            assertEquals(before,SnapshotCodec.encode(model.state.value.workspace!!))
            val trace=model.state.value.analysis.sessions.first();assertEquals(f,trace.runtimeFamily);assertTrue(trace.samples.size>10)
            if(f==RuntimeFamily.V28) { assertEquals(ReplayCapability.PositionOnly,trace.replayCapability);assertTrue(trace.samples.grounds.all { it == -1 }) }
            val traceFile=File(output,"${f.name}.mtr");TraceCodec.write(trace,traceFile)
            assertEquals(f,TraceCodec.read(traceFile).runtimeFamily)
            rule.runOnUiThread { model.play() };ready(model)
            val plan=model.state.value.runtime!!.plan
            rule.runOnUiThread { model.restartPlay() };rule.waitUntil(25_000) { model.state.value.runtime?.let { it.plan!==plan&&it.ready }==true }
            rule.runOnUiThread { model.stopPlay() };rule.waitUntil(25_000) { model.state.value.runtime==null }
            val tool=AndroidPublish(app).tool(p);val publicPlan=tool.preview(p);assertTrue(publicPlan.findings.toString(),publicPlan.canPublish)
            val zip=tool.generate(publicPlan,File(output,"${f.name}.zip")).file
            val projectArchive=File(output,"${f.name}.masao-project");projectArchive.outputStream().use { ProjectArchive.write(Workspace(p),emptyMap(),it) }
            val restored=projectArchive.inputStream().use { ProjectArchive.read(it,File(output,"restore-${f.name}-${System.nanoTime()}").apply { mkdir() }) }
            assertEquals(f,restored.workspace.project.runtimeFamily)
            val identity=AnalysisIdentity.capture(p,RuntimeGateway(app).assetIdentity(p))
            val archive=AnalysisArchive.write(identity,listOf(trace),File(output,"${f.name}-${System.nanoTime()}.masao-analysis"))
            val bundle=AnalysisArchive.read(archive,File(output,"analysis-${f.name}-${System.nanoTime()}").apply { mkdir() })
            assertEquals(f,bundle.identity.runtimeFamily)
            results+=buildJsonObject { put("family",f.name);put("launchMs",launch?:-1);put("samples",trace.samples.size);put("replay",trace.replayCapability.name);put("publishBytes",zip.length());put("publishTimings",JsonObject(publicPlan.timingsMs.mapValues { JsonPrimitive(it.value) })) }
            rule.runOnUiThread { model.back();model.delete(p.id) }
        }
        File(output,"device-results.json").writeText(JsonArray(results).toString())
    }
}
