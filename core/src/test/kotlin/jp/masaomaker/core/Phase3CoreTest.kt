package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class Phase3CoreTest {
    private fun fixture(): MasaoProject {
        val p = MasaoProject.blank("Original", 64, 30)
        val rows = p.stages[0].layers[0].rows.mapIndexed { y, row -> row.mapIndexed { x, _ -> when { y == 29 -> TileCode.Number(97); x == 2 && y == 28 -> TileCode.Number(65); x == 60 && y == 28 -> TileCode.Number(56); else -> EMPTY } } }
        return p.replaceLayer(0, 0, MapLayer(LayerKind.MAIN, rows))
    }
    private fun rejects(action: () -> Unit) { try { action(); fail("Must reject") } catch (_: IllegalArgumentException) {} }
    @Test fun compatibleOneAndFourStagesAreOriginalData() {
        val p = fixture(); assertEquals(CompatibilityStatus.Compatible, OriginalRuntimeCompatibilityValidator.inspect(p).status)
        val four = p.copy(stages = List(4) { p.stages.single() }, parameters = p.parameters + ("stage_max" to "4"))
        assertTrue(OriginalRuntimeCompatibilityValidator.inspect(four).canExport)
        assertEquals(MasaoAdapter.exportObject(four), MasaoAdapter.json.parseToJsonElement(RuntimeExport.json(four)))
        assertEquals(four.stages, MasaoAdapter.import(RuntimeExport.html(four)).stages)
    }
    @Test fun fiveStagesBlockedWithoutTruncatingArchiveOrSnapshot() {
        val p = fixture().let { it.copy(stages = List(5) { _ -> it.stages.single() }) }
        assertEquals(CompatibilityStatus.Incompatible, OriginalRuntimeCompatibilityValidator.inspect(p).status)
        rejects { RuntimeExport.json(p) }; rejects { RuntimeExport.html(p) }
        assertEquals(5, SnapshotCodec.decode(SnapshotCodec.encode(Workspace(p))).project.stages.size)
        assertEquals(5, MasaoAdapter.import(MasaoAdapter.export(p)).stages.size)
    }
    @Test fun unknownFieldsAndParamsPreservedWithWarnings() {
        val p = fixture().copy(parameters = fixture().parameters + ("future_param" to "007"), runtimeExtra = buildJsonObject { put("future", buildJsonObject { put("camera", "legitimate-user-data") }) })
        val report = OriginalRuntimeCompatibilityValidator.inspect(p); assertTrue(report.canExport); assertTrue(report.findings.any { it.code == "unknown-parameters" })
        val decoded = MasaoAdapter.import(RuntimeExport.json(p)); assertEquals(p.runtimeExtra, decoded.runtimeExtra); assertEquals("007", decoded.parameters["future_param"])
    }
    @Test fun standardJsExtensionIsCompatibleButAndroidPlayRejects() {
        val p = fixture().copy(runtimeExtra = buildJsonObject {
            put("userJSCallback", "function(g,m,x,y,ap){window.userFrames=(window.userFrames||0)+1;}")
            put("extensions", buildJsonArray { add("({inject:function(mc,options){window.injected=true;}})") })
        })
        assertEquals(CompatibilityStatus.CompatibleWithStandardExtension, OriginalRuntimeCompatibilityValidator.inspect(p).status)
        assertEquals(p.runtimeExtra, MasaoAdapter.import(RuntimeExport.html(p)).runtimeExtra)
        assertTrue(RuntimeExport.html(p).contains("options.extensions")); rejects { RuntimeDocument.data(p, 0) }
    }
    @Test fun legacyAppletUserJavaScriptAndOptionsArePreservedWithoutExecution() {
        val html = """<script src="CanvasMasao.js"></script><script>JSMasao.replace("applet1", {userJSCallback:userJS,'bc-use-rounddown':false});
function userJS(g,mode,x,y,ap){window.userFrames=(window.userFrames||0)+1;}</script><applet id="applet1"><param name="map0-0" value="A....a"><param name="stage_max" value="1"></applet>"""
        val p = MasaoAdapter.import(html)
        assertEquals(CompatibilityStatus.CompatibleWithStandardExtension, OriginalRuntimeCompatibilityValidator.inspect(p).status)
        assertTrue(p.runtimeExtra["userJS"]!!.jsonPrimitive.content.contains("function userJS")); assertFalse(p.runtimeExtra["userJS"]!!.jsonPrimitive.content.contains("JSMasao.replace("))
        assertTrue(p.runtimeExtra["runtimeOptions"]!!.jsonPrimitive.content.contains("userJSCallback:userJS"))
        assertEquals(p.runtimeExtra, MasaoAdapter.import(RuntimeExport.html(p)).runtimeExtra)
        rejects { RuntimeDocument.data(p, 0) }
    }
    @Test fun customInheritanceAndUndefinedOrCyclicParts() {
        val p = fixture().copy(advancedExtra = buildJsonObject { put("customParts", buildJsonObject {
            put("a", buildJsonObject { put("extends", 5100); put("properties", buildJsonObject { put("speed", 2) }) })
            put("b", buildJsonObject { put("extends", "a") })
        }) })
        val custom = p.replaceLayer(0, 0, p.stages[0].layers[0].patch(mapOf(Cell(10, 28) to TileCode.Custom("b"))))
        assertTrue(OriginalRuntimeCompatibilityValidator.inspect(custom).canExport)
        assertEquals(custom.advancedExtra, MasaoAdapter.import(RuntimeExport.json(custom)).advancedExtra)
        assertFalse(OriginalRuntimeCompatibilityValidator.inspect(p.replaceLayer(0, 0, p.stages[0].layers[0].patch(mapOf(Cell(10, 28) to TileCode.Custom("missing"))))).canExport)
        val cycle = p.copy(advancedExtra = buildJsonObject { put("customParts", buildJsonObject { put("a", buildJsonObject { put("extends", "a") }) }) })
        assertFalse(OriginalRuntimeCompatibilityValidator.inspect(cycle).canExport)
        val invalid = p.copy(advancedExtra = buildJsonObject { put("customParts", buildJsonObject { put("a", buildJsonObject { put("extends", 97) }) }) })
        assertFalse(OriginalRuntimeCompatibilityValidator.inspect(invalid).canExport)
    }
    @Test fun externalAssetsWarnAndMissingMandatoryLocalAssetBlocks() {
        val p = fixture(); val remote = p.copy(parameters = p.parameters + ("filename_pattern" to "https://example.test/pattern.gif"))
        assertEquals(CompatibilityStatus.RequiresExternalAssets, OriginalRuntimeCompatibilityValidator.inspect(remote).status)
        assertTrue(OriginalRuntimeCompatibilityValidator.inspect(remote).canExport)
        val local = p.replaceLayer(0, 0, p.stages[0].layers[0].copy(editorAsset = "owned", extra = buildJsonObject { put("src", "custom.png") }))
        assertFalse(OriginalRuntimeCompatibilityValidator.inspect(local, emptySet()).canExport)
        assertTrue(OriginalRuntimeCompatibilityValidator.inspect(local, setOf("owned")).canExport)
        assertFalse(RuntimeExport.json(local, setOf("owned")).contains("owned"))
    }
    @Test fun publicPurityAndPrivateSnapshotStateRemainSeparated() {
        val p = fixture().copy(localAssets = mapOf("user.png" to "private-key"))
        val w = Workspace(p, EditorSession(camera = Camera(10f, 11f, .5f), selection = CellRect(1, 1, 2, 2), hidden = setOf("0:0"), locked = setOf("0:0"), opacity = mapOf("0:0" to .3f), recent = listOf(TileCode.Number(69)))).execute(EditCommand.Parameter("time_max", null, "120"))
        val root = MasaoAdapter.json.parseToJsonElement(RuntimeExport.json(w.project)).jsonObject
        assertEquals(setOf("params", "advanced-map"), root.keys)
        val public = RuntimeExport.html(w.project)
        listOf("private-key", "editorSession", "runtimeGateway", "RuntimeTelemetry", "masao.local", "playFromHere", "selection", "history", "opacity", "favorites").forEach { assertFalse(it, public.contains(it)) }
        assertEquals(w, SnapshotCodec.decode(SnapshotCodec.encode(w)))
    }
    @Test fun editorOnlyRootInjectionBlockedWithoutDroppingLegitimateUnknowns() {
        val p = fixture().copy(runtimeExtra = buildJsonObject { put("runtimeGateway", "android-private") })
        assertFalse(OriginalRuntimeCompatibilityValidator.inspect(p).canExport); rejects { RuntimeExport.json(p) }
    }
    @Test fun backgroundLayersAndAdvancedLargeMapPreserved() {
        val p = MasaoProject.blank(width = 1000, height = 200)
        val bg = MapLayer(LayerKind.MAPCHIP, List(200) { List(1000) { TileCode.Number(255) } })
        val layered = p.copy(stages = listOf(p.stages.single().copy(layers = listOf(bg, p.stages[0].layers[0]))), parameters = p.parameters + ("layer_mode" to "2"))
        assertEquals(layered.stages, MasaoAdapter.import(RuntimeExport.json(layered)).stages)
    }
    @Test fun temporaryStartRelocationNeverChangesEditorOrExports() {
        val p = fixture(); val w = Workspace(p).execute(EditCommand.Parameter("future_param", null, "keep")); val snapshot = SnapshotCodec.encode(w); val exported = RuntimeExport.json(w.project)
        val temporary = PlayFromHere.prepare(w.project, 0, Cell(30, 28))
        assertEquals(TileCode.Number(65), temporary.project.stages[0].layers[0][Cell(30, 28)])
        assertEquals(EMPTY, temporary.project.stages[0].layers[0][Cell(2, 28)])
        assertEquals(1, temporary.project.stages[0].layers[0].rows.sumOf { row -> row.count { it == TileCode.Number(65) } })
        assertEquals(snapshot, SnapshotCodec.encode(w)); assertEquals(exported, RuntimeExport.json(w.project))
        assertEquals("65", RuntimeDocument.data(temporary.project, 0)["advanced-map"]!!.jsonObject["stages"]!!.jsonArray[0].jsonObject["layers"]!!.jsonArray[0].jsonObject["map"]!!.jsonArray[28].jsonArray[30].jsonPrimitive.content)
    }
    @Test fun unsupportedStartStatesHaveReasonAndNormalStartAvailable() {
        val p = fixture()
        listOf(Cell(0, 28), Cell(20, 27), Cell(20, 29)).forEach { assertFalse(PlayFromHere.support(p, 0, it).supported) }
        for (tile in listOf(52, 91, 60)) {
            val q = p.replaceLayer(0, 0, p.stages[0].layers[0].patch(mapOf(Cell(20, 28) to TileCode.Number(tile))))
            assertFalse(PlayFromHere.support(q, 0, Cell(20, 28)).supported); assertNotNull(RuntimeDocument.data(q, 0))
        }
        for ((key, value) in listOf("j_tokugi" to "14", "scroll_area" to "2", "view_move_type" to "3", "dokan1_type" to "14")) {
            assertFalse(PlayFromHere.support(p.copy(parameters = p.parameters + (key to value)), 0, Cell(20, 28)).supported)
        }
    }
    @Test fun standardParamsUseOriginalStringsUndoAndRawRoundTrip() {
        var w = Workspace(fixture().copy(parameters = fixture().parameters + ("future_param" to "opaque")))
        listOf("game_speed" to "00100", "time_max" to "600", "j_fire_mkf" to "2").forEach { (key, value) ->
            assertNull(requireNotNull(ConstructionParameters.find(key)).validationError(value))
            val before = w; w = w.execute(EditCommand.Parameter(key, w.project.parameters[key], value))
            assertEquals(before.project.parameters, w.undo().project.parameters); assertEquals(w.project.parameters, w.undo().redo().project.parameters)
        }
        assertNotNull(requireNotNull(ConstructionParameters.find("j_fire_mkf")).validationError("true"))
        assertEquals(w.project.parameters, MasaoAdapter.import(RuntimeExport.json(w.project)).parameters); assertEquals("opaque", w.project.parameters["future_param"])
        val invalid = w.project.copy(parameters = w.project.parameters + ("j_fire_mkf" to "true"))
        assertEquals("j_fire_mkf", OriginalRuntimeCompatibilityValidator.inspect(invalid).findings.single { it.code == "parameter-value" }.parameter)
    }
    @Test fun directHistoryRowsPreserveOversizedAtomicUndoAndRowSharing() {
        val p = MasaoProject.blank(width = 1000, height = 200); val w = Workspace(p)
        val command = RegionEditing.fill(w, Cell(0, 0))!!; val filled = w.execute(command)
        assertEquals(200_000, (filled.session.history.undo.single() as EditCommand.Tiles).changes.size)
        assertEquals(p.stages, filled.undo().project.stages); assertEquals(filled.project.stages, filled.undo().redo().project.stages)
        val small = w.execute(EditCommand.Tiles(0, 0, listOf(CellChange(Cell(1, 1), EMPTY, TileCode.Number(97)))))
        assertSame(p.stages[0].layers[0].rows[0], small.project.stages[0].layers[0].rows[0])
        assertNotSame(p.stages[0].layers[0].rows[1], small.project.stages[0].layers[0].rows[1])
        var pipeline = w.execute(RegionEditing.fill(w, Cell(0, 0))!!)
        pipeline = pipeline.execute(RegionEditing.rectangle(pipeline, CellRect(0, 0, 600, 100), TileCode.Number(69))!!)
        pipeline = pipeline.execute(RegionEditing.flip(pipeline, CellRect(0, 0, 1000, 100), true)!!)
        assertEquals(TileCode.Number(97), pipeline.project.stages[0].layers[0].rows[3][0])
        pipeline = pipeline.execute(RegionEditing.move(pipeline, CellRect(0, 0, 1000, 100), Cell(0, 100))!!)
        val clip = RegionEditing.copy(pipeline, CellRect(0, 100, 1000, 100))
        pipeline = pipeline.execute(RegionEditing.paste(pipeline, clip, Cell(0, 0))!!)
        assertEquals(TileCode.Number(97), pipeline.project.stages[0].layers[0].rows[3][0])
    }
    @Test fun previewCoverageIsExactly73WithSourceConfirmedCompositeAndBank() {
        assertEquals(73, SpritePreviews.standard.size); assertEquals(Parts.main.map { (it.tile as TileCode.Number).value }.toSet(), SpritePreviews.standard.keys)
        assertTrue(SpritePreviews.standard.values.all { it.evidence.isNotBlank() && it.frame in 0..249 })
        assertEquals(3, SpritePreviews.standard.getValue(78).width); assertEquals(2, SpritePreviews.standard.getValue(83).height)
        val p = fixture(); assertEquals(4, SpritePreviews.catalog(p)[52]!!.frame)
        val coverage = buildJsonArray { Parts.main.forEach { part ->
            val code = (part.tile as TileCode.Number).value; val preview = SpritePreviews.catalog(p)[code]!!
            add(buildJsonObject { put("code", code); put("name", part.name); put("frame", preview.frame); put("width", preview.width); put("height", preview.height); put("bank", if (preview.mirror) 1 else 0); put("fallback", false); put("preview", if (preview.firebar != 0) "sprite+direction-diagram" else "representative-static"); put("sourceEvidence", preview.evidence); put("parameterDependencies", JsonArray(preview.parameterDependencies.map(::JsonPrimitive))) })
        } }
        java.io.File("build/reports/phase3-sprite-coverage.json").apply { parentFile.mkdirs(); writeText(coverage.toString()) }
    }
    @Test fun telemetryOffDefaultAndNeverInPublicArtifacts() {
        val p = fixture(); val data = RuntimeDocument.data(p, 0)
        assertFalse(RuntimeDocument.html(data).contains("RuntimeTelemetry")); assertTrue(RuntimeDocument.html(data, true).contains("getMyObjectCondition"))
        assertFalse(RuntimeExport.html(p).contains("RuntimeTelemetry")); assertEquals(p.stages, MasaoAdapter.import(RuntimeExport.json(p)).stages)
    }
    @Test fun originalRuntimeBinaryRemainsByteIdentical() {
        val root = java.io.File("..").canonicalFile
        val original = java.io.File(System.getProperty("masao.runtimeSource"), "Outputs/CanvasMasao.js").readBytes()
        val bundled = java.io.File(root, "app/src/main/assets/masao/CanvasMasao.js").readBytes()
        assertArrayEquals(original, bundled)
        val enemySource = java.io.File(System.getProperty("masao.runtimeSource"), "Sources/EnemyController.ts").readText().substringAfter("export const available =")
        val originalCodes = Regex("(?m)^\\s*(\\d+):\\s*EnemyController\\.").findAll(enemySource).map { it.groupValues[1].toInt() + 5000 }.toSet()
        assertEquals(originalCodes, OriginalRuntimeNativeCodes.extensibleEnemies)
        assertEquals("d6c6f31895a5d888a9722154106e88225267a154f431ffa3aeafe837ec30cdee", java.security.MessageDigest.getInstance("SHA-256").digest(bundled).joinToString("") { "%02x".format(it) })
    }
}
