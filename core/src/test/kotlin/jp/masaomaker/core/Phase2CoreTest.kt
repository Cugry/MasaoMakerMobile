package jp.masaomaker.core

import org.junit.Test
import org.junit.Assert.*
import kotlinx.serialization.json.*
import java.io.*
import java.nio.file.Files
import java.util.zip.*

class Phase2CoreTest {
    private fun blank(width: Int = 8, height: Int = 6) = Workspace(MasaoProject.blank("Phase 2", width, height))
    private fun tile(w: Workspace, x: Int, y: Int) = w.project.stages[0].layers[0][Cell(x, y)]
    private fun rejects(action: () -> Unit) { try { action(); fail("Should reject") } catch (_: IllegalArgumentException) {} catch (_: IllegalStateException) {} }
    private fun apply(w: Workspace, c: EditCommand?) = if (c == null) w else w.execute(c)
    @Test fun rectangleSelectionDeleteUndoRedo() {
        val w = blank(); val rect = CellRect.between(Cell(4, 3), Cell(1, 1), w.project.stages[0])
        assertEquals(CellRect(1, 1, 4, 3), rect)
        val painted = apply(w, RegionEditing.rectangle(w, rect))
        assertEquals(1, painted.session.history.undo.size); assertEquals(TileCode.Number(97), tile(painted, 4, 3)); assertEquals(EMPTY, tile(painted, 5, 3))
        val deleted = apply(painted, RegionEditing.rectangle(painted, rect, EMPTY))
        assertEquals(w.project.stages, deleted.project.stages); assertEquals(painted.project.stages, deleted.undo().project.stages)
        assertEquals(deleted.project.stages, deleted.undo().redo().project.stages)
    }
    @Test fun iterativeFillRespectsBarriersAndCancellation() {
        var w = blank(); w = apply(w, RegionEditing.rectangle(w, CellRect(3, 0, 1, 6)))
        val filled = apply(w, RegionEditing.fill(w, Cell(1, 1), TileCode.Number(52)))
        assertEquals(TileCode.Number(52), tile(filled, 2, 5)); assertEquals(EMPTY, tile(filled, 4, 1))
        assertEquals(w.project.stages, filled.undo().project.stages)
        rejects { RegionEditing.fill(w, Cell(1, 1), cancelled = { true }) }
        assertNull(RegionEditing.fill(w, Cell(-1, 0)))
    }
    @Test fun copyCutPasteAcrossStagesPreservesUnknownCodes() {
        val strange = TileCode.Custom("future.part")
        var w = blank(); w = apply(w, RegionEditing.rectangle(w, CellRect(1, 1, 2, 2), strange))
        val clip = RegionEditing.copy(w, CellRect(1, 1, 2, 2))
        val cut = apply(w, RegionEditing.rectangle(w, CellRect(1, 1, 2, 2), EMPTY))
        assertEquals(EMPTY, tile(cut, 1, 1)); assertEquals(w.project.stages, cut.undo().project.stages)
        val multi = cut.copy(project = cut.project.copy(stages = cut.project.stages + blank().project.stages), session = cut.session.copy(stage = 1))
        val pasted = apply(multi, RegionEditing.paste(multi, clip, Cell(4, 2)))
        assertEquals(strange, pasted.project.stages[1].layers[0][Cell(5, 3)]); assertEquals(1, pasted.session.history.undo.last().let { (it as EditCommand.Tiles).stage })
    }
    @Test fun overlappingMoveAndDuplicateAreSingleCommands() {
        var w = blank(); w = apply(w, RegionEditing.rectangle(w, CellRect(1, 1, 3, 1), TileCode.Number(69)))
        val moved = apply(w, RegionEditing.move(w, CellRect(1, 1, 3, 1), Cell(2, 1)))
        assertEquals(EMPTY, tile(moved, 1, 1)); assertEquals(TileCode.Number(69), tile(moved, 4, 1)); assertEquals(w.project.stages, moved.undo().project.stages)
        val duplicate = apply(w, RegionEditing.move(w, CellRect(1, 1, 3, 1), Cell(4, 2), true))
        assertEquals(TileCode.Number(69), tile(duplicate, 1, 1)); assertEquals(TileCode.Number(69), tile(duplicate, 6, 2))
        assertEquals(w.session.history.undo.size + 1, duplicate.session.history.undo.size)
    }
    @Test fun horizontalAndVerticalFlipAreReversible() {
        val p = blank().project; val layer = p.stages[0].layers[0].patch(mapOf(Cell(1, 1) to TileCode.Number(999), Cell(2, 2) to TileCode.Custom("x")))
        val w = Workspace(p.replaceLayer(0, 0, layer)); val r = CellRect(1, 1, 2, 2)
        val horizontal = apply(w, RegionEditing.flip(w, r, true)); assertEquals(TileCode.Number(999), tile(horizontal, 2, 1)); assertEquals(TileCode.Custom("x"), tile(horizontal, 1, 2))
        val vertical = apply(w, RegionEditing.flip(w, r, false)); assertEquals(TileCode.Number(999), tile(vertical, 1, 2)); assertEquals(w.project.stages, vertical.undo().project.stages)
    }
    @Test fun boundaryAndLayerMismatchRejectWithoutMutation() {
        val w = blank(); val clip = RegionEditing.copy(w, CellRect(0, 0, 3, 3))
        rejects { RegionEditing.paste(w, clip, Cell(7, 5)) }; rejects { RegionEditing.move(w, CellRect(0, 0, 3, 3), Cell(-1, 0)) }
        rejects { RegionEditing.paste(w, EditorClipboard(LayerKind.MAPCHIP, listOf(listOf(TileCode.Number(1)))), Cell(0, 0)) }
        assertEquals(EMPTY, tile(w, 0, 0)); assertTrue(w.session.history.undo.isEmpty())
    }
    @Test fun largeFillCopyMoveFlipAndHistoryBudget() {
        val started = System.nanoTime(); var w = blank(1000, 200)
        w = apply(w, RegionEditing.fill(w, Cell(0, 0))); assertEquals(200_000, (w.session.history.undo.single() as EditCommand.Tiles).changes.size)
        val clip = RegionEditing.copy(w, CellRect(0, 0, 500, 200)); assertEquals(100_000, clip.width * clip.height)
        val erased = apply(w, RegionEditing.rectangle(w, CellRect(0, 0, 500, 200), EMPTY))
        val pasted = apply(erased, RegionEditing.paste(erased, clip, Cell(0, 0)))
        assertEquals(w.project.stages, pasted.project.stages)
        val moved = apply(erased, RegionEditing.move(erased, CellRect(500, 0, 500, 200), Cell(0, 0)))
        assertEquals(EMPTY, tile(moved, 999, 199)); assertEquals(erased.project.stages, moved.undo().project.stages)
        assertEquals(1, moved.session.history.undo.size)
        assertEquals(moved.project.stages, moved.undo().redo().project.stages)
        rejects { RegionEditing.fill(blank(1001, 200), Cell(0, 0)) }
        println("PHASE2_STRESS 200000 cells elapsedMs=${(System.nanoTime()-started)/1_000_000}")
    }
    @Test fun layerCreationDeletionUndoAndPrivateAssetIdentity() {
        val w = blank(); val bg = MapLayer(LayerKind.MAPCHIP, List(6) { List(8) { TileCode.Number(1) } }, editorAsset = "stable-image")
        val added = w.execute(EditCommand.LayerChange(0, 1, bg, true, "1", "2"))
        assertEquals("2", added.project.parameters["layer_mode"]); assertEquals(w.project.stages, added.undo().project.stages); assertEquals("1", added.undo().project.parameters["layer_mode"])
        val selectedBackground = added.copy(session = added.session.copy(layer = 1, selected = TileCode.Number(1)))
        assertEquals(TileCode.Number(97), selectedBackground.undo().session.selected)
        val deleted = added.execute(EditCommand.LayerChange(0, 1, bg, false))
        assertEquals(1, deleted.project.stages[0].layers.size); assertEquals("stable-image", deleted.undo().project.stages[0].layers[1].editorAsset)
        assertEquals(deleted, SnapshotCodec.decode(SnapshotCodec.encode(deleted)))
        assertFalse(MasaoAdapter.export(added.project).contains("stable-image"))
    }
    @Test fun snapshotVersionOneMigrationAndSelectionOpacityPersistence() {
        val w = blank().copy(session = EditorSession(selection = CellRect(1, 2, 2, 2), opacity = mapOf("0:0" to .4f), tool = Tool.MOVE))
        assertEquals(w, SnapshotCodec.decode(SnapshotCodec.encode(w)))
        val old = Json.parseToJsonElement(SnapshotCodec.encode(blank())).jsonObject.toMutableMap().apply { put("schemaVersion", JsonPrimitive(1)); remove("layerAssets"); remove("localAssets") }
        val session = old.getValue("session").jsonObject.toMutableMap().apply { remove("selection"); remove("opacity") }; old["session"] = JsonObject(session)
        val migrated = SnapshotCodec.decode(JsonObject(old).toString()); assertNull(migrated.session.selection); assertTrue(migrated.session.opacity.isEmpty())
        assertEquals(migrated, SnapshotCodec.decode(SnapshotCodec.encode(migrated)))
    }
    @Test fun lightweightIndexMigratesOnceAndDoesNotDecodeUnchangedMaps() {
        val dir = Files.createTempDirectory("masao-index").toFile()
        try {
            val w = blank(); val file = File(dir, "${w.project.id}.json"); file.writeText(SnapshotCodec.encode(w).replace("\"schemaVersion\":2", "\"schemaVersion\":1"))
            val repo = ProjectRepository(dir); assertEquals(1, repo.listMetadata().projects.size)
            val indexTime = File(dir, "_index.json").lastModified(); assertEquals(1, ProjectRepository(dir).listMetadata().projects.size); assertEquals(indexTime, File(dir, "_index.json").lastModified())
            // Change contents without changing cache stamps: a cached listing must not parse it.
            val stamp = file.lastModified(); val original = file.readBytes(); file.writeBytes(ByteArray(original.size) { 'x'.code.toByte() }); file.setLastModified(stamp)
            assertEquals(1, ProjectRepository(dir).listMetadata().projects.size)
            file.writeBytes(original); repo.delete(w.project.id); assertTrue(repo.listMetadata().projects.isEmpty())
        } finally { dir.deleteRecursively() }
    }
    @Test fun minimapPreservesSingleCellAndSemanticPriority() {
        val w = blank(1000, 200); val layer = w.project.stages[0].layers[0].patch(mapOf(Cell(999, 199) to TileCode.Number(65), Cell(998, 199) to TileCode.Number(97)))
        val overview = Overviews.create(w.project.stages[0].copy(layers = listOf(layer)))
        assertEquals(Overviews.color(TileCode.Number(65), LayerKind.MAIN), overview.colors.last())
        assertFalse(Overviews.create(w.project.stages[0].copy(layers = listOf(layer)), setOf(0)).colors.contains(overview.colors.last()))
    }
    @Test fun catalogFavoritesAndTypedParamsUseConfirmedCodes() {
        assertEquals(73, Parts.main.size); assertEquals(55, Parts.main.count { it.sprite != null }); assertEquals(140, Parts.sprite(blank().project, TileCode.Number(66)))
        assertTrue(Parts.main.first { it.tile == TileCode.Number(65) }.matches("start")); assertNotEquals(Parts.key(TileCode.Custom("A")), Parts.key(TileCode.Number(65)))
        val speed = requireNotNull(ConstructionParameters.find("game_speed")); assertNotNull(speed.validationError("9")); assertNull(speed.validationError("300")); assertNotNull(speed.validationError("fast"))
        val w = blank(); val changed = w.execute(EditCommand.Parameter("game_speed", null, "100")); assertEquals("100", changed.project.parameters["game_speed"]); assertFalse(changed.undo().project.parameters.containsKey("game_speed"))
    }
    @Test fun runtimeDataUsesSelectedStageWithoutMutatingEditorAndEscapesScript() {
        val w = blank(); val p = w.project.copy(stages = w.project.stages + w.project.stages, parameters = w.project.parameters + ("message" to "</script><script>alert(1)</script>"))
        val data = RuntimeDocument.data(p, 1); assertEquals("2", data["params"]!!.jsonObject["stage_kaishi"]!!.jsonPrimitive.content)
        assertFalse(RuntimeDocument.html(data).contains("</script><script>alert(1)")); assertFalse(p.parameters.containsKey("stage_kaishi"))
        rejects { RuntimeDocument.data(p.copy(runtimeExtra = buildJsonObject { put("extensions", "evil.js") }), 0) }
        rejects { RuntimeDocument.data(p, 9) }
    }
    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { z -> entries.forEach { (name, bytes) -> z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } } }.toByteArray()
    private fun read(bytes: ByteArray): RestoredArchive {
        val dir = Files.createTempDirectory("masao-archive").toFile()
        try { return ProjectArchive.read(bytes.inputStream(), dir) } finally { dir.deleteRecursively() }
    }
    @Test fun archiveRoundTripContainsAllStagesUnknownFieldsAssetsAndHistory() {
        val dir = Files.createTempDirectory("masao-export").toFile()
        try {
            val file = File(dir, "image.png").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val base = blank(); val p = base.project.copy(stages = base.project.stages + base.project.stages,
                runtimeExtra = buildJsonObject { put("future", buildJsonObject { put("a", 7) }) }, advancedExtra = buildJsonObject { put("customParts", buildJsonObject { put("custom", buildJsonObject { put("extends", 5100) }) }) },
                localAssets = mapOf("title.png" to "image"))
            val bg = MapLayer(LayerKind.MAPCHIP, List(6) { List(8) { TileCode.Number(7) } }, editorAsset = "image")
            val w = Workspace(p).execute(EditCommand.LayerChange(0, 1, bg, true)).copy(session = EditorSession(selection = CellRect(0, 0, 2, 3)))
            val output = ByteArrayOutputStream(); ProjectArchive.write(w, mapOf("image.png" to file), output)
            val staging = File(dir, "stage").apply { mkdirs() }; val restored = ProjectArchive.read(output.toByteArray().inputStream(), staging)
            assertEquals(w, restored.workspace); assertArrayEquals(file.readBytes(), restored.assets.getValue("image.png").readBytes())
        } finally { dir.deleteRecursively() }
    }
    @Test fun archiveRejectsTraversalInvalidPathsHugeEntriesAndMalformedManifest() {
        listOf("../evil", "assets/../../evil.png", "/absolute", "assets\\evil.png", "assets/image.js").forEach { rejects { read(zip(listOf(it to byteArrayOf(0)))) } }
        rejects { read(zip(listOf("manifest.json" to ByteArray(65537)))) }
        rejects { read(zip(listOf("manifest.json" to "{bad".toByteArray()))) }
        rejects { read(zip((0..130).map { "assets/$it.png" to byteArrayOf(0) })) }
    }
    @Test fun archiveRejectsDuplicateNamesAndChecksumMismatch() {
        val original = zip(listOf("assets/a.png" to byteArrayOf(1), "assets/b.png" to byteArrayOf(2)))
        val name = "assets/b.png".toByteArray(); for (i in 0..original.size-name.size) if (name.indices.all { original[i+it] == name[it] }) original[i+7] = 'a'.code.toByte()
        rejects { read(original) }
        val output = ByteArrayOutputStream(); ProjectArchive.write(blank(), emptyMap(), output)
        val entries = mutableListOf<Pair<String, ByteArray>>(); ZipInputStream(output.toByteArray().inputStream()).use { z -> while(true) { val e = z.nextEntry ?: break; val bytes = z.readBytes(); entries += e.name to if (e.name == "project.json") bytes + byteArrayOf(32) else bytes } }
        rejects { read(zip(entries)) }
    }
}
