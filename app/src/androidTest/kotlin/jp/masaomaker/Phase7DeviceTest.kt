package jp.masaomaker

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import jp.masaomaker.core.Camera
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class Phase7DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val url = "https://fixture.example.org/game/index.html"
    private fun vm() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun app() = rule.activity.application as MakerApplication
    private fun start(): EditorViewModel {
        val model=vm(); rule.waitUntil(30_000){!model.state.value.loading}
        rule.runOnUiThread { model.dismissError(); model.back() }; rule.waitUntil(30_000){model.state.value.workspace==null}
        return model
    }
    private fun web(v:View):WebView? = if(v is WebView) v else if(v is ViewGroup) (0 until v.childCount).firstNotNullOfOrNull {web(v.getChildAt(it))} else null
    private fun eval(js:String):String {
        val latch=CountDownLatch(1); var value=""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js){value=it;latch.countDown()} }
        assertTrue(latch.await(5,TimeUnit.SECONDS)); return value
    }
    private fun clean(model:EditorViewModel,id:String?) {
        app().importTransportForTests=null
        if(model.state.value.remoteImport.visible) rule.runOnUiThread{model.cancelRemoteImport(true)}
        if(model.state.value.runtime!=null){rule.runOnUiThread{model.stopPlay()};rule.waitUntil(30_000){model.state.value.runtime==null}}
        if(id!=null){rule.runOnUiThread{model.back();model.delete(id)};rule.waitUntil(30_000){model.state.value.index.none{it.id==id}}}
    }
    private fun screenshot(name:String){val bitmap=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
        File(rule.activity.getExternalFilesDir(null),"phase7-$name.png").outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))};bitmap.recycle()}
    private fun installFixture(custom:Boolean=true,callback:Boolean=false,multiple:Boolean=false,sound:Boolean=false):Set<String>{
        val p=MasaoProject.blank("fixture",60,30)
        val rows=List(30){y->List(60){x->when{y==24&&x==20->TileCode.Number(65);y==24&&x==50->TileCode.Number(56);y==25->TileCode.Number(97);else->EMPTY}}}
        val data=MasaoAdapter.exportObject(p.replaceLayer(0,0,MapLayer(LayerKind.MAIN,rows)).copy(parameters=p.parameters+mapOf("filename_pattern" to if(custom) "custom.png" else "pattern.gif", "game_speed" to "16", "time_max" to "1000", "se_switch" to if(sound) "1" else "2") + if(sound) mapOf("se_filename" to "1", "filename_se_jump" to "custom.au", "audio_se_switch_wave" to "1", "audio_se_switch_mp3" to "2", "audio_se_switch_ogg" to "2") else emptyMap()))
        val bytes=if(custom){val source=app().assets.open("masao/pattern.gif").use{BitmapFactory.decodeStream(it)}!!.copy(Bitmap.Config.ARGB_8888,true)
            source.setPixel(0,0,Color.MAGENTA); ByteArrayOutputStream().also{source.compress(Bitmap.CompressFormat.PNG,100,it);source.recycle()}.toByteArray()
        }else app().assets.open("masao/pattern.gif").use{it.readBytes()}
        val options=JsonObject(mapOf("advanced-map" to data.getValue("advanced-map"), "unknownOption" to JsonPrimitive("kept")) + if(callback) mapOf("userJSCallback" to JsonPrimitive("function(g){window.untrustedRan=true}")) else emptyMap())
        val js="new CanvasMasao.Game(${data["params"]},'first',$options);"+if(multiple) "new CanvasMasao.Game(${JsonObject(data["params"]!!.jsonObject+mapOf("message" to JsonPrimitive("選ばれた候補")))},'second',$options);" else ""
        val resources=linkedMapOf(url to "<title>Phase7 実証</title><script>$js</script>".toByteArray(),"https://fixture.example.org/game/${if(custom) "custom.png" else "pattern.gif"}" to bytes)
        listOf("title.gif","ending.gif","gameover.gif").forEach{name->resources["https://fixture.example.org/game/$name"]=app().assets.open("masao/$name").use{it.readBytes()}}
        if(sound) listOf("wav","mp3","ogg").forEach { format -> resources["https://fixture.example.org/game/custom.$format"] = app().assets.open("masao/jump.$format").use { it.readBytes() }.also { if(format=="wav") it[it.lastIndex] = (it.last().toInt() xor 1).toByte() } }
        app().importTransportForTests=ImportTransport{request,limit,cancel->cancel.check(); val response=resources[request]?:error("missing fixture");require(response.size<=limit);RemoteResource(request,request,response,"text/html; charset=utf-8")}
        return resources.keys
    }
    private fun analyze(model:EditorViewModel){rule.runOnUiThread{model.openRemoteImport();model.remoteUrl(url);model.analyzeRemoteImport()}
        rule.waitUntil(30_000){!model.state.value.remoteImport.working};assertNull(model.state.value.remoteImport.error);assertNotNull(model.state.value.remoteImport.result)}
    private fun commit(model:EditorViewModel):String{rule.runOnUiThread{model.commitRemoteImport(true)};rule.waitUntil(30_000){model.state.value.workspace!=null || model.state.value.remoteImport.error!=null}
        assertNull(model.state.value.remoteImport.error);return model.state.value.workspace!!.project.id}
    @Test fun urlMenuPreviewCandidateSelectionRecreationAndOfflineAssetsReachEditorAndPlay(){
        var model=start();var id:String?=null
        try{installFixture(multiple=true)
            rule.onNodeWithText("読込").performClick();rule.onNodeWithText("URLから読込").performClick()
            rule.onNodeWithContentDescription("URL入力").performTextInput(url);closeSoftKeyboard()
            rule.onNodeWithText("解析",useUnmergedTree=true).performClick();rule.waitUntil(30_000){model.state.value.remoteImport.result!=null}
            assertNull(model.state.value.remoteImport.error);assertEquals(2,model.state.value.remoteImport.result!!.candidates.size)
            assertNull("Import must not create a WebView",web(rule.activity.window.decorView))
            rule.onNodeWithContentDescription("取込候補 2").performScrollTo().performClick();rule.waitForIdle();rule.onNodeWithContentDescription("取込マッププレビュー").performScrollTo();rule.waitForIdle();screenshot("preview")
            val result=model.state.value.remoteImport.result!!;println("PHASE7_DEVICE_TIMING ${result.timingsMs} bytes=${result.fetchedBytes}")
            rule.activityRule.scenario.recreate();model=vm();rule.waitUntil(30_000){model.state.value.remoteImport.visible}
            assertEquals(1,model.state.value.remoteImport.selected);assertSame(result,model.state.value.remoteImport.result)
            rule.onNode(hasText("取り込む",substring=true) and hasClickAction()).performClick();rule.waitUntil(30_000){model.state.value.workspace!=null}
            id=model.state.value.workspace!!.project.id;val p=model.state.value.workspace!!.project
            assertEquals("選ばれた候補",p.parameters["message"]);assertEquals("kept",p.runtimeExtra["unknownOption"]!!.jsonPrimitive.content)
            rule.waitUntil(30_000){"0-0" in model.state.value.sprites};assertEquals(Color.MAGENTA,model.state.value.sprites.getValue("0-0").getPixel(0,0))
            assertTrue(p.localAssets.isNotEmpty());assertEquals("Downloaded",p.provenance!!["assets"]!!.jsonArray.first().jsonObject["status"]!!.jsonPrimitive.content)
            assertFalse(RuntimeExport.json(p,p.localAssets.values.toSet()).contains("provenance"));screenshot("editor")
            app().importTransportForTests=ImportTransport{_,_,_->error("offline: no remote resource may be fetched")}
            rule.runOnUiThread{model.telemetry(false);model.play()};rule.waitUntil(30_000){model.state.value.runtime?.ready==true || model.state.value.runtime?.failures?.isNotEmpty()==true}
            assertTrue(model.state.value.runtime.toString(),model.state.value.runtime!!.ready);assertTrue(model.state.value.runtime!!.failures.isEmpty());screenshot("offline-play")
            assertEquals("undefined",MasaoAdapter.json.parseToJsonElement(eval("typeof window.untrustedRan")).jsonPrimitive.content);assertEquals("true",eval("!!game.__mc"))
            println("PHASE7_OFFLINE customImageLoaded=true untrustedJsExecuted=false uuid=$id")
        }finally{clean(model,id)}
    }
    @Test fun cancelErrorPrivateUrlAndMalformedImageLeaveNoProjectOrAsset(){
        val model=start();val before=model.state.value.index.map{it.id}.toSet();val assets=File(rule.activity.filesDir,"sprites");val beforeFiles=assets.listFiles().orEmpty().map{it.name}.toSet()
        try{
            val entered=CountDownLatch(1);app().importTransportForTests=ImportTransport{_,_,cancel->entered.countDown();while(true){cancel.check();Thread.sleep(10)};error("unreachable")}
            rule.runOnUiThread{model.openRemoteImport();model.remoteUrl(url);model.analyzeRemoteImport()};assertTrue(entered.await(5,TimeUnit.SECONDS))
            rule.onNodeWithText("中止").performClick();rule.waitUntil(10_000){!model.state.value.remoteImport.working};assertNull(model.state.value.remoteImport.result)
            app().importTransportForTests=null;rule.runOnUiThread{model.remoteUrl("https://127.0.0.1/secret");model.analyzeRemoteImport()}
            rule.waitUntil(10_000){model.state.value.remoteImport.error!=null};assertTrue(model.state.value.remoteImport.error!!.contains("公開インターネット"))
            installFixture();analyze(model)
            // A valid magic header with invalid dimensions must fail commit, after staging but before project registration.
            val malformed=RemoteImportCoordinator(ImportTransport{request,_,_->if(request==url)RemoteResource(request,request,"<script>new CanvasMasao.Game({'map0-0':'Aa'},'g');</script>".toByteArray(),null) else RemoteResource(request,request,byteArrayOf(71,73,70,56,57,97,0,0,0,0),null)}).analyze(url)
            val prepared=RemoteImportCoordinator().prepare(malformed,0,true)
            val tx=RemoteImportTransaction(File(rule.activity.filesDir,"device-test-staging"),assets,ProjectRepository(File(rule.activity.filesDir,"projects")))
            assertThrows(Exception::class.java){tx.commit(prepared,validate={file,_->val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeFile(file.path,opts);require(opts.outWidth>0)})}
            assertEquals(before,model.state.value.index.map{it.id}.toSet());assertEquals(beforeFiles,assets.listFiles().orEmpty().map{it.name}.toSet());assertTrue(File(rule.activity.filesDir,"remote-import-staging").listFiles().orEmpty().isEmpty())
            screenshot("blocked-private")
        }finally{clean(model,null)}
    }
    @Test fun preservedCallbackNeverExecutesInAndroidTestPlay(){
        val model=start();var id:String?=null
        try{installFixture(custom=false,callback=true);analyze(model);id=commit(model)
            val p=model.state.value.workspace!!.project;assertTrue(p.runtimeExtra.containsKey("userJSCallback"));assertTrue(RuntimeExport.html(p).contains("untrustedRan"))
            rule.runOnUiThread{model.play()};rule.waitUntil(30_000){model.state.value.runtime?.failures?.isNotEmpty()==true}
            assertTrue(model.state.value.runtime!!.failures.first().detail.contains("未信頼"));assertNull(web(rule.activity.window.decorView));println("PHASE7_CALLBACK retained=true AndroidBlocked=true")
        }finally{clean(model,id)}
    }
    @Test fun standardHashMatchedImportRecordsFreshTraceAndReplayKeepsProvenance(){
        val model=start();var id:String?=null
        try{installFixture(custom=false);analyze(model);id=commit(model);val before=model.state.value.workspace!!.project
            assertTrue(before.localAssets.isEmpty());assertTrue(before.stages.all{it.layers.all{layer->layer.editorAsset==null}})
            rule.runOnUiThread{model.telemetry(true);model.play()};rule.waitUntil(30_000){model.state.value.runtime?.ready==true}
            Thread.sleep(1400);val traceId=model.state.value.runtime!!.plan!!.trace!!.id
            rule.runOnUiThread{model.stopPlay()};rule.waitUntil(30_000){model.state.value.runtime==null&&model.state.value.analysis.sessions.any{it.id==traceId}}
            val trace=model.state.value.analysis.sessions.single{it.id==traceId};assertTrue(trace.samples.size>10);assertEquals(ReplayCapability.FullInput,trace.replayCapability)
            val target=trace.samples.times[trace.samples.size/2]
            rule.runOnUiThread{model.replayTrace(traceId,target)};rule.waitUntil(30_000){model.state.value.runtime?.replay?.phase in setOf(ReplayPhase.HandedOff,ReplayPhase.Diverged)||model.state.value.runtime?.failures?.isNotEmpty()==true}
            assertTrue(model.state.value.runtime!!.failures.toString(),model.state.value.runtime!!.failures.isEmpty());assertEquals(ReplayPhase.HandedOff,model.state.value.runtime!!.replay!!.phase)
            assertEquals(before.provenance,model.state.value.workspace!!.project.provenance);println("PHASE7_FRESH_TRACE samples=${trace.samples.size} target=$target replay=${model.state.value.runtime!!.replay!!.phase}")
            screenshot("fresh-replay")
        }finally{clean(model,id)}
    }
    @Test fun portraitUrlInputPasteAndPreviewRemainUsableAfterRotation(){
        var model=start();val originalOrientation=rule.activity.requestedOrientation
        try{
            installFixture();rule.runOnUiThread{model.openRemoteImport();rule.activity.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}
            rule.waitUntil(15_000){rule.activity.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_PORTRAIT};model=vm()
            rule.runOnUiThread{(rule.activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("URL",url))}
            rule.onNodeWithText("貼り付け").performClick();assertEquals(url,model.state.value.remoteImport.url)
            rule.onNodeWithText("解析",useUnmergedTree=true).performClick();rule.waitUntil(30_000){model.state.value.remoteImport.result!=null}
            rule.onNodeWithContentDescription("取込マッププレビュー").performScrollTo();rule.waitForIdle();screenshot("portrait-preview")
            rule.onNode(hasText("取り込む",substring=true) and hasClickAction()).assertIsDisplayed()
            rule.onNodeWithText("閉じる").performClick();rule.waitUntil(10_000){!model.state.value.remoteImport.visible}
        }finally{clean(model,null);rule.runOnUiThread{rule.activity.requestedOrientation=originalOrientation}}
    }
    @Test fun importedCustomWaveOverridesBundledSoundAndDecodesOffline(){
        val model=start();var id:String?=null
        try{installFixture(custom=false,sound=true);analyze(model);id=commit(model)
            val p=model.state.value.workspace!!.project;val reference=p.parameters.getValue("filename_se_jump").substringBeforeLast('.')+".wav"
            assertTrue(reference.startsWith("remote-"));val key=p.localAssets.getValue(reference);val file=SpriteFiles.asset(rule.activity,p,key)
            assertEquals("wav",file.extension);assertNotEquals(app().assets.open("masao/jump.wav").use(ProjectArchive::sha256),file.inputStream().use(ProjectArchive::sha256))
            app().importTransportForTests=ImportTransport{_,_,_->error("offline")}
            rule.runOnUiThread{model.telemetry(false);model.play()};rule.waitUntil(30_000){model.state.value.runtime?.ready==true||model.state.value.runtime?.failures?.isNotEmpty()==true};assertTrue(model.state.value.runtime.toString(),model.state.value.runtime!!.ready)
            rule.waitUntil(15_000){eval("!!game.__mc.gs.audioCache['$reference']")=="true"}
            assertTrue(model.state.value.runtime!!.failures.isEmpty());println("PHASE7_OFFLINE_AUDIO localWaveDecoded=true reference=$reference sha=${file.inputStream().use(ProjectArchive::sha256)}")
        }finally{clean(model,id)}
    }
    @Test fun largeHtmlAndMinifiedScriptKeepMainThreadResponsiveWithinBudgets(){
        val model=start()
        try {
            installFixture(custom=false)
            val delegate=app().importTransportForTests!!
            val original=delegate.fetch(url,2*1024*1024,ImportCancellation())
            val noise=buildString { repeat(5000) { append("var noise$it='");append("x".repeat(64));append("';") } }
            val page=original.bytes.toString(Charsets.UTF_8).replace("<script>","<script>$noise")+
                buildString { repeat(7000) { append("<p>");append("y".repeat(80));append("</p>") } }
            val payload=page.toByteArray();val started=CountDownLatch(1)
            app().importTransportForTests=ImportTransport { request,limit,cancel ->
                if(request==url){cancel.check();require(payload.size<=limit);started.countDown();RemoteResource(url,url,payload,"text/html; charset=utf-8")}
                else delegate.fetch(request,limit,cancel)
            }
            val pssBefore=android.os.Debug.getPss();var peakUiMs=0L;var probes=0
            rule.runOnUiThread{model.openRemoteImport();model.remoteUrl(url);model.analyzeRemoteImport()}
            assertTrue(started.await(10,TimeUnit.SECONDS))
            val deadline=SystemClock.elapsedRealtime()+30_000
            while(model.state.value.remoteImport.working && SystemClock.elapsedRealtime()<deadline){
                val latch=CountDownLatch(1);val began=SystemClock.elapsedRealtime()
                android.os.Handler(android.os.Looper.getMainLooper()).post{latch.countDown()}
                assertTrue("Main thread did not respond during large import",latch.await(2,TimeUnit.SECONDS))
                peakUiMs=maxOf(peakUiMs,SystemClock.elapsedRealtime()-began);probes++;SystemClock.sleep(10)
            }
            rule.waitUntil(30_000){!model.state.value.remoteImport.working}
            assertNull(model.state.value.remoteImport.error)
            val result=model.state.value.remoteImport.result!!
            assertEquals(1,result.candidates.size);assertTrue(result.candidates.single().importable);assertTrue(probes>0)
            assertNull(web(rule.activity.window.decorView))
            println("PHASE7_LARGE_PAGE htmlBytes=${payload.size} scriptBytes=${noise.length} timings=${result.timingsMs} uiProbes=$probes maxMainPostMs=$peakUiMs pssBeforeKb=$pssBefore pssAfterKb=${android.os.Debug.getPss()}")
        }finally{clean(model,null)}
    }
}


