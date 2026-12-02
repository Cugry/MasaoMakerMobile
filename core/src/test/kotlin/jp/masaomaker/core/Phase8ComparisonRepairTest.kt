package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Phase8ComparisonRepairTest {
    private val root=File(System.getProperty("user.dir")).let{if(File(it,"app").isDirectory)it else it.parentFile}
    private fun project()=MasaoProject.blank("比較",60,30)
    private fun sample(frame:Int)=TraceSample(frame*40L,0,64f+frame,1088f,100,100,1,1,frame,100,3,0,0)
    private fun trace(p:MasaoProject,context:Boolean=true):TraceSession {
        val base=TraceSession(projectId=p.id,sourceModifiedAt=p.modifiedAt,startedAt=1,endedAt=null,launchMode=TraceLaunchMode.NormalPlay,stage=0,start=null,widths=intArrayOf(60),heights=intArrayOf(30),intervalMs=33,telemetryVersion=2,
            inputs=InputTimeline(),runtimeIdentity=WebPublish.RUNTIME_HASH,revisions=GeometryRevision.capture(p),executionContext=if(context)buildJsonObject{put("compatibility",OriginalRuntimeCompatibilityValidator.inspect(p,emptySet()).status.name);put("assetsHash","hash")}else null)
        return TraceBuilder(base).apply{repeat(12){add(sample(it))};input(0,0,39,InputAction.Press,InputSource.Touch);input(300,8,39,InputAction.Release,InputSource.Touch)}.snapshot(TraceEnd.Stopped,2)
    }
    @Test fun differentGeometryIsEligibleWithoutRestoringHistoricalMapAndUnchangedIsRedirectable(){
        val p=project();val source=trace(p);val edited=p.replaceLayer(0,0,p.stages[0].layers[0].patch(mapOf(Cell(2,24)to TileCode.Number(97))))
        val result=CounterfactualComparison.eligibility(source,edited,GeometryRevision.capture(edited),emptySet())
        assertFalse(result.unchanged);assertEquals(1,result.changedRegions.getValue(0).size);assertEquals(source.revisions,trace(p).revisions)
        assertTrue(CounterfactualComparison.eligibility(source,p,GeometryRevision.capture(p),emptySet()).unchanged)
    }
    @Test fun incompletePositionOnlyGapLimitPfhAndMissingContextAreNotSilentlyUpgraded(){
        val p=project();val s=trace(p)
        listOf(s.copy(inputs=null),s.copy(end=TraceEnd.Limit),s.copy(end=TraceEnd.Interrupted),s.copy(launchMode=TraceLaunchMode.PlayFromHere,start=Cell(2,24)),s.copy(runtimeIdentity=null)).forEach{v->assertThrows(Exception::class.java){CounterfactualComparison.eligibility(v,p,GeometryRevision.capture(p),emptySet())}}
        val custom=p.copy(localAssets=mapOf("custom.gif" to "key"));assertThrows(Exception::class.java){CounterfactualComparison.eligibility(trace(p,false),custom,GeometryRevision.capture(custom),setOf("key"))}
    }
    @Test fun currentExtensionsPartialExtractionMissingResourcesAndIncompatibleClassAreRejected(){
        val p=project();val s=trace(p)
        listOf(p.copy(runtimeExtra=buildJsonObject{put("userJSCallback","function(g){}")}),p.copy(provenance=buildJsonObject{put("extraction","Partial")})).forEach{v->assertThrows(Exception::class.java){CounterfactualComparison.eligibility(s,v,GeometryRevision.capture(v),emptySet())}}
        assertThrows(Exception::class.java){CounterfactualComparison.eligibility(s,p,GeometryRevision.capture(p),emptySet(),false)}
        assertThrows(Exception::class.java){CounterfactualComparison.eligibility(s.copy(executionContext=buildJsonObject{put("compatibility","Unsupported")}),p,GeometryRevision.capture(p),emptySet())}
    }
    @Test fun legacyStandardRecordRequiresSameParametersButFreshRecordAllowsVerifiedClass(){
        val p=project();val changed=p.copy(parameters=p.parameters+("game_speed" to "40"))
        assertThrows(Exception::class.java){CounterfactualComparison.eligibility(trace(p,false),changed,GeometryRevision.capture(changed),emptySet())}
        assertTrue(CounterfactualComparison.eligibility(trace(p),changed,GeometryRevision.capture(changed),emptySet()).warnings.any{it.contains("実行設定")})
    }
    @Test fun firstDifferenceSeparatesMinorPositionFromMeaningfulStateAndMajorDeath(){
        val expected=sample(5)
        assertNull(CounterfactualComparison.compare(expected,expected))
        assertEquals(DivergenceSeverity.Minor,CounterfactualComparison.compare(expected,expected.copy(rawX=expected.rawX+8))!!.severity)
        assertEquals(DivergenceSeverity.Meaningful,CounterfactualComparison.compare(expected,expected.copy(ground=0))!!.severity)
        assertEquals(DivergenceType.Death,CounterfactualComparison.compare(expected,expected.copy(deathCount=1))!!.type)
        assertEquals(DivergenceSeverity.Major,CounterfactualComparison.compare(expected,expected.copy(rawX=expected.rawX+33))!!.severity)
        assertThrows(Exception::class.java){CounterfactualComparison.compare(expected,expected.copy(frame=6))}
    }
    @Test fun changedRegionRelationDoesNotClaimCausationAndMissingStageRegionsAreUnknown(){
        val e=sample(5);val a=e.copy(ground=0)
        assertEquals(ChangedRegionRelation.NearChangedRegion,CounterfactualComparison.compare(e,a,mapOf(0 to listOf(CellRect(0,20,16,30))))!!.relation)
        assertEquals(ChangedRegionRelation.AwayFromChangedRegion,CounterfactualComparison.compare(e,a,mapOf(0 to listOf(CellRect(32,0,48,16))))!!.relation)
        assertEquals(ChangedRegionRelation.Unknown,CounterfactualComparison.compare(e,a)!!.relation)
    }
    @Test fun comparisonMetadataRoundTripsSeparatelyFromParentPrefixAndRuntimeExport(){
        val p=project();val s=trace(p);val result=CounterfactualResult(4,6,CounterfactualComparison.compare(sample(5),sample(5).copy(ground=0)),"HistoricalDeath","SurvivedPastHistoricalDeath",6,0.3,0.1)
        assertEquals(result,CounterfactualComparison.decode(CounterfactualComparison.encode(result)))
        assertNull(CounterfactualComparison.decode(JsonObject(CounterfactualComparison.encode(result)+( "takeoverFrame" to JsonNull))).takeoverFrame)
        val experiment=s.copy(counterfactual=buildJsonObject{put("sourceTrace","old");put("result",CounterfactualComparison.encode(result))})
        val dir=Files.createTempDirectory("cf-codec").toFile()
        try{val file=File(dir,"experiment.trace");TraceCodec.write(experiment,file);val loaded=TraceCodec.read(file);assertEquals(experiment.counterfactual,loaded.counterfactual);assertEquals(experiment.executionContext,loaded.executionContext);assertNull(loaded.replayParent);assertEquals(ReplayCapability.FullInput,loaded.replayCapability)}finally{dir.deleteRecursively()}
        assertFalse(RuntimeExport.json(p).contains("counterfactual"));assertFalse(RuntimeExport.json(p).contains("executionContext"))
    }
    @Test fun repairUpdatesLayerParameterNestedReferenceAndPrivateProvenanceWithoutMutatingOriginal(){
        val original=project().copy(parameters=project().parameters+("filename_pattern" to "missing.gif"),runtimeExtra=buildJsonObject{put("option",buildJsonObject{put("image","missing.gif")})},provenance=buildJsonObject{put("assets",JsonArray(listOf(buildJsonObject{put("reference","missing.gif");put("status","Missing")})))})
        val bytes=File(root,"app/src/main/assets/masao/pattern.gif").readBytes();val repaired=AssetRepair.replace(original,"missing.gif",bytes,"https://example.org/pattern.gif")
        assertEquals(repaired.key,repaired.project.stages[0].layers[0].editorAsset);assertEquals(1,repaired.project.localAssets.size);assertEquals("missing.gif",original.parameters["filename_pattern"])
        assertEquals(repaired.project.parameters["filename_pattern"],repaired.project.runtimeExtra["option"]!!.jsonObject["image"]!!.jsonPrimitive.content)
        assertEquals("Repaired",repaired.project.provenance!!["assets"]!!.jsonArray.single().jsonObject["status"]!!.jsonPrimitive.content)
        assertFalse(RuntimeExport.json(repaired.project,setOf(repaired.key!!)).contains("repairs"))
    }
    @Test fun repairRejectsExecutablePayloadPrivateSourceAndWrongImageAudioType(){
        val p=project().copy(parameters=mapOf("filename_pattern" to "missing.gif"))
        val wav=File(root,"app/src/main/assets/masao/jump.wav").readBytes();val gif=File(root,"app/src/main/assets/masao/pattern.gif").readBytes()
        assertThrows(Exception::class.java){AssetRepair.replace(p,"missing.gif","<script>bad</script>".toByteArray())}
        assertThrows(Exception::class.java){AssetRepair.replace(p,"missing.gif",gif,"http://127.0.0.1/x")}
        assertThrows(Exception::class.java){AssetRepair.replace(p,"missing.gif",wav)}
        assertThrows(Exception::class.java){AssetRepair.replace(p,"missing.wav",gif)}
    }
    @Test fun audioRepairKeepsOtherVariantsAndStandardReplacementIsExplicit(){
        val p=project().copy(parameters=mapOf("filename_se_jump" to "missing.au"),localAssets=mapOf("missing.mp3" to "mp3"),assetFormats=mapOf("mp3" to "mp3"))
        val bytes=File(root,"app/src/main/assets/masao/jump.wav").readBytes();val r=AssetRepair.replace(p,"missing.wav",bytes)
        val stem=r.project.parameters.getValue("filename_se_jump").substringBeforeLast('.')
        assertEquals("mp3",r.project.localAssets["$stem.mp3"]);assertEquals(r.key,r.project.localAssets["$stem.wav"])
        val standard=AssetRepair.standard(p,"missing.wav","jump.wav",WebPublish.RUNTIME_HASH)
        assertEquals("jump.au",standard.project.parameters["filename_se_jump"]);assertTrue(standard.project.provenance!!["repairs"].toString().contains("differs"))
    }
    @Test fun recoveryIsOnlyBoundedMetadataSurvivesReloadAndExpires(){
        val dir=Files.createTempDirectory("import-recovery").toFile();val file=File(dir,"recovery.json");val store=ImportRecoveryStore(file)
        val value=ImportRecovery("https://example.org/game",null,"JSON|line|1|Game",JsonArray(listOf(buildJsonObject{put("url","https://example.org/pattern.gif");put("sha256",WebPublish.RUNTIME_HASH)})),"Preview",listOf("warning"),1000)
        try{store.save(value);assertEquals(value,store.load(1000));assertFalse(file.readText().contains("<html"));assertNull(store.load(1000+ImportRecoveryStore.EXPIRY_MS+1));assertFalse(file.exists())}finally{dir.deleteRecursively()}
    }
    @Test fun recoveryRejectsPrivateUrlNestedFrameExecutableCacheAndFutureOrMalformedFile(){
        assertThrows(Exception::class.java){ImportRecovery("http://192.168.0.1",null,null,JsonArray(emptyList()),"Fetching",emptyList(),1)}
        assertThrows(Exception::class.java){ImportRecovery("https://example.org",null,null,JsonArray(emptyList()),"Fetching",emptyList(),1,frameDepth=2)}
        assertThrows(Exception::class.java){ImportRecovery("https://example.org",null,null,JsonArray(listOf(buildJsonObject{put("html","<html>")})),"Fetching",emptyList(),1)}
        val dir=Files.createTempDirectory("bad-recovery").toFile();try{val file=File(dir,"recovery.json");file.writeText("{}");assertNull(ImportRecoveryStore(file).load(1));assertFalse(file.exists())}finally{dir.deleteRecursively()}
    }
}
