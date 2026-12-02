package jp.masaomaker

import android.net.Uri
import android.webkit.WebView
import android.view.View
import android.view.ViewGroup
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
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

class Phase8DeviceTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private fun vm()=ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun app()=rule.activity.application as MakerApplication
    private fun web(v:View):WebView?=if(v is WebView)v else if(v is ViewGroup)(0 until v.childCount).firstNotNullOfOrNull{web(v.getChildAt(it))}else null
    private fun eval(js:String):String {val latch=CountDownLatch(1);var value="";rule.runOnUiThread{web(rule.activity.window.decorView)!!.evaluateJavascript(js){value=it;latch.countDown()}};assertTrue(latch.await(5,TimeUnit.SECONDS));return value}
    private fun start():EditorViewModel {val model=vm();rule.waitUntil(30_000){!model.state.value.loading};rule.runOnUiThread{model.dismissError();model.discardImportRecovery();model.back()};rule.waitUntil(30_000){model.state.value.workspace==null&&model.state.value.importRecovery==null};return model}
    private fun fixture(scenario:String="flat"):MasaoProject {
        val p=MasaoProject.blank("Phase8 $scenario",120,30)
        val rows=List(30){y->List(120){x->when{x==40&&y==24->TileCode.Number(65);scenario=="death"&&x==48&&y==24->TileCode.Number(53);scenario=="platform"&&y==25&&x in 48..52->TileCode.Number(91);y==25->TileCode.Number(97);else->EMPTY}}}
        return p.replaceLayer(0,0,MapLayer(LayerKind.MAIN,rows)).copy(parameters=p.parameters+mapOf("game_speed" to "16","time_max" to "1000","se_switch" to "2","jibun_left_shoki" to "8"))
    }
    private fun open(model:EditorViewModel,p:MasaoProject=fixture()):String {
        val previous=model.state.value.workspace?.project?.id;val file=File(rule.activity.cacheDir,"phase8-fixture.json").apply{writeText(MasaoAdapter.export(p))}
        rule.runOnUiThread{model.import(Uri.fromFile(file))};rule.waitUntil(30_000){model.state.value.workspace!=null&&model.state.value.workspace!!.project.id!=previous};return model.state.value.workspace!!.project.id
    }
    private fun clean(model:EditorViewModel,id:String?) {
        if(model.state.value.error != null || model.state.value.runtime?.failures?.isNotEmpty() == true) println("PHASE8_CLEAN_ERROR error=${model.state.value.error} runtime=${model.state.value.runtime?.failures} analysis=${model.state.value.analysis.errors}")
        app().javaClass.methods.first{it.name.startsWith("setImportTransportForTests")}.invoke(app(),null)
        if(model.state.value.runtime!=null){rule.runOnUiThread{model.stopPlay()};rule.waitUntil(30_000){model.state.value.runtime==null}}
        rule.runOnUiThread{model.closeAssetRepair();model.dismissPublish();model.dismissCounterfactual();model.cancelRemoteImport(true);model.dismissError()}
        if(id!=null){rule.runOnUiThread{model.back();model.delete(id)};rule.waitUntil(30_000){model.state.value.index.none{it.id==id}}}
    }
    private fun stop(model:EditorViewModel):TraceSession {
        val id=model.state.value.runtime!!.plan!!.trace!!.id;rule.runOnUiThread{model.stopPlay()};rule.waitUntil(30_000){model.state.value.runtime==null&&model.state.value.analysis.sessions.any{it.id==id}}
        return model.state.value.analysis.sessions.single{it.id==id}
    }
    private fun record(model:EditorViewModel,endFrame:Int=160):TraceSession {
        rule.runOnUiThread{model.telemetry(true);model.play()};rule.waitUntil(30_000){model.state.value.runtime?.ready==true||model.state.value.runtime?.failures?.isNotEmpty()==true};assertTrue(model.state.value.runtime.toString(),model.state.value.runtime!!.ready)
        eval("""(()=>{const prior=game.__mc.options.userJSCallback,start=RuntimeTelemetry.frames;window.phase8Done=false;
          game.__mc.options.userJSCallback=function(){prior.apply(this,arguments);const n=RuntimeTelemetry.frames-start;if(n===4)RuntimeInput.dispatch(39,true,'Synthetic');if(n===110)RuntimeInput.dispatch(39,false,'Synthetic');if(n===$endFrame){RuntimeInput.clear();phase8Done=true;game.__mc.options.userJSCallback=prior}};return true})()""")
        rule.waitUntil(30_000){eval("phase8Done")=="true"};return stop(model).also{assertEquals(ReplayCapability.FullInput,it.replayCapability);assertNotNull(it.executionContext)}
    }
    private fun preview(model:EditorViewModel,id:String):PublishPlan {rule.runOnUiThread{model.previewPublish(id)};rule.waitUntil(30_000){!model.state.value.publish.working};assertNull(model.state.value.publish.error);return model.state.value.publish.plan!!}
    private fun generate(model:EditorViewModel):PublishResult {rule.runOnUiThread{model.generatePublish()};rule.waitUntil(30_000){!model.state.value.publish.working};assertNull(model.state.value.publish.error);return model.state.value.publish.result!!}
    private fun screenshot(name:String){rule.waitForIdle();Thread.sleep(250);val b=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!;File(rule.activity.getExternalFilesDir(null),"phase8-$name.png").outputStream().use{assertTrue(b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))};b.recycle()}
    @Test fun cleanupInterruptedOwnedBenchmarkOnlyRemovesItsFreshProject() {
        val model = start()
        val original = fixture()
        val marker = Cell(100, 5)
        val stage = original.stages[0].layers[0].patch(mapOf(marker to TileCode.Number(97)))
        val id = open(model, original.replaceLayer(0, 0, stage))
        try {
            val trace = record(model)
            assertEquals(id, trace.projectId)
            val snapshot = File(app().filesDir, "projects/$id.json")
            val project = SnapshotCodec.decode(snapshot.readText()).project
            assertEquals(id, project.id)
            assertEquals(120, project.stages[0].width)
            assertEquals(30, project.stages[0].height)
            assertEquals("16", project.parameters["game_speed"])
            assertEquals("1000", project.parameters["time_max"])
            assertEquals(TileCode.Number(97), project.stages[0].layers[0][marker])
            val traceFile = File(app().filesDir, "analysis/$id/" + trace.id + ".trace")
            assertEquals(trace.id, TraceCodec.read(traceFile).id)
            val snapshotHash = snapshot.inputStream().use(ProjectArchive::sha256)
            rule.runOnUiThread { model.back() }
            rule.waitUntil(30_000) { model.state.value.workspace == null }
            assertEquals(snapshotHash, snapshot.inputStream().use(ProjectArchive::sha256))
            clean(model, id)
            assertFalse(snapshot.exists())
            assertFalse(traceFile.exists())
        } finally {
            clean(model, id)
        }
    }

    @Test fun cleanupOwnedLateRegressionTraceAfterItsProjectWasRemoved() {
        val model = start()
        val id = open(model)
        val traceFile: File
        try {
            val trace = record(model)
            traceFile = File(app().filesDir, "analysis/$id/" + trace.id + ".trace")
            val lateWrite = traceFile.readBytes()
            val expectedHash = lateWrite.inputStream().use(ProjectArchive::sha256)
            clean(model, id)
            assertFalse(File(app().filesDir, "projects/$id.json").exists())
            // Reproduce an interrupted final write using only this test's own captured trace.
            traceFile.parentFile!!.mkdirs()
            traceFile.writeBytes(lateWrite)
            assertEquals(expectedHash, traceFile.inputStream().use(ProjectArchive::sha256))
            assertEquals(id, TraceCodec.read(traceFile).projectId)
            assertEquals(trace.id, TraceCodec.read(traceFile).id)
            clean(model, id)
            rule.waitUntil(30_000) { !traceFile.exists() }
        } finally {
            clean(model, id)
        }
    }
    @Test fun deletionWhileFinalRecorderDrainIsPendingNeverRecreatesTraceDirectory(){
        val model=start();var id:String?=null
        try {
            id=open(model);rule.runOnUiThread{model.telemetry(true);model.play()};rule.waitUntil(30_000){model.state.value.runtime?.ready==true&&model.state.value.runtime!!.recorded>0}
            val plan=model.state.value.runtime!!.plan!!;assertTrue(model.state.value.runtime!!.recorded>0)
            // Final recorder closure runs on Default before entering the FIFO storage worker.
            rule.runOnUiThread{model.stopPlay();model.completeStop(plan);model.back();model.delete(id)}
            rule.waitUntil(30_000){model.state.value.index.none{it.id==id}}
            Thread.sleep(1000);assertFalse(File(app().filesDir,"projects/$id.json").exists());assertTrue(File(app().filesDir,"analysis/$id").listFiles().orEmpty().none{it.extension=="trace"||it.extension=="partial"})
            println("PHASE8_TRACE_DELETE lateFinalCheckpointCannotResurrect=true")
        } finally {clean(model,id)}
    }
    @Test fun publishPreviewRecreationZipSelfTestSafSaveAndShareUriPreserveWorkspace(){
        var model=start();var id:String?=null
        try{id=open(model);val before=model.state.value.workspace!!;val plan=preview(model,id);assertEquals(PublishStatus.SelfContained,plan.status);screenshot("publish-preview")
            rule.activityRule.scenario.recreate();model=vm();rule.waitUntil(30_000){model.state.value.publish.visible};assertSame(plan,model.state.value.publish.plan)
            val result=generate(model);val manifest=AndroidPublish(app()).tool(before.project).verify(result.file);assertEquals(WebPublish.RUNTIME_HASH,manifest["runtimeSha256"]?.jsonPrimitive?.content ?: manifest["runtimeHash"]?.jsonPrimitive?.content)
            val shared=FileProvider.getUriForFile(app(),"jp.masaomaker.files",result.file);assertEquals("content",shared.scheme);assertTrue(app().contentResolver.openInputStream(shared)!!.use{it.read()==80})
            val output=File(rule.activity.getExternalFilesDir(null),"phase8-standard.zip");require(!output.exists()||output.delete());rule.runOnUiThread{model.exportPublish(Uri.fromFile(output))};rule.waitUntil(30_000){output.isFile&&output.length()==result.bytes};assertEquals(result.sha256,output.inputStream().use{ProjectArchive.sha256(it)})
            assertEquals(before,model.state.value.workspace);println("PHASE8_PUBLISH standard bytes=${result.bytes} timing=${plan.timingsMs+result.timingsMs}");screenshot("publish-complete")
        }finally{clean(model,id)}
    }
    @Test fun missingAssetCanRetryAlternateUrlAndLocalFileWithProvenanceAndPublish(){
        val model=start();var id:String?=null
        try{id=open(model,fixture().copy(parameters=fixture().parameters+("filename_pattern" to "missing.gif")));val blocked=preview(model,id);assertFalse(blocked.canPublish)
            rule.runOnUiThread{model.openAssetRepair("missing.gif")};rule.waitUntil(30_000){model.state.value.assetRepair.visible}
            app().importTransportForTests=ImportTransport{u,_,c->c.check();RemoteResource(u,u,"<script>not an image</script>".toByteArray(),"text/html")}
            rule.runOnUiThread{model.repairUrl("https://fixture.example.org/repaired.gif");model.retryAsset()};rule.waitUntil(30_000){!model.state.value.assetRepair.working};assertNotNull(model.state.value.assetRepair.error);assertEquals("missing.gif",model.state.value.workspace!!.project.parameters["filename_pattern"])
            val gif=app().assets.open("masao/pattern.gif").use{it.readBytes()};gif[gif.lastIndex]=(gif.last().toInt() xor 1).toByte()
            app().importTransportForTests=ImportTransport{u,_,c->c.check();RemoteResource(u,u,gif,"image/gif")}
            rule.runOnUiThread{model.retryAsset()};rule.waitUntil(30_000){!model.state.value.assetRepair.working&&model.state.value.workspace!!.project.parameters["filename_pattern"]!="missing.gif"};assertNull(model.state.value.assetRepair.error)
            val first=model.state.value.workspace!!.project;assertNotNull(first.stages[0].layers[0].editorAsset);assertEquals(1,first.provenance!!["repairs"]!!.jsonArray.size)
            rule.waitUntil(30_000){model.state.value.publish.plan?.status==PublishStatus.SelfContained};rule.runOnUiThread{model.closeAssetRepair();model.dismissPublish();model.openAssetRepair(first.parameters.getValue("filename_pattern"))};rule.waitUntil(30_000){model.state.value.assetRepair.visible}
            val local=File(rule.activity.cacheDir,"phase8-local.gif").apply{writeBytes(gif)};rule.runOnUiThread{model.repairLocal(Uri.fromFile(local))};rule.waitUntil(30_000){model.state.value.workspace!!.project.provenance!!["repairs"]!!.jsonArray.size==2};assertEquals(2,model.state.value.workspace!!.project.localAssets.size)
            rule.runOnUiThread{model.closeAssetRepair()};assertEquals(PublishStatus.SelfContained,preview(model,id).status);generate(model).file.copyTo(File(rule.activity.getExternalFilesDir(null),"phase8-custom.zip"),true)
            println("PHASE8_REPAIR alternate=true local=true oldAssetsRetained=true")
        }finally{clean(model,id)}
    }
    @Test fun missingCustomSoundVariantCanExplicitlyUseStandardWithProvenance(){
        val model=start();var id:String?=null
        try {
            val p=fixture().copy(parameters=fixture().parameters+mapOf("se_switch" to "1","se_filename" to "1","filename_se_jump" to "missing-jump.au","audio_se_switch_wave" to "1","audio_se_switch_mp3" to "2","audio_se_switch_ogg" to "2"))
            id=open(model,p);val blocked=preview(model,id);assertFalse(blocked.canPublish)
            assertTrue(blocked.findings.any{it.reference=="missing-jump.wav"&&it.error})
            rule.runOnUiThread{model.openAssetRepair("missing-jump.wav")};rule.waitUntil(30_000){model.state.value.assetRepair.visible}
            assertEquals("jump.wav",model.repairStandardName());rule.runOnUiThread{model.repairWithStandard()}
            rule.waitUntil(30_000){model.state.value.workspace!!.project.parameters["filename_se_jump"]=="jump.au"}
            val repaired=model.state.value.workspace!!.project;assertTrue(repaired.provenance!!["repairs"]!!.toString().contains("Standard replacement; original appearance/audio differs"))
            rule.runOnUiThread{model.closeAssetRepair()};assertEquals(PublishStatus.SelfContained,preview(model,id).status)
            println("PHASE8_REPAIR explicitStandardAudio=true sourceChangeRecorded=true")
        } finally {clean(model,id)}
    }
    @Test fun explicitSingleFrameAndRecoveryMetadataReanalyzeWithoutCreatingProject(){
        val model=start();val initial=model.state.value.index.map{it.id};val root="https://fixture.example.org/root.html";val child="https://fixture.example.org/child.html";val requested=mutableListOf<String>()
        try{app().importTransportForTests=ImportTransport{u,_,c->c.check();requested+=u;val bytes=when(u){root->"<iframe src='child.html'></iframe>".toByteArray();child->"<iframe src='nested.html'></iframe><script>new CanvasMasao.Game({map0:'A....'},'game');</script>".toByteArray();else->app().assets.open("masao/${u.substringAfterLast('/')}").use{it.readBytes()}};RemoteResource(u,u,bytes,"text/html")}
            rule.runOnUiThread{model.openRemoteImport();model.remoteUrl(root);model.analyzeRemoteImport()};rule.waitUntil(30_000){!model.state.value.remoteImport.working};assertFalse(child in requested)
            rule.runOnUiThread{model.analyzeFrame(child)};rule.waitUntil(30_000){!model.state.value.remoteImport.working};assertNull(model.state.value.remoteImport.error);assertEquals(1,model.state.value.remoteImport.frameDepth);assertTrue(requested.none{it.endsWith("nested.html")})
            val saved=model.state.value.importRecovery!!;assertEquals(child,saved.originalUrl);assertEquals(root,saved.frameParent);assertEquals("Preview",saved.stage);assertNotNull(saved.selectedIdentity);assertFalse(File(app().filesDir,"remote-import-recovery.json").readText().contains("<iframe"))
            val disk=ImportRecoveryStore(File(app().filesDir,"remote-import-recovery.json")).load();assertEquals(saved,disk);val before=requested.size;val resumedAt=SystemClock.elapsedRealtime()
            rule.runOnUiThread{model.resumeImportRecovery()};rule.waitUntil(30_000){!model.state.value.remoteImport.working};assertTrue(requested.size>before);assertEquals(initial,model.state.value.index.map{it.id})
            println("PHASE8_FRAME depth=1 explicitOnly=true recoveryReanalysis=true elapsedMs=${SystemClock.elapsedRealtime()-resumedAt} metadataBytes=${File(app().filesDir,"remote-import-recovery.json").length()}")
        }finally{clean(model,null)}
    }
    @Test fun counterfactualFloorAdditionRemovalPlatformMoveAndDeathRemovalKeepOldTraceAndWorkspace(){
        val model=start()
        for(scenario in listOf("floor-add","floor-remove","platform-move","death-remove")) {
            var id:String?=null
            try{id=open(model,fixture(if(scenario=="death-remove")"death" else if(scenario=="platform-move")"platform" else "flat"));val source=record(model);val sourceBytes=File(app().filesDir,"analysis/$id/${source.id}.trace").takeIf{it.isFile}?.readBytes()
                val before=model.state.value.workspace!!;val layer=before.project.stages[0].layers[0]
                val changes=when(scenario){"floor-add"->listOf(Cell(48,24)to TileCode.Number(97));"floor-remove"->(46..52).map{Cell(it,25)to EMPTY};"platform-move"->(48..52).flatMap{listOf(Cell(it,25)to EMPTY,Cell(it+4,23)to TileCode.Number(91))};else->listOf(Cell(48,24)to EMPTY)}
                rule.runOnUiThread{model.execute(EditCommand.Tiles(0,0,changes.map{(cell,after)->CellChange(cell,layer[cell]!!,after)}))}
                val edited=model.state.value.workspace!!;rule.runOnUiThread{model.previewCounterfactual(source.id,source.durationMs)};rule.waitUntil(30_000){model.state.value.counterfactualPrompt!=null||model.state.value.error!=null};assertNull(model.state.value.error)
                rule.runOnUiThread{model.startCounterfactual(if(scenario=="death-remove")CounterfactualPolicy.Continue else CounterfactualPolicy.Stop)}
                try { rule.waitUntil(40_000){model.state.value.runtime?.replay?.phase in setOf(ReplayPhase.Diverged,ReplayPhase.HandedOff)||model.state.value.runtime?.failures?.isNotEmpty()==true} }
                catch(e:Throwable){println("PHASE8_TIMEOUT scenario=$scenario runtime=${model.state.value.runtime?.replay} errors=${model.state.value.analysis.errors} js=${eval("JSON.stringify({summary:RuntimeReplay.summary(),frame:RuntimeTelemetry.frames,inputTotal:RuntimeInput.total,inputComplete:RuntimeInput.complete,halt:RuntimeTelemetry.halt})")}");throw e}
                assertTrue(model.state.value.runtime!!.failures.toString(),model.state.value.runtime!!.failures.isEmpty())
                val result=model.state.value.runtime!!.replay!!.counterfactual!!;assertTrue(result.checks>0);assertNotNull("$scenario result=$result",result.firstDivergence);assertEquals(edited,model.state.value.workspace)
                assertEquals("true",eval("(()=>{const c=document.querySelector('#game>canvas[data-counterfactual-frozen]');if(!c||c.width===0)return false;const p=c.getContext('2d').getImageData(0,0,c.width,c.height).data;return p.some((v,i)=>i%4!==3&&v!==p[i%4])})()"))
                println("PHASE8_COUNTERFACTUAL scenario=$scenario ${CounterfactualComparison.encode(result)}");if(scenario=="floor-remove")screenshot("counterfactual-divergence")
                val experiment=stop(model);assertNotNull(experiment.counterfactual);assertNull(experiment.replayParent);assertEquals(source.id,experiment.counterfactual!!["sourceTrace"]!!.jsonPrimitive.content);assertTrue(experiment.inputs!!.events.any{it.source==InputSource.Replay})
                assertEquals(source.samples[0],model.state.value.analysis.sessions.single{it.id==source.id}.samples[0]);if(sourceBytes!=null)assertArrayEquals(sourceBytes,File(app().filesDir,"analysis/$id/${source.id}.trace").readBytes())
                assertEquals(edited,model.state.value.workspace);TraceCodec.write(experiment,File(rule.activity.getExternalFilesDir(null),"phase8-$scenario.trace"))
            }finally{clean(model,id)}
        }
    }
    @Test fun counterfactualManualTakeoverRecordsCurrentPrefixAndManualChildInputs(){
        val model=start();var id:String?=null
        try{id=open(model);val source=record(model);val w=model.state.value.workspace!!;val cell=Cell(48,24);rule.runOnUiThread{model.execute(EditCommand.Tiles(0,0,listOf(CellChange(cell,w.project.stages[0].layers[0][cell]!!,TileCode.Number(97)))));model.previewCounterfactual(source.id,source.durationMs)}
            rule.waitUntil(30_000){model.state.value.counterfactualPrompt!=null};rule.runOnUiThread{model.startCounterfactual(CounterfactualPolicy.TakeOver)};rule.waitUntil(30_000){model.state.value.runtime?.replay?.phase in setOf(ReplayPhase.HandedOff,ReplayPhase.Diverged)};assertEquals(ReplayPhase.HandedOff,model.state.value.runtime!!.replay!!.phase)
            println("PHASE8_MANUAL_JS ${eval("JSON.stringify({summary:RuntimeReplay.summary(),frame:RuntimeTelemetry.frames,inputTotal:RuntimeInput.total,inputComplete:RuntimeInput.complete,halt:RuntimeTelemetry.halt,q:RuntimeTelemetry.q.length,events:RuntimeTelemetry.events})")}")
            assertEquals("0",eval("RuntimeInput.held.size"));eval("RuntimeInput.dispatch(37,true,'Synthetic')");Thread.sleep(200);eval("RuntimeInput.dispatch(37,false,'Synthetic')");val experiment=stop(model)
            println("PHASE8_MANUAL_DEBUG capability=${experiment.replayCapability} end=${experiment.end} events=${experiment.events} complete=${experiment.inputs?.complete} errors=${model.state.value.analysis.errors}")
            assertEquals(ReplayCapability.FullInput,experiment.replayCapability);assertTrue(experiment.inputs!!.events.any{it.source==InputSource.Replay});assertTrue(experiment.inputs!!.events.any{it.keyCode==37&&it.source==InputSource.Synthetic});assertNotNull(experiment.counterfactual!!["result"]!!.jsonObject["takeoverFrame"])
            assertEquals(experiment.samples[0].frame,0);println("PHASE8_MANUAL fullCurrentPrefix=true newTrace=${experiment.id} historical=${source.id}")
        }finally{clean(model,id)}
    }
    @Test fun comparisonOverlayShowsBothPathsAndFirstMarkerAfterReopen(){
        val model=start();var id:String?=null
        fun stageView(v:View):StageCanvasView?=if(v is StageCanvasView)v else if(v is ViewGroup)(0 until v.childCount).firstNotNullOfOrNull{stageView(v.getChildAt(it))}else null
        fun colors():List<Int> {
            var counts=listOf<Int>()
            rule.runOnUiThread {
                val view=stageView(rule.activity.window.decorView)!!
                val bitmap=android.graphics.Bitmap.createBitmap(view.width,view.height,android.graphics.Bitmap.Config.ARGB_8888)
                view.draw(android.graphics.Canvas(bitmap));val pixels=IntArray(view.width*view.height);bitmap.getPixels(pixels,0,view.width,0,0,view.width,view.height)
                counts=listOf(0xffffdf80.toInt(),0xff5fe7e2.toInt(),0xffff8190.toInt()).map{color->pixels.count{it==color}}
                File(rule.activity.getExternalFilesDir(null),"phase8-overlay-canvas.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                println("PHASE8_OVERLAY_STATE ${view.inputDiagnostic()} size=${view.width}x${view.height} visible=${model.state.value.analysis.visible} actual=${model.state.value.analysis.counterfactual?.actual?.samples?.size} source=${model.state.value.analysis.counterfactual?.source?.samples?.size} result=${model.state.value.analysis.counterfactual?.result}")
                bitmap.recycle()
            };return counts
        }
        try {
            id=open(model);val source=record(model);val w=model.state.value.workspace!!;val layer=w.project.stages[0].layers[0]
            rule.runOnUiThread{model.execute(EditCommand.Tiles(0,0,(46..52).map{CellChange(Cell(it,25),layer[Cell(it,25)]!!,EMPTY)}));model.previewCounterfactual(source.id,source.durationMs)}
            rule.waitUntil(30_000){model.state.value.counterfactualPrompt!=null};rule.runOnUiThread{model.startCounterfactual(CounterfactualPolicy.Stop)};rule.waitUntil(30_000){model.state.value.runtime?.replay?.phase==ReplayPhase.Diverged};val experiment=stop(model)
            rule.runOnUiThread{model.back();model.open(id)};rule.waitUntil(30_000){model.state.value.workspace?.project?.id==id&&model.state.value.analysis.counterfactual?.actual?.id==experiment.id}
            assertEquals(source.id,model.state.value.analysis.counterfactual!!.source!!.id)
            rule.runOnUiThread{model.camera(Camera(40f,20f,.7f));model.analysis{it.copy(paths=false,deaths=false,heat=false,jumps=false,comparisonPaths=true,panel=false)}};rule.waitForIdle()
            Thread.sleep(250);rule.waitForIdle();screenshot("comparison-overlay");val visible=colors();assertTrue("historical/current/marker pixels=$visible",visible.all{it>5})
            rule.runOnUiThread{model.analysis{it.copy(comparisonPaths=false)}};rule.waitForIdle();assertEquals(listOf(0,0,0),colors())
            println("PHASE8_OVERLAY reopened=true historicalDashedCurrentSolidFirstMarkerPixels=$visible toggleHidesAll=true")
        }finally{clean(model,id)}
    }
    @Test fun prepareProcessDeathRecoveryMetadata(){
        val model=start();val url="https://fixture.example.org/process-recovery.html"
        app().importTransportForTests=ImportTransport{u,_,c->c.check();RemoteResource(u,u,if(u==url)MasaoAdapter.export(fixture()).toByteArray() else app().assets.open("masao/${u.substringAfterLast('/')}").use{it.readBytes()},null)}
        rule.runOnUiThread{model.openRemoteImport();model.remoteUrl(url);model.analyzeRemoteImport()};rule.waitUntil(30_000){!model.state.value.remoteImport.working};assertNull(model.state.value.remoteImport.error)
        rule.waitUntil(30_000){model.state.value.importRecovery?.stage=="Preview"};assertEquals(url,ImportRecoveryStore(File(app().filesDir,"remote-import-recovery.json")).load()!!.originalUrl)
        app().importTransportForTests=null;println("PHASE8_PROCESS recoveryPrepared=true")
    }
    @Test fun restoreAfterActualProcessDeathAndReanalyze(){
        val model=vm();rule.waitUntil(30_000){!model.state.value.loading};rule.waitUntil(30_000){model.state.value.importRecovery!=null};val saved=model.state.value.importRecovery!!
        assertEquals("https://fixture.example.org/process-recovery.html",saved.originalUrl);assertFalse(model.state.value.remoteImport.visible)
        val initial=model.state.value.index.map{it.id};var pageRequests=0
        app().importTransportForTests=ImportTransport{u,_,c->c.check();if(u==saved.originalUrl)pageRequests++;RemoteResource(u,u,if(u==saved.originalUrl)MasaoAdapter.export(fixture()).toByteArray() else app().assets.open("masao/${u.substringAfterLast('/')}").use{it.readBytes()},null)}
        val resumedAt=SystemClock.elapsedRealtime()
        try{rule.onNodeWithText("再解析する").performClick();rule.waitUntil(30_000){!model.state.value.remoteImport.working};assertNull(model.state.value.remoteImport.error);assertEquals(1,pageRequests);assertEquals(initial,model.state.value.index.map{it.id});assertNotNull(model.state.value.remoteImport.result)
            println("PHASE8_PROCESS actualProcessRestart=true networkReanalysis=true noHtmlCache=true reanalysisElapsedMs=${SystemClock.elapsedRealtime()-resumedAt} metadataBytes=${File(app().filesDir,"remote-import-recovery.json").length()}")
        }finally{clean(model,null)}
    }
    private fun shell(command:String)=InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use{android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use{reader->reader.readText()}}
    @Test fun representativePublishAndCounterfactualPerformanceWithUnchangedControl(){
        val model=start();var id:String?=null
        val label=InstrumentationRegistry.getArguments().getString("phase8Label")?:"debug"
        fun measure(name:String,run:()->Unit) {
            shell("dumpsys gfxinfo jp.masaomaker reset");val began=SystemClock.elapsedRealtime();val cpu=Process.getElapsedCpuTime();val pss=Debug.getPss();val gc=Debug.getRuntimeStats()
            run();val gfx=shell("dumpsys gfxinfo jp.masaomaker");File(rule.activity.getExternalFilesDir(null),"phase8-$label-$name-gfxinfo.txt").writeText(gfx)
            println("PHASE8_PERFORMANCE label=$label mode=$name elapsedMs=${SystemClock.elapsedRealtime()-began} mainProcessCpuMs=${Process.getElapsedCpuTime()-cpu} pssBeforeKb=$pss pssAfterKb=${Debug.getPss()} gcBefore=$gc gcAfter=${Debug.getRuntimeStats()}")
        }
        try{id=open(model)
            measure("publish"){val plan=preview(model,id);val result=generate(model);println("PHASE8_PERFORMANCE_PACKAGE label=$label uncompressed=${plan.estimatedBytes} zip=${result.bytes} timings=${result.timingsMs}")};rule.runOnUiThread{model.dismissPublish();model.telemetry(false);model.play()};rule.waitUntil(30_000){model.state.value.runtime?.ready==true};measure("manual"){Thread.sleep(5000)};rule.runOnUiThread{model.stopPlay()};rule.waitUntil(30_000){model.state.value.runtime==null}
            rule.runOnUiThread{model.telemetry(true);model.play()};rule.waitUntil(30_000){model.state.value.runtime?.ready==true};measure("record"){Thread.sleep(5000)};val source=stop(model)
            rule.runOnUiThread{model.previewCounterfactual(source.id,source.durationMs)};rule.waitUntil(30_000){model.state.value.runtime?.replay?.phase in setOf(ReplayPhase.HandedOff,ReplayPhase.Diverged)};assertNull(model.state.value.counterfactualPrompt);assertNull(model.state.value.runtime!!.plan!!.replay!!.counterfactual);assertEquals(ReplayPhase.HandedOff,model.state.value.runtime!!.replay!!.phase);stop(model)
            val w=model.state.value.workspace!!;val cell=Cell(100,5);rule.runOnUiThread{model.execute(EditCommand.Tiles(0,0,listOf(CellChange(cell,w.project.stages[0].layers[0][cell]!!,TileCode.Number(97)))));model.previewCounterfactual(source.id,source.durationMs)};rule.waitUntil(30_000){model.state.value.counterfactualPrompt!=null}
            measure("counterfactual"){rule.runOnUiThread{model.startCounterfactual(CounterfactualPolicy.Continue)};rule.waitUntil(30_000){model.state.value.runtime?.ready==true};eval("(()=>{let last=performance.now();window.phase8Intervals=[];const original=RuntimeReplay.step;RuntimeReplay.step=function(ap,mode){const now=performance.now();phase8Intervals.push(now-last);last=now;return original.call(this,ap,mode)};return true})()")
                rule.waitUntil(30_000){model.state.value.runtime?.replay?.phase==ReplayPhase.Diverged};val result=model.state.value.runtime!!.replay!!.counterfactual!!;assertNull(result.firstDivergence);assertEquals("NoMeaningfulObservedDivergence",result.currentOutcome)
                val intervals=MasaoAdapter.json.parseToJsonElement(eval("JSON.stringify(phase8Intervals)")).jsonPrimitive.content
                File(rule.activity.getExternalFilesDir(null),"phase8-$label-callback-intervals.json").writeText(intervals)
                println("PHASE8_PERFORMANCE_COMPARISON label=$label ${CounterfactualComparison.encode(result)} intervalCount=${MasaoAdapter.json.parseToJsonElement(intervals).jsonArray.size}")};val experiment=stop(model);assertEquals(ReplayCapability.FullInput,experiment.replayCapability)
        }finally{clean(model,id)}
    }
    @Test fun freshImportedCustomAssetTraceSupportsCurrentGeometryComparisonOffline(){
        val model=start();var id:String?=null;val url="https://fixture.example.org/phase8-remote.json"
        try{val p=fixture().copy(parameters=fixture().parameters+("filename_pattern" to "custom.gif"));val gif=app().assets.open("masao/pattern.gif").use{it.readBytes()}.also{it[it.lastIndex]=(it.last().toInt()xor 1).toByte()}
            app().importTransportForTests=ImportTransport{u,_,c->c.check();RemoteResource(u,u,if(u==url)MasaoAdapter.export(p).toByteArray() else if(u.endsWith("custom.gif"))gif else app().assets.open("masao/${u.substringAfterLast('/')}").use{it.readBytes()},null)}
            rule.runOnUiThread{model.openRemoteImport();model.remoteUrl(url);model.analyzeRemoteImport()};rule.waitUntil(30_000){!model.state.value.remoteImport.working};assertNull(model.state.value.remoteImport.error)
            rule.runOnUiThread{model.commitRemoteImport(true)};rule.waitUntil(30_000){model.state.value.workspace!=null};id=model.state.value.workspace!!.project.id;assertTrue(model.state.value.workspace!!.project.localAssets.isNotEmpty())
            val source=record(model);val before=model.state.value.workspace!!;val cell=Cell(48,24);rule.runOnUiThread{model.execute(EditCommand.Tiles(0,0,listOf(CellChange(cell,before.project.stages[0].layers[0][cell]!!,TileCode.Number(97)))));model.previewCounterfactual(source.id,source.durationMs)};rule.waitUntil(30_000){model.state.value.counterfactualPrompt!=null||model.state.value.error!=null};assertNull(model.state.value.error)
            app().importTransportForTests=ImportTransport{_,_,_->error("offline comparison must not fetch a URL")}
            rule.runOnUiThread{model.startCounterfactual(CounterfactualPolicy.Stop)};rule.waitUntil(30_000){model.state.value.runtime?.replay?.phase==ReplayPhase.Diverged||model.state.value.runtime?.failures?.isNotEmpty()==true};assertTrue(model.state.value.runtime!!.failures.toString(),model.state.value.runtime!!.failures.isEmpty());assertNotNull(model.state.value.runtime!!.replay!!.counterfactual!!.firstDivergence)
            val experiment=stop(model);assertEquals(ReplayCapability.FullInput,experiment.replayCapability);assertNotNull(model.state.value.workspace!!.project.provenance)
            assertEquals(PublishStatus.SelfContained,preview(model,id).status);val result=generate(model);result.file.copyTo(File(rule.activity.getExternalFilesDir(null),"phase8-imported-runtime.zip"),true)
            println("PHASE8_IMPORTED_COMPARE freshCustomTrace=true offline=true source=${source.id} experiment=${experiment.id} publish=${result.sha256}")
        }finally{clean(model,id)}
    }
    @Test fun counterfactualRetryBeforeDivergenceCancelAndRecreationPreserveSource(){
        var model=start();var id:String?=null
        try{id=open(model);val source=record(model);val sourceFile=File(app().filesDir,"analysis/$id/${source.id}.trace");val hash=sourceFile.inputStream().use{ProjectArchive.sha256(it)}
            val w=model.state.value.workspace!!;val cell=Cell(48,24);rule.runOnUiThread{model.execute(EditCommand.Tiles(0,0,listOf(CellChange(cell,w.project.stages[0].layers[0][cell]!!,TileCode.Number(97)))));model.previewCounterfactual(source.id,source.durationMs)};rule.waitUntil(30_000){model.state.value.counterfactualPrompt!=null};rule.runOnUiThread{model.startCounterfactual(CounterfactualPolicy.Stop)};rule.waitUntil(30_000){model.state.value.runtime?.replay?.phase==ReplayPhase.Diverged};val divergence=model.state.value.runtime!!.replay!!.counterfactual!!.firstDivergence!!;stop(model)
            rule.runOnUiThread{model.retryBeforeDivergence()};rule.waitUntil(30_000){model.state.value.runtime?.replay?.phase in setOf(ReplayPhase.HandedOff,ReplayPhase.Diverged)};assertEquals(ReplayPhase.HandedOff,model.state.value.runtime!!.replay!!.phase)
            assertTrue(model.state.value.runtime!!.replay!!.counterfactual!!.takeoverFrame!!<divergence.frame);assertEquals("0",eval("RuntimeInput.held.size"));val retry=stop(model);assertEquals(ReplayCapability.FullInput,retry.replayCapability)
            rule.runOnUiThread{model.previewCounterfactual(source.id,source.durationMs)};rule.waitUntil(30_000){model.state.value.counterfactualPrompt!=null};rule.runOnUiThread{model.startCounterfactual(CounterfactualPolicy.Continue)};rule.waitUntil(30_000){model.state.value.runtime?.ready==true};eval("RuntimeReplay.abort('Cancelled')");val cancelled=stop(model);assertEquals("Cancelled",cancelled.counterfactual!!["result"]!!.jsonObject["currentOutcome"]!!.jsonPrimitive.content)
            rule.runOnUiThread{model.previewCounterfactual(source.id,source.durationMs)};rule.waitUntil(30_000){model.state.value.counterfactualPrompt!=null};rule.runOnUiThread{model.startCounterfactual(CounterfactualPolicy.Continue)};rule.waitUntil(30_000){model.state.value.runtime?.ready==true};val active=model.state.value.runtime!!.plan!!.trace!!.id
            rule.activityRule.scenario.recreate();model=vm();rule.waitUntil(30_000){model.state.value.runtime==null&&model.state.value.analysis.sessions.any{it.id==active}};val interrupted=model.state.value.analysis.sessions.single{it.id==active};assertTrue(interrupted.end in setOf(TraceEnd.Background,TraceEnd.Interrupted));assertEquals(ReplayCapability.Unsupported,interrupted.replayCapability)
            assertEquals(hash,sourceFile.inputStream().use{ProjectArchive.sha256(it)});assertTrue(model.state.value.workspace!!.session.history.undo.isNotEmpty());println("PHASE8_CF_LIFECYCLE retry1x=true cancelled=true recreationInterrupted=true sourcePreserved=true")
        }finally{clean(model,id)}
    }
}
