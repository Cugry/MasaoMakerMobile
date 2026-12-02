package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

class Phase10RuntimeFamiliesTest {
    private val root = File(System.getProperty("masao.projectRoot"))
    private fun fixture(family: RuntimeFamily): MasaoProject {
        val p = MasaoProject.blank("Phase 10 ${family.label}", runtimeFamily = family)
        return p.replaceLayer(0,0,MapLayer(LayerKind.MAIN,List(30) { y -> List(180) { x -> when {
            y == 29 -> TileCode.Number(97); y == 28 && x == 2 -> TileCode.Number(65)
            y == 28 && x == 12 -> TileCode.Number(56); else -> EMPTY
        } } })).copy(parameters = p.parameters + mapOf("game_speed" to "20", "time_max" to "1000"))
    }
    private fun oldFixture(): MasaoProject {
        val p = MasaoProject.blank("通常公開ページ",80,30)
        return p.replaceLayer(0,0,MapLayer(LayerKind.MAIN,List(30) { y -> List(80) { x -> when {
            y==24&&x==30 -> TileCode.Number(65); y==25 -> TileCode.Number(97); else -> EMPTY
        } } })).copy(parameters=p.parameters+mapOf("se_switch" to "2","time_max" to "1000","game_speed" to "16"))
    }
    @Test fun oldSnapshotDefaultsToFxWithoutChangingItsPublicBehaviorAndNewSnapshotsDeclareFamily() {
        val fx = oldFixture()
        val snapshot = ImportJson.objectValue(SnapshotCodec.encode(Workspace(fx)))
        val legacy = JsonObject(snapshot - "runtimeFamily" + ("provenance" to buildJsonObject { put("engine", "CanvasMasao_v28.js") })).toString()
        val p = SnapshotCodec.decode(legacy).project
        assertEquals(RuntimeFamily.FX,p.runtimeFamily)
        fun resource(name: String) = javaClass.getResourceAsStream("/phase10/$name")!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertEquals(resource("phase9-standard.json"),RuntimeExport.json(p))
        assertEquals(resource("phase9-standard.html"),RuntimeExport.html(p))
        RuntimeFamily.entries.forEach { family ->
            val w = Workspace(fixture(family)); val encoded = SnapshotCodec.encode(w)
            assertEquals(family.name,ImportJson.objectValue(encoded)["runtimeFamily"]!!.jsonPrimitive.content)
            assertEquals(family,SnapshotCodec.decode(encoded).project.runtimeFamily)
        }
    }
    @Test fun sourceCatalogAndOriginalRuntimeIntegrityArePinnedAndBothFamiliesHaveTheirOwnPalette() {
        assertEquals(306,ConstructionParameters.all.size); assertEquals(156,RuntimeProfiles.v28.parameterCatalog.size)
        assertEquals(67,RuntimeCatalog.v28Codes.size)
        assertEquals("0d30db60ed11bdb63d415a5dea5d9f5798f1b771ce35d887143a8e12759f631f",javaClass.getResourceAsStream("/masao/runtime-families.json")!!.use(ProjectArchive::sha256))
        RuntimeFamily.entries.forEach { family ->
            val p = RuntimeProfiles.get(family)
            assertEquals(p.runtimeHash,File(System.getProperty("masao.runtimeSource"),"Outputs/${p.runtimeFile}").inputStream().use(ProjectArchive::sha256))
            assertEquals(p.runtimeHash,File(root,"app/src/main/assets/${p.assetPath(p.runtimeFile)}").inputStream().use(ProjectArchive::sha256))
        }
        val p=fixture(RuntimeFamily.V28); val parts=Parts.forLayer(p,LayerKind.MAIN)
        assertTrue(parts.all { p.runtimeProfile.tile(it.tile)==Capability.Supported })
        assertFalse(parts.any { it.tile==TileCode.Number(91) || it.tile==TileCode.Number(1002) })
        assertTrue(Parts.forLayer(fixture(RuntimeFamily.FX),LayerKind.MAIN).any { it.tile==TileCode.Number(91) })
        assertTrue(Parts.forLayer(p,LayerKind.MAPCHIP).isEmpty())
        assertEquals(140,V28Parts.previews[67]!!.frame); assertEquals(143,V28Parts.previews[69]!!.frame)
        assertEquals(Capability.Unsupported,RuntimeProfiles.v28.parameter("se_switch"))
    }
    @Test fun unsupportedValuesAndTilesSurviveSnapshotArchiveAndAreBlockedAtV28ExportBoundary() {
        val p=fixture(RuntimeFamily.V28).copy(parameters=fixture(RuntimeFamily.V28).parameters+mapOf("se_switch" to "1","future_raw" to "007"))
            .replaceLayer(0,0,fixture(RuntimeFamily.V28).stages[0].layers[0].patch(mapOf(Cell(5,28) to TileCode.Number(91),Cell(6,28) to TileCode.Custom("future"))))
        val before=SnapshotCodec.encode(Workspace(p)); val decoded=SnapshotCodec.decode(before)
        assertEquals(p.parameters,decoded.project.parameters); assertEquals(p.stages,decoded.project.stages)
        assertEquals(CompatibilityStatus.Incompatible,OriginalRuntimeCompatibilityValidator.inspect(p).status)
        assertThrows(Exception::class.java) { RuntimeExport.json(p) }
        assertThrows(Exception::class.java) { ConstructionParameters.change(fixture(RuntimeFamily.V28),"se_switch","1") }
        assertTrue(ConstructionParameters.search(family=RuntimeFamily.V28).none { it.key=="se_switch" })
        assertTrue(ConstructionParameters.search(family=RuntimeFamily.V28,preserved=p.parameters.keys).any { it.key=="se_switch" })
        assertNull(ImageResets.background(fixture(RuntimeFamily.V28).copy(parameters = RuntimeProfiles.v28.creationParameters + ("filename_haikei" to "keep.gif"))))
        val dir=Files.createTempDirectory("phase10-archive").toFile();val file=File(dir,"project.masao-project")
        file.outputStream().use { ProjectArchive.write(decoded,emptyMap(),it) }
        val restored=file.inputStream().use { ProjectArchive.read(it,File(dir,"restore").apply { mkdir() }) }
        assertEquals(RuntimeFamily.V28,restored.workspace.project.runtimeFamily)
        assertEquals(before,SnapshotCodec.encode(restored.workspace))
    }
    @Test fun staticDetectionSeparatesOriginalModifiedAmbiguousAndUnknownAndRequiresExplicitUnknownChoice() {
        val legacy=buildJsonObject { put("params",buildJsonObject { put("map0-0","A.a") }) }
        fun engine(file:String,hash:String)=buildJsonArray { add(buildJsonObject { put("url","https://example.org/$file"); put("sha256",hash) }) }
        assertEquals(RuntimeDetectionStatus.DetectedFX,RuntimeDetector.inspect(legacy,engines=engine("engine.js",RuntimeProfiles.fx.runtimeHash)).status)
        val v=RuntimeDetector.inspect(legacy,engines=engine("renamed.js",RuntimeProfiles.v28.runtimeHash));assertEquals(RuntimeDetectionStatus.DetectedV28,v.status);assertTrue(v.original)
        val modified=RuntimeDetector.inspect(legacy,engines=engine("CanvasMasao_v28.js","0".repeat(64)))
        assertFalse(modified.original);assertNull(modified.family);assertEquals(RuntimeFamily.V28,modified.familyHint)
        assertEquals(RuntimeDetectionStatus.Ambiguous,RuntimeDetector.inspect(legacy,"<script src='CanvasMasao.js'></script><script src='CanvasMasao_v28.js'></script>").status)
        val preview=RuntimeImports.inspect(legacy.toString(),"Unknown")
        assertEquals(RuntimeDetectionStatus.Unknown,preview.detection.status);assertThrows(Exception::class.java) { RuntimeImports.accept(preview) }
        assertEquals(RuntimeFamily.V28,RuntimeImports.accept(preview,RuntimeFamily.V28).runtimeFamily)
        val local=RuntimeImports.inspect(File(System.getProperty("masao.runtimeSource"),"Samples_v28/game01.html").readText(),"V28 Import")
        assertEquals(RuntimeDetectionStatus.DetectedV28,local.detection.status)
        assertEquals(RuntimeFamily.V28,RuntimeImports.accept(local).runtimeFamily)
    }
    @Test fun replayAnalysisAndPhysicsRespectFamilyWhileLegacyFxMetadataRemainsReadable() {
        val fx=fixture(RuntimeFamily.FX);val v28=fixture(RuntimeFamily.V28).copy(id=fx.id,lineageId=fx.lineageId)
        fun session(p:MasaoProject)=TraceSession(projectId=p.id,sourceModifiedAt=p.modifiedAt,startedAt=1,endedAt=2,launchMode=TraceLaunchMode.NormalPlay,stage=0,start=null,widths=intArrayOf(180),heights=intArrayOf(30),intervalMs=33,
            end=TraceEnd.Stopped,inputs=if(p.runtimeFamily==RuntimeFamily.FX)InputTimeline()else null,runtimeIdentity=p.runtimeProfile.executionIdentity(RuntimeDocument.data(p,0)),executionContext=buildJsonObject { put("runtimeFamily",p.runtimeFamily.name);put("runtimeHash",p.runtimeProfile.runtimeHash) })
        val t=session(fx);RuntimeIdentity.requireReplay(t,fx)
        assertThrows(Exception::class.java) { RuntimeIdentity.requireReplay(t,v28) }
        assertThrows(Exception::class.java) { CounterfactualComparison.eligibility(t,v28,GeometryRevision.capture(v28),emptySet()) }
        assertEquals(ReplayCapability.PositionOnly,session(v28).replayCapability)
        assertFalse(PhysicsContext.from(v28).supported);assertTrue(PhysicsContext.from(fx).supported)
        assertEquals(setOf("game_speed"),PhysicsContext.from(v28).parameters.keys)
        assertNull(ConstructionParameters.find("backcolor_red")!!.validationError("256",RuntimeFamily.V28))
        assertNotNull(ConstructionParameters.find("game_speed")!!.validationError("301",RuntimeFamily.V28))
        assertFalse(OriginalRuntimeCompatibilityValidator.inspect(v28.copy(parameters = v28.parameters + ("stage_select" to "2"))).canExport)
        val old=AnalysisIdentity.capture(fx,GeometryRevision.hashText("assets"));val legacy=AnalysisIdentity.decode(JsonObject(old.encode()-"runtimeFamily"))
        assertEquals(RuntimeFamily.FX,legacy.runtimeFamily)
        val dir=Files.createTempDirectory("phase10-analysis").toFile(); val archive=AnalysisArchive.write(old,listOf(t),File(dir,"fx.masao-analysis"))
        val wrong = t.copy(executionContext = buildJsonObject { put("runtimeFamily", "V28"); put("runtimeHash", RuntimeProfiles.fx.runtimeHash) })
        assertThrows(Exception::class.java) { AnalysisArchive.write(old,listOf(wrong),File(dir,"wrong-family.masao-analysis")) }
        val bundle=AnalysisArchive.read(archive,File(dir,"read").apply { mkdir() });val repo=TraceRepository(File(dir,"repo"))
        assertEquals(AnalysisMatch.Exact,AnalysisArchive.preview(bundle,old,emptyList(),repo.usage(fx.id),dir).match)
        assertEquals(AnalysisMatch.Incompatible,AnalysisArchive.preview(bundle,AnalysisIdentity.capture(v28,GeometryRevision.hashText("assets")),emptyList(),repo.usage(v28.id),dir).match)
        assertFalse(FamilyConversion.analyze(fx,RuntimeFamily.V28).losslessCandidate)
        assertEquals(RuntimeFamily.FX,fx.runtimeFamily)
    }
    @Test fun generateIndependentPublicPackagesAndPrivateTestPlayDocuments() {
        val output=File(System.getProperty("masao.evidence"), "phase10-web").apply { mkdirs() }
        val records=mutableListOf<JsonObject>()
        fun generate(name:String,p:MasaoProject) {
            val profile=p.runtimeProfile;val before=SnapshotCodec.encode(Workspace(p))
            val bundled=File(root,"app/src/main/assets/${profile.assetDirectory}").listFiles()!!.filter { it.isFile }.associate { it.name to PublishSource.file(it.name,it) }
            val tool=WebPublish(bundled,emptyMap());val plan=tool.preview(p,generatedAt=0);assertTrue(plan.findings.toString(),plan.canPublish)
            val file=tool.generate(plan,File(output,"$name.zip")).file
            ZipFile(file).use { zip ->
                assertNotNull(zip.getEntry(profile.runtimeFile));assertNull(zip.getEntry(RuntimeProfiles.get(RuntimeFamily.entries.first { it!=p.runtimeFamily }).runtimeFile))
                val data=zip.getInputStream(zip.getEntry("maps/stage.json")).bufferedReader().use { it.readText() }
                assertFalse(data.contains("runtimeFamily"));assertFalse(data.contains("runtimeDetection"))
                val imported = MasaoAdapter.import(data)
                p.stages.forEachIndexed { si, stage -> stage.layers.forEachIndexed { li, layer -> layer.rows.forEachIndexed { y, row -> row.forEachIndexed { x, tile ->
                    val actual = imported.stages[si].layers[li].rows[y][x]
                    if (tile.isEmpty(layer.kind)) assertTrue(actual.isEmpty(layer.kind)) else assertEquals(tile,actual)
                } } } }
            }
            assertEquals(before,SnapshotCodec.encode(Workspace(p)))
            val data=RuntimeDocument.data(p,0);val wrapper=profile.adapter.testHtml(data,true,33,"")
            File(output,"$name-test-play.html").writeText(wrapper)
            records += buildJsonObject { put("name",name);put("family",p.runtimeFamily.name);put("runtimeFile",profile.runtimeFile);put("runtimeHash",profile.runtimeHash);put("zipBytes",file.length()) }
        }
        generate("fx-standard",fixture(RuntimeFamily.FX));generate("v28-standard",fixture(RuntimeFamily.V28))
        val source=RuntimeImports.inspect(File(System.getProperty("masao.runtimeSource"),"Samples_v28/game01.html").readText(),"V28 Import")
        generate("v28-imported",RuntimeImports.accept(source))
        File(System.getProperty("masao.evidence"), "phase10/public-packages.json").apply { parentFile.mkdirs() }.writeText(JsonArray(records).toString())
    }
}
