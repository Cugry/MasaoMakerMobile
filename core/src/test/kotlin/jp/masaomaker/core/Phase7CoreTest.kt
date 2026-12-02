package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.net.InetAddress
import java.util.concurrent.CancellationException

class Phase7CoreTest {
    private val url = "https://example.org/game/index.html"
    private val params = "{'map0-0':'A....a', 'stage_max':'1', 'message':'猫と鳥', 'unknown':'007'}"
    private fun html(js: String) = "<title>日本語の作品</title><div id='game'></div><script>$js</script>"
    private fun extract(js: String) = MasaoHtmlExtractor.extract(html(js))
    private fun root(js: String) = extract(js).games.single().root!!
    private fun fetcher(files: Map<String, ByteArray>, requested: MutableList<String> = mutableListOf()) = ImportTransport { path, limit, cancel ->
        cancel.check(); requested += path; val bytes = files[path] ?: error("fixture missing: $path"); require(bytes.size <= limit)
        RemoteResource(path, path, bytes, if (bytes.firstOrNull()?.toInt() == 60) "text/html; charset=utf-8" else null)
    }
    private val gif = byteArrayOf(71,73,70,56,57,97,1,0,1,0)
    private fun result(js: String = "new CanvasMasao.Game($params,'game');", image: ByteArray = gif, bundled: Map<String,String> = emptyMap()): RemoteImportResult {
        return RemoteImportCoordinator(fetcher(mapOf(url to html(js).toByteArray(), "https://example.org/game/pattern.gif" to image)), bundled).analyze(url)
    }
    @Test fun directConstructorRespectsRealParamsIdOptionsOrder() {
        val r = root("new CanvasMasao.Game($params, 'game', {'bc-use-rounddown':false, future:{v:[1,2,'x']}});")
        assertEquals("007", r["params"]!!.jsonObject["unknown"]!!.jsonPrimitive.content)
        assertEquals(false, r["bc-use-rounddown"]!!.jsonPrimitive.boolean)
        assertEquals(2, r["future"]!!.jsonObject["v"]!!.jsonArray[1].jsonPrimitive.int)
    }
    @Test fun primitivesConvertToRuntimeStringsWithoutChangingExistingStrings() {
        val p = root("new CanvasMasao.Game({'map0-0':'Aa', lives:3,flag:false,n:'007'},'g');")["params"]!!.jsonObject
        assertEquals("3", p["lives"]!!.jsonPrimitive.content); assertEquals("false", p["flag"]!!.jsonPrimitive.content); assertEquals("007", p["n"]!!.jsonPrimitive.content)
    }
    @Test fun staticIdentifiersPropertyAccessSpreadTemplatesAndConcatAreSupported() {
        val r = root("const common=$params;const x={...common,caption:`作品\u0024{common.unknown}`};const p={...x,'map0-0':'A'+'..a'};new CanvasMasao.Game(p,'g');")
        assertEquals("作品007", r["params"]!!.jsonObject["caption"]!!.jsonPrimitive.content)
        assertEquals("A..a", r["params"]!!.jsonObject["map0-0"]!!.jsonPrimitive.content)
    }
    @Test fun staticArraySpreadAndExternalAdvancedAliasArePreserved() {
        val r = extract("const x=[1,2];new CanvasMasao.Game($params,'g',{'advance-map':'stage.json',future:[...x,3]});").games.single()
        assertEquals("stage.json", r.advancedUrl); assertEquals(3, r.root!!["future"]!!.jsonArray.size)
    }
    @Test fun functionInitializerCandidateUsesLocalScopeAndDoesNotExecuteFunction() {
        val r = extract("function boot(arg){const p=$params;new CanvasMasao.Game(p,'g');throw Error('must never execute')} window.onload=boot;").games.single()
        assertNotNull(r.root); assertEquals(ImportConfidence.Medium, r.confidence)
    }
    @Test fun unresolvedCallsNeverFabricateAValidMap() {
        val r = extract("const p=fetchParams();new CanvasMasao.Game(p,'g');").games.single()
        assertNull(r.root); assertEquals(ExtractionStatus.DynamicUnsupported, r.status)
    }
    @Test fun gettersAndConditionalInitializersAreNotExecuted() {
        assertNull(extract("const p={get 'map0-0'(){throw Error('x')}};new CanvasMasao.Game(p,'g');").games.single().root)
        assertNull(extract("if (x) {new CanvasMasao.Game($params,'g');}").games.single().root)
    }
    @Test fun mutationsInvalidateTheBinding() {
        val r = extract("const p=$params;p['map0-0']=unknown();new CanvasMasao.Game(p,'g');").games.single()
        assertNull(r.root)
    }
    @Test fun partialOptionsKeepKnownFieldsButFlagLostDynamicValues() {
        val r = extract("new CanvasMasao.Game($params,'g',{future:'kept',dynamic:makeValue()});").games.single()
        assertEquals(ExtractionStatus.Partial, r.status); assertEquals("kept", r.root!!["future"]!!.jsonPrimitive.content); assertFalse("dynamic" in r.root!!)
    }
    @Test fun callbacksAndHelperDeclarationsArePreservedButAndroidRejectsExecution() {
        val p = MasaoAdapter.decode(root("function cb(g){evil(g)} new CanvasMasao.Game($params,'g',{userJSCallback:cb,extensions:[{inject:function(g){evil2(g)}}]});"))
        assertTrue(p.runtimeExtra["userJSCallback"]!!.jsonPrimitive.content.contains("function cb"))
        assertTrue(p.runtimeExtra["userJS"]!!.jsonPrimitive.content.contains("function cb"))
        assertThrows(Exception::class.java) { RuntimeDocument.data(p,0) }
        assertTrue(RuntimeExport.html(p).contains("userJSCallback"))
    }
    @Test fun crossScriptBindingAndHelperSourceStayAvailable() {
        val r = MasaoHtmlExtractor.extract("<script>const p=$params;function cb(g){doSomething(g)}</script><script>new CanvasMasao.Game(p,'g',{userJSCallback:cb});</script>")
        assertTrue(r.games.single().root!!["userJS"]!!.jsonPrimitive.content.contains("function cb"))
    }
    @Test fun externalScriptsUseDocumentBaseAndDocumentOrder() {
        val seen = mutableListOf<String>()
        val r = MasaoHtmlExtractor.extract("<base href='../assets/'><script src='setup.js'></script><script>new CanvasMasao.Game(p,'g');</script>", url, loadScript = { seen += it; MasaoHtmlExtractor.Script(it,"const p=$params;") })
        assertEquals(listOf("https://example.org/assets/setup.js"), seen); assertNotNull(r.games.single().root)
    }
    @Test fun multipleGamesAndMalformedHtmlAreSelectableWithoutMixingParams() {
        val r = MasaoHtmlExtractor.extract("<title>作品<title><script>new CanvasMasao.Game($params,'one');new CanvasMasao.Game({'map0-0':'Aa','name':'second'},'two');</script>")
        // Unclosed title can consume the script as text: HTML parser follows browser semantics.
        assertTrue(r.games.isEmpty())
        val good = extract("new CanvasMasao.Game($params,'one');new CanvasMasao.Game({'map0-0':'Aa','name':'second'},'two');")
        assertEquals(2,good.games.size); assertEquals("second", good.games[1].root!!["params"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertThrows(Exception::class.java) { MasaoAdapter.import(html("new CanvasMasao.Game($params,'one');new CanvasMasao.Game($params,'two');")) }
    }
    @Test fun appletsDecodeEntitiesAndAssociateReplaceById() {
        val r = MasaoHtmlExtractor.extract("<script>JSMasao.replace('b',{'bc-use-rounddown':false});</script><applet id='a'><param name='map0-0' value='Aa'><param name='m' value='猫 &amp; 鳥'></applet><applet id='b'><param name='map0-0' value='A.a'></applet>")
        assertEquals(2,r.games.size); assertNull(r.games[0].root!!["bc-use-rounddown"])
        assertFalse(r.games[1].root!!["bc-use-rounddown"]!!.jsonPrimitive.boolean)
        assertEquals("猫 & 鳥",r.games[0].root!!["params"]!!.jsonObject["m"]!!.jsonPrimitive.content)
    }
    @Test fun replaceAllUsesOriginalRounddownDefaultAndOptions() {
        val r = MasaoHtmlExtractor.extract("<script>CanvasMasao.Game.replaceAll({future:'yes'});</script><applet><param name='map0-0' value='Aa'></applet>").games.single().root!!
        assertTrue(r["bc-use-rounddown"]!!.jsonPrimitive.boolean); assertEquals("yes", r["future"]!!.jsonPrimitive.content)
    }
    @Test fun duplicateParamsAreVisibleAndLocalImportRejectsThem() {
        val h = "<applet><param name='map0-0' value='Aa'><param name='map0-0' value='bad'></applet>"
        assertEquals(ExtractionStatus.Partial,MasaoHtmlExtractor.extract(h).games.single().status)
        assertThrows(Exception::class.java) { MasaoAdapter.import(h) }
    }
    @Test fun embeddedOwnExportIsOneDataCandidateAndPrivateFieldsDoNotLeak() {
        val prepared = RemoteImportCoordinator().prepare(result(),0,true,RuntimeFamily.FX)
        val p = prepared.workspace.project
        val snapshot = SnapshotCodec.decode(SnapshotCodec.encode(prepared.workspace))
        assertEquals(p.provenance,snapshot.project.provenance); assertEquals(p.assetFormats,snapshot.project.assetFormats)
        val text = RuntimeExport.html(p,p.localAssets.values.toSet()); assertFalse(text.contains("provenance")); assertFalse(text.contains(url)); assertFalse(text.contains("assetFormats"))
        assertEquals(1,MasaoHtmlExtractor.extract(text).games.size)
    }
    @Test fun bomHttpMetaAndJapaneseFallbackHaveDefinedPriority() {
        val japanese="猫の設定"; val utf=japanese.toByteArray(); val bom=byteArrayOf(0xef.toByte(),0xbb.toByte(),0xbf.toByte())+utf
        assertEquals(japanese,ImportCharset.decode(bom,"text/html; charset=shift_jis").text)
        assertEquals(japanese,ImportCharset.decode(japanese.toByteArray(charset("windows-31j")),"text/html; charset=Shift_JIS").text)
        val h="<meta http-equiv='Content-Type' content='text/html; charset=EUC-JP'>猫"
        assertTrue(ImportCharset.decode(h.toByteArray(charset("EUC-JP"))).text.endsWith("猫"))
        assertTrue(ImportCharset.decode(byteArrayOf(0xff.toByte()),"text/html; charset=utf-8").warnings.isNotEmpty())
    }
    @Test fun sameFilenameDoesNotDeduplicateDifferentBytes() {
        val r=result(bundled=mapOf("pattern.gif" to "deadbeef")); assertEquals(RemoteAssetStatus.Downloaded,r.candidates[0].assets.first().status)
        val identical=result(bundled=mapOf("pattern.gif" to ProjectArchive.sha256(gif.inputStream())))
        assertEquals(RemoteAssetStatus.BundledIdentical,identical.candidates[0].assets.first().status)
    }
    @Test fun missingAssetsRequireExplicitWarningAndReimportsGetFreshIds() {
        val r=result(); val coordinator=RemoteImportCoordinator()
        assertTrue(r.candidates[0].assets.any { it.status == RemoteAssetStatus.Missing })
        assertThrows(Exception::class.java) { coordinator.prepare(r,0,false,RuntimeFamily.FX) }
        assertNotEquals(coordinator.prepare(r,0,true,RuntimeFamily.FX).workspace.project.id,coordinator.prepare(r,0,true,RuntimeFamily.FX).workspace.project.id)
    }
    @Test fun externalAdvancedJsonResolvesAgainstDocumentNotScriptLocation() {
        val requests=mutableListOf<String>(); val map="""{"stages":[{"size":{"x":3,"y":2},"layers":[{"type":"main","src":"images/pattern.gif","map":[[65,46,56]]}]}],"future":{"kept":true}}"""
        val transport=fetcher(mapOf(url to "<script src='../js/init.js'></script>".toByteArray(),"https://example.org/js/init.js" to "new CanvasMasao.Game({},'g',{'advanced-map':'stage.json'});".toByteArray(),"https://example.org/game/stage.json" to map.toByteArray(),"https://example.org/game/images/pattern.gif" to gif),requests)
        val r=RemoteImportCoordinator(transport).analyze(url)
        assertEquals(3,r.candidates.single().project!!.stages[0].width); assertTrue(requests.contains("https://example.org/game/stage.json")); assertTrue(requests.contains("https://example.org/game/images/pattern.gif"))
        assertTrue(r.candidates.single().project!!.advancedExtra["future"]!!.jsonObject["kept"]!!.jsonPrimitive.boolean)
    }
    @Test fun directAdvancedJsonCanBeImportedWithEmptyParams() {
        val json="""{"stages":[{"size":{"x":1,"y":1},"layers":[{"type":"main","map":[[65]]}]}]}"""
        val r=RemoteImportCoordinator(fetcher(mapOf(url to json.toByteArray()))).analyze(url)
        assertEquals(1,r.candidates.single().project!!.stages[0].width)
    }
    @Test fun externalMapFailureNeverFallsBackSilentlyToLegacyMap() {
        val r=result("new CanvasMasao.Game($params,'g',{'advanced-map':'missing.json'});")
        assertNull(r.candidates.single().project); assertFalse(r.candidates.single().importable)
    }
    @Test fun dangerousSchemesCredentialsAndPrivateAddressesAreRejected() {
        listOf("file:///x", "content://x", "javascript:alert(1)", "data:text/html,x", "ftp://example.org", "http://user:pass@example.org/", "http://@example.org/", "http://localhost/", "http://host.local/", "https://example.org\\@127.0.0.1/").forEach { value -> assertThrows(value,Exception::class.java) { RemoteUrlPolicy.parse(value) } }
        listOf("0.0.0.0","127.0.0.1","10.1.2.3","172.16.0.1","192.168.1.1","169.254.1.1","100.64.0.1","224.0.0.1","::1","::ffff:127.0.0.1","fe80::1","fc00::1","2001:db8::1","2002:7f00:1::1").forEach { assertFalse(it,RemoteUrlPolicy.isPublic(InetAddress.getByName(it))) }
        assertTrue(RemoteUrlPolicy.isPublic(InetAddress.getByName("8.8.8.8"))); assertTrue(RemoteUrlPolicy.isPublic(InetAddress.getByName("2606:4700:4700::1111")))
    }
    @Test fun fragmentIsRemovedButQueryAndEncodedPathsArePreserved() {
        assertEquals("https://example.org/a%20b?q=1",RemoteUrlPolicy.parse("https://example.org/a%20b?q=1#x").toString())
    }
    @Test fun cancellationAndSourceLimitsStopBeforeSaving() {
        val cancel=ImportCancellation(); cancel.cancel(); assertThrows(CancellationException::class.java) { RemoteImportCoordinator().analyze(url,cancel) }
        assertThrows(Exception::class.java) { JavaScriptStaticAnalyzer(ImportCancellation()).analyze("[".repeat(200)+"]".repeat(200),"fixture") }
        assertThrows(Exception::class.java) { MasaoHtmlExtractor.extract("<div>".repeat(40_001)) }
    }
    @Test fun passiveAssetMagicRejectsHtmlAndJavaScript() {
        assertNull(ImportedAssetFormats.detect("<html>not image</html>".toByteArray())); assertNull(ImportedAssetFormats.detect("alert(1)".toByteArray()))
        assertEquals("gif",ImportedAssetFormats.detect(gif))
    }
    @Test fun transactionalCommitRollbackAndJournalRecoveryAreIsolated() {
        val root=Files.createTempDirectory("phase7-transaction").toFile()
        try {
            val repo=ProjectRepository(File(root,"projects")); val old=Workspace(MasaoProject.blank("既存")); repo.save(old)
            val tx=RemoteImportTransaction(File(root,"staging"),File(root,"sprites"),repo); val p=RemoteImportCoordinator().prepare(result(),0,true,RuntimeFamily.FX)
            assertThrows(Exception::class.java) { tx.commit(p,checkpoint={ if(it=="project") error("simulated failure") }) }
            assertEquals(listOf(old.project.id),repo.listMetadata().projects.map { it.id }); assertTrue(File(root,"sprites").listFiles()!!.isEmpty())
            val staged=File(root,"staging/${p.workspace.project.id}").apply { mkdirs() }; repo.save(p.workspace)
            p.files.forEach { (name,bytes)->File(root,"sprites/${p.workspace.project.id}-$name").writeBytes(bytes) }
            File(staged,"journal.json").writeText(buildJsonObject { put("id",p.workspace.project.id); put("committed",false); put("files",JsonArray(p.files.keys.map(::JsonPrimitive))) }.toString())
            tx.recover(); assertEquals(1,repo.listMetadata().projects.size); assertTrue(File(root,"sprites").listFiles()!!.isEmpty())
            tx.commit(p); assertEquals(2,repo.listMetadata().projects.size); assertTrue(File(root,"staging").listFiles()!!.isEmpty())
        } finally { root.walkBottomUp().forEach { it.delete() } }
    }
    @Test fun archiveRoundTripsProvenanceGifAndAudioWithChecksums() {
        val root=Files.createTempDirectory("phase7-archive").toFile()
        try {
            val p=MasaoProject.blank().copy(localAssets=mapOf("custom.gif" to "image", "coin.wav" to "audio"), assetFormats=mapOf("image" to "gif","audio" to "wav"), provenance=buildJsonObject { put("sourceUrl",url) })
            val image=File(root,"image.gif").apply { writeBytes(gif) }; val audio=File(root,"audio.wav").apply { writeBytes("RIFF1234WAVE1234".toByteArray()) }
            val bytes=java.io.ByteArrayOutputStream(); ProjectArchive.write(Workspace(p),mapOf(image.name to image,audio.name to audio),bytes)
            val read=ProjectArchive.read(bytes.toByteArray().inputStream(),File(root,"read").apply { mkdirs() }); assertEquals(p.provenance,read.workspace.project.provenance); assertEquals(2,read.assets.size)
        } finally { root.walkBottomUp().forEach { it.delete() } }
    }
    @Test fun dynamicAdvancedNeverBecomesALegacyFallback() {
        assertNull(extract("new CanvasMasao.Game($params,'g',{'advanced-map':buildMap()});").games.single().root)
        assertNull(extract("new CanvasMasao.Game($params,'g',{'advanced-map':42});").games.single().root)
    }
    @Test fun unknownFunctionCallsAndAliasedMutationsInvalidatePreCallValues() {
        assertNull(extract("const p=$params;const alias=p;alias.x=1;new CanvasMasao.Game(p,'g');").games.single().root)
        assertNull(extract("const p=$params;mutate();new CanvasMasao.Game(p,'g');").games.single().root)
    }
    @Test fun nonIntegerArrayPropertyDoesNotSelectAnIntegerIndex() {
        assertNull(extract("const a=[$params];new CanvasMasao.Game(a[0.5],'g');").games.single().root)
    }
    @Test fun jsonPreflightRejectsDeepOrOversizedTrees() {
        assertThrows(Exception::class.java){ImportJson.objectValue("{\"x\":"+"[".repeat(150)+"0"+"]".repeat(150)+"}")}
    }
    @Test fun invalidBaseDoesNotFetchGuessedRelativeScriptOrAssets() {
        val loaded=mutableListOf<String>();val r=MasaoHtmlExtractor.extract("<base href='file:///private/'><script src='init.js'></script><applet><param name='map0-0' value='Aa'></applet>",url,loadScript={loaded+=it;null})
        assertTrue(loaded.isEmpty());assertTrue(r.baseUrl.startsWith("file:"));assertTrue(r.warnings.isNotEmpty())
    }
    @Test fun nestedImageReferencesAreFetchedAndRewrittenWhileUnknownValuesStayIntact() {
        val r=result("new CanvasMasao.Game($params,'g',{future:{image:'pattern.gif',value:'猫'}});")
        val p=RemoteImportCoordinator().prepare(r,0,true,RuntimeFamily.FX).workspace.project
        assertTrue(p.runtimeExtra["future"]!!.jsonObject["image"]!!.jsonPrimitive.content.startsWith("remote-"));assertEquals("猫",p.runtimeExtra["future"]!!.jsonObject["value"]!!.jsonPrimitive.content)
    }
    @Test fun partialImportKeepsSourceExcerptAndCannotPretendToBeFullAndroidRuntime() {
        val r=result("new CanvasMasao.Game($params,'g',{future:unknownValue()});")
        val p=RemoteImportCoordinator().prepare(r,0,true,RuntimeFamily.FX).workspace.project
        assertTrue(p.provenance!!["unresolvedSource"]!!.jsonPrimitive.content.contains("unknownValue"))
        assertThrows(Exception::class.java){RuntimeDocument.data(p,0)}
        assertTrue(OriginalRuntimeCompatibilityValidator.inspect(p).findings.any{it.code=="partial-import"})
    }
}

