package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Generates reviewable packages for the ordinary-page browser smoke test. Never deploys a website. */
class Phase8PublicPackageTest {
    private val root=File(System.getProperty("masao.projectRoot"))
    private val assetDir=File(root,"app/src/main/assets/masao")
    private val bundled=assetDir.listFiles()!!.associate{it.name to PublishSource.file(it.name,it)}
    private val output=File(System.getProperty("masao.evidence"), "phase8-web").apply{mkdirs()}
    private fun fixture():MasaoProject {
        val p=MasaoProject.blank("通常公開ページ",80,30)
        return p.replaceLayer(0,0,MapLayer(LayerKind.MAIN,List(30){y->List(80){x->when{y==24&&x==30->TileCode.Number(65);y==25->TileCode.Number(97);else->EMPTY}}})).copy(parameters=p.parameters+mapOf("se_switch" to "2","time_max" to "1000","game_speed" to "16"))
    }
    private fun packageGame(name:String,p:MasaoProject,local:Map<String,PublishSource> = emptyMap(),keys:Map<String,PublishSource> = emptyMap()):JsonObject {
        val before=SnapshotCodec.encode(Workspace(p));val tool=WebPublish(bundled,local,keys);val plan=tool.preview(p);assertTrue(plan.findings.toString(),plan.canPublish);assertEquals(PublishStatus.SelfContained,plan.status)
        val result=tool.generate(plan,File(output,"$name.zip"));assertEquals(before,SnapshotCodec.encode(Workspace(p)))
        return buildJsonObject{put("name",name);put("sha256",result.sha256);put("bytes",result.bytes);put("stages",p.stages.size);put("source",p.provenance?.get("sourceUrl")?:JsonNull);put("timings",JsonObject(result.timingsMs.mapValues{JsonPrimitive(it.value)}));put("renames",JsonArray(plan.renamed.map{JsonPrimitive("${it.original} -> ${it.destination}")}))}
    }
    @Test fun generateStandardLegacyAdvancedCustomImageSoundAndControlledExtensionPackages(){
        val records=mutableListOf<JsonObject>();val p=fixture();records+=packageGame("standard",p)
        val legacy="<applet code='MasaoConstruction.class'>"+(0 until 30).joinToString(""){y->(0..2).joinToString(""){section->"<param name='map$section-$y' value='"+(if(y==25)"a".repeat(60)else if(y==24&&section==0)".".repeat(30)+"A"+".".repeat(29)else".".repeat(60))+"'>"}}+"<param name='se_switch' value='2'><param name='time_max' value='1000'></applet>"
        records+=packageGame("legacy",MasaoAdapter.import(legacy,"旧Java版から公開"))
        records+=packageGame("advanced",p.copy(stages=List(3){p.stages[0]}))
        val image=File(assetDir,"pattern.gif").readBytes().also{it[it.lastIndex]=(it.last().toInt()xor 1).toByte()};val audio=File(assetDir,"jump.wav").readBytes().also{it[it.lastIndex]=(it.last().toInt()xor 1).toByte()}
        val custom=p.copy(parameters=p.parameters+mapOf("filename_pattern" to "日本語 素材.gif","se_switch" to "1","se_filename" to "1","filename_se_jump" to "音 jump.au","audio_se_switch_wave" to "1","audio_se_switch_mp3" to "2","audio_se_switch_ogg" to "2"),localAssets=mapOf("日本語 素材.gif" to "image","音 jump.wav" to "sound"),assetFormats=mapOf("image" to "gif","sound" to "wav"))
        val sources=mapOf("日本語 素材.gif" to PublishSource.bytes("日本語 素材.gif",image),"音 jump.wav" to PublishSource.bytes("音 jump.wav",audio))
        records+=packageGame("custom-image-sound",custom,sources,mapOf("image" to sources.getValue("日本語 素材.gif"),"sound" to sources.getValue("音 jump.wav")))
        val callback="function(g,mode,x,y,ap){window.phase8PublicCalls=(window.phase8PublicCalls||0)+1;window.phase8Public={mode:mode,x:ap.getMyXReal(),y:ap.getMyYReal(),ground:ap.isRideGround()};}"
        records+=packageGame("formal-jss",p.copy(runtimeExtra=buildJsonObject{put("userJSCallback",callback)}))
        val url="https://fixture.example.org/game/index.html";val resources=mutableMapOf(url to MasaoAdapter.exportHtml(custom).toByteArray())
        sources.forEach{(name,src)->resources[RemoteUrlPolicy.resolve(url,name)]=src.open().use{it.readBytes()}}
        bundled.forEach{(name,src)->resources[RemoteUrlPolicy.resolve(url,name)]=src.open().use{it.readBytes()}}
        val hashes=assetDir.listFiles()!!.filter{it.extension in ImportedAssetFormats.mimeTypes}.associate{it.name to it.inputStream().use(ProjectArchive::sha256)}
        val coordinator=RemoteImportCoordinator(ImportTransport{u,limit,c->c.check();val bytes=resources[u]?:error("missing controlled resource $u");require(bytes.size<=limit);RemoteResource(u,u,bytes,null)},hashes)
        val analyzed=coordinator.analyze(url);val prepared=coordinator.prepare(analyzed,0,true)
        val imported=prepared.workspace.project;val edited=imported.replaceLayer(0,0,imported.stages[0].layers[0].patch(mapOf(Cell(40,24)to TileCode.Number(97))))
        val keys=prepared.files.mapKeys{it.key.substringBeforeLast('.')}.mapValues{(key,bytes)->PublishSource.bytes(edited.assetFilename(key),bytes)}
        val refs=edited.localAssets.mapValues{(_,key)->keys.getValue(key)}
        records+=packageGame("imported-edited",edited,refs,keys)
        if(System.getProperty("phase8.webCheck")=="true"){
            val live=coordinator.let{RemoteImportCoordinator(PublicImportTransport(),hashes)}.analyze("https://ryo-9399.github.io/Samples/game01.html")
            val importedLive=RemoteImportCoordinator().prepare(live,0,true);val project=importedLive.workspace.project
            val cell=Cell(10,(project.stages[0].height-4).coerceAtLeast(0));val editedLive=project.replaceLayer(0,0,project.stages[0].layers[0].patch(mapOf(cell to TileCode.Number(97))))
            val liveKeys=importedLive.files.mapKeys{it.key.substringBeforeLast('.')}.mapValues{(key,bytes)->PublishSource.bytes(editedLive.assetFilename(key),bytes)}
            records+=packageGame("real-imported-edited",editedLive,editedLive.localAssets.mapValues{(_,key)->liveKeys.getValue(key)},liveKeys)
        }
        File(System.getProperty("masao.evidence"), "phase8/public-packages.json").apply { parentFile.mkdirs() }.apply{parentFile.mkdirs();writeText(JsonArray(records).toString())}
        records.forEach{println("PHASE8_PACKAGE $it")}
    }
}
