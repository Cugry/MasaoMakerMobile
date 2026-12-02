package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.ZipFile
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections

class Phase8PublishTest {
    @Test fun eightyMegabytesOfAssetsAreHashedAndZippedThroughBoundedStreams() {
        val header=File(root,"app/src/main/assets/masao/pattern.gif").readBytes();val padding=1024*1024L
        val local=(0 until 80).associate { n ->
            val name="large-$n.gif"
            name to PublishSource(name,header.size+padding+1) {
                val zero=object:InputStream(){var remaining=padding;override fun read():Int=if(remaining-- >0)0 else -1;override fun read(b:ByteArray,off:Int,len:Int):Int {if(remaining<=0)return -1;val count=minOf(remaining,len.toLong()).toInt();java.util.Arrays.fill(b,off,off+count,0.toByte());remaining-=count;return count}}
                SequenceInputStream(Collections.enumeration(listOf(header.inputStream(),zero,byteArrayOf(n.toByte()).inputStream())))
            }
        }
        val p=project().copy(localAssets=local.keys.associateWith{it.substringBeforeLast('.')},runtimeExtra=buildJsonObject{put("futureAssets",JsonArray(local.keys.map{buildJsonObject{put("image",it)}}))})
        val tool=publisher(local,local.mapKeys{it.key.substringBeforeLast('.')});val plan=tool.preview(p);assertTrue(plan.findings.toString(),plan.canPublish);assertTrue(plan.estimatedBytes>80L*1024*1024)
        val dir=Files.createTempDirectory("publish-large").toFile();try{val result=tool.generate(plan,File(dir,"large.zip"));assertEquals(80,plan.renamed.size);assertTrue(result.bytes<plan.estimatedBytes);tool.verify(result.file);println("PHASE8_LARGE_PUBLISH uncompressed=${plan.estimatedBytes} zip=${result.bytes} files=${plan.files.size} timings=${result.timingsMs}")}finally{dir.deleteRecursively()}
    }
    private val root = File(System.getProperty("masao.projectRoot"))
    private val sources = File(root, "app/src/main/assets/masao").listFiles()!!.associate { it.name to PublishSource.file(it.name, it) }
    private fun project() = MasaoProject.blank("公開 test",60,30)
    private fun publisher(local:Map<String,PublishSource> = emptyMap(), keys:Map<String,PublishSource> = emptyMap()) = WebPublish(sources,local,keys)
    private fun changed(name:String):PublishSource { val b=File(root,"app/src/main/assets/masao/pattern.gif").readBytes(); b[b.lastIndex]=(b.last().toInt() xor 1).toByte(); return PublishSource.bytes(name,b) }
    @Test fun standardPackageIncludesOriginalRuntimeAndSelfTestsHashesWithoutPrivateFields() {
        val p=project().copy(provenance=buildJsonObject{put("sourceUrl","https://private-source.example/secret")})
        val before=SnapshotCodec.encode(Workspace(p));val plan=publisher().preview(p,42)
        assertTrue(plan.findings.toString(),plan.canPublish);assertEquals(PublishStatus.SelfContained,plan.status)
        val file=Files.createTempDirectory("publish").toFile().resolve("game.zip")
        val result=publisher().generate(plan,file);val manifest=publisher().verify(file)
        assertEquals(WebPublish.RUNTIME_HASH,manifest["runtimeSha256"]!!.jsonPrimitive.content)
        ZipFile(file).use { zip -> assertTrue(zip.getEntry("CanvasMasao.js")!=null);assertTrue(zip.getEntry("maps/stage.json")!=null)
            val html=zip.getInputStream(zip.getEntry("index.html")).reader().readText();assertFalse(html.contains("private-source"));assertFalse(html.contains("RuntimeReplay"));assertFalse(html.contains("RuntimeTelemetry")) }
        assertEquals(before,SnapshotCodec.encode(Workspace(p)));assertTrue(result.bytes>0)
    }
    @Test fun customNamesAreRewrittenOnlyInDerivedDocumentIncludingNestedReferences() {
        val s=changed("雪 と花.gif");val p=project().copy(parameters=mapOf("filename_title" to s.name),localAssets=mapOf(s.name to "k"),
            advancedExtra=buildJsonObject{put("future",buildJsonObject{put("image",s.name);put("literal",s.name)})})
        val plan=publisher(mapOf(s.name to s),mapOf("k" to s)).preview(p)
        assertTrue(plan.findings.toString(),plan.canPublish);val destination=plan.renamed.first().destination
        assertTrue(destination.startsWith("assets/image-"));assertEquals(s.name,p.parameters["filename_title"])
        assertEquals(destination,plan.derived.parameters["filename_title"]);assertEquals(s.name,plan.derived.advancedExtra["future"]!!.jsonObject["literal"]!!.jsonPrimitive.content)
        assertEquals(destination,plan.derived.advancedExtra["future"]!!.jsonObject["image"]!!.jsonPrimitive.content)
    }
    @Test fun explicitLayerImageOverridesOldParameterAndPublishesActualLayerAsset() {
        val p=project();val s=changed("k.png")
        val q=p.replaceLayer(0,0,p.stages[0].layers[0].copy(editorAsset="k",useDefaultSprite=false)).copy(parameters=mapOf("filename_pattern" to "old-missing.gif"))
        val plan=publisher(keys=mapOf("k" to s)).preview(q)
        assertTrue(plan.findings.toString(),plan.canPublish);assertEquals(plan.derived.parameters["filename_pattern"],plan.derived.stages[0].layers[0].extra["src"]!!.jsonPrimitive.content)
    }
    @Test fun missingAndWrongCaseReferencesBlockInsteadOfSubstitutingStandardAsset() {
        listOf("missing.gif","Pattern.gif").forEach { ref -> val plan=publisher().preview(project().copy(parameters=mapOf("filename_title" to ref)))
            assertFalse(plan.canPublish);assertTrue(plan.findings.any { it.error && it.reference==ref }) }
    }
    @Test fun encodedTraversalAbsolutePathsAndExecutableUrisAreRejected() {
        listOf("../foo.png","%2e%2e/foo.png","/foo.png","C:/foo.png","file:///foo.png","javascript:alert(1)","data:image/png,abc","a\\b.png","a//b.png","a.png?x=1","CON.png").forEach { ref ->
            val plan=publisher().preview(project().copy(parameters=mapOf("filename_title" to ref)));assertFalse(ref,plan.canPublish) }
    }
    @Test fun externalPublicUrlIsExplicitDependencyButCredentialsOrPrivateAddressBlock() {
        val plan=publisher().preview(project().copy(parameters=mapOf("filename_title" to "https://example.org/title.gif")))
        assertTrue(plan.canPublish);assertEquals(PublishStatus.ExternalDependencies,plan.status);assertEquals(1,plan.external.size)
        assertFalse(publisher().preview(project().copy(parameters=mapOf("filename_title" to "https://user:pass@example.org/title.gif"))).canPublish)
    }
    @Test fun inputCaseCollisionsAreVisibleAndResolveToDifferentContentNames() {
        val a=changed("Title.gif");val b=sources.getValue("title.gif")
        val p=project().copy(parameters=mapOf("filename_title" to "Title.gif","filename_ending" to "title.gif"),localAssets=mapOf("Title.gif" to "a","title.gif" to "b"))
        val plan=publisher(mapOf("Title.gif" to a,"title.gif" to b),mapOf("a" to a,"b" to b)).preview(p)
        assertTrue(plan.findings.toString(),plan.canPublish);assertTrue(plan.findings.any{it.code=="case-rename"});assertNotEquals(plan.derived.parameters["filename_title"],plan.derived.parameters["filename_ending"])
    }
    @Test fun audioStemRenamePreservesEnabledFormatsAndRejectsMissingEnabledFormat() {
        val wav=sources.getValue("jump.wav")
        val p=project().copy(parameters=mapOf("filename_se_jump" to "custom.au","audio_se_switch_mp3" to "2","audio_se_switch_ogg" to "2"),localAssets=mapOf("custom.wav" to "k"))
        val plan=publisher(mapOf("custom.wav" to wav),mapOf("k" to wav)).preview(p)
        assertTrue(plan.findings.toString(),plan.canPublish);val stem=plan.derived.parameters.getValue("filename_se_jump").substringBeforeLast('.')
        assertTrue(plan.files.any{it.path=="$stem.wav"});assertFalse(publisher(mapOf("custom.wav" to wav),mapOf("k" to wav)).preview(p.copy(parameters=p.parameters-"audio_se_switch_mp3")).canPublish)
    }
    @Test fun unsupportedImageOrAudioFormatDoesNotBecomePublishable() {
        val s=PublishSource.bytes("not.gif","<script>evil()</script>".toByteArray());val p=project().copy(parameters=mapOf("filename_title" to "not.gif"))
        assertFalse(publisher(mapOf("not.gif" to s)).preview(p).canPublish)
        val q=project().copy(parameters=mapOf("filename_se_jump" to "bad.au"));assertFalse(publisher(mapOf("bad.wav" to s)).preview(q).canPublish)
    }
    @Test fun audioPayloadIsNotAcceptedAsAnImageAndNestedAudioAndLayerImagesAreValidated() {
        val wav=PublishSource.file("wrong.gif",File(root,"app/src/main/assets/masao/jump.wav"))
        assertFalse(publisher(mapOf("wrong.gif" to wav)).preview(project().copy(parameters=mapOf("filename_pattern" to "wrong.gif"))).canPublish)
        val p=project().copy(runtimeExtra=buildJsonObject{put("future",buildJsonObject{put("filename_se_jump","missing.au")})})
        assertTrue(publisher().preview(p).findings.any{it.code=="missing-audio"})
        val layer=project().stages[0].layers[0].copy(extra=buildJsonObject{put("future",buildJsonObject{put("image","missing-extra.gif")})})
        assertTrue(publisher().preview(project().replaceLayer(0,0,layer)).findings.any{it.reference=="missing-extra.gif"&&it.error})
    }
    @Test fun duplicateOutputAndMutatedResourceFailBeforeReturningSuccessfulZip() {
        val tool=publisher();val plan=tool.preview(project());val file=Files.createTempDirectory("broken").toFile().resolve("game.zip")
        assertThrows(IllegalArgumentException::class.java){tool.generate(plan.copy(files=plan.files+plan.files.first()),file)}
        val mutable=File(file.parentFile,"mutable.gif").apply{writeBytes(File(root,"app/src/main/assets/masao/title.gif").readBytes())}
        val s=PublishSource.file("mutable.gif",mutable);val q=project().copy(parameters=mapOf("filename_title" to "mutable.gif"));val customTool=publisher(mapOf("mutable.gif" to s));val preview=customTool.preview(q)
        mutable.writeBytes(mutable.readBytes().also{it[it.lastIndex]=(it.last().toInt() xor 1).toByte()})
        assertThrows(IllegalArgumentException::class.java){customTool.generate(preview,file)};assertFalse(file.exists());assertFalse(File(file.parentFile,"game.zip.pending").exists())
    }
    @Test fun manifestTamperUnsafeZipAndUnknownEntriesFailSelfTest() {
        val file=Files.createTempDirectory("tamper").toFile().resolve("game.zip")
        ZipOutputStream(file.outputStream()).use{zip->listOf("../index.html","manifest.json").forEach{name->zip.putNextEntry(ZipEntry(name));zip.write("{}".toByteArray());zip.closeEntry()}}
        assertThrows(IllegalArgumentException::class.java){publisher().verify(file)}
    }
    @Test fun fourStageAndCustomPartsCompatibilityGateIsReused() {
        val p=project();assertFalse(publisher().preview(p.copy(stages=List(5){p.stages[0]})).canPublish)
        assertFalse(publisher().preview(p.copy(advancedExtra=buildJsonObject{put("customParts",buildJsonObject{put("bad",buildJsonObject{put("extends","bad")})})})).canPublish)
    }
    @Test fun formalExtensionSourceIsPreservedWithAnExplicitExecutionWarning() {
        val p=project().copy(runtimeExtra=buildJsonObject{put("userJSCallback","function(g){window.published=true}")})
        val plan=publisher().preview(p);assertTrue(plan.canPublish);assertTrue(plan.findings.any{it.code=="extension"})
        val html=plan.files.first{it.path=="index.html"}.source.open().reader().readText();assertTrue(html.contains("window.published=true"))
        assertThrows(IllegalArgumentException::class.java){RuntimeDocument.data(p,0)}
    }
    @Test fun reproducibleZipForSamePlanAndCancellationCleanup() {
        val tool=publisher();val plan=tool.preview(project(),42);val dir=Files.createTempDirectory("repeat").toFile()
        assertEquals(tool.generate(plan,File(dir,"a.zip")).sha256,tool.generate(plan,File(dir,"b.zip")).sha256)
        assertThrows(java.util.concurrent.CancellationException::class.java){tool.generate(plan,File(dir,"cancel.zip")){throw java.util.concurrent.CancellationException()}}
        assertFalse(File(dir,"cancel.zip.pending").exists())
    }
}
