package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ImageResetTest {
    @Test fun layerResetPreservesCellsOtherLayersAndUndoAcrossSnapshotAndArchive() {
        val p = MasaoProject.blank(width = 4, height = 4)
        val main = p.stages[0].layers[0].copy(editorAsset = "custom-main", extra = JsonObject(mapOf("src" to JsonPrimitive("my.png"), "unknown" to JsonPrimitive(7))))
        val bg = MapLayer(LayerKind.MAPCHIP, main.rows, editorAsset = "custom-bg")
        val original = Workspace(p.copy(stages = listOf(p.stages[0].copy(layers = listOf(main, bg)))))
        val reset = original.execute(ImageResets.layer(original.project, 0, 0)!!)
        assertSame(main.rows, reset.project.stages[0].layers[0].rows)
        assertEquals(bg, reset.project.stages[0].layers[1])
        assertTrue(reset.project.stages[0].layers[0].useDefaultSprite)
        assertEquals("pattern.gif", reset.project.stages[0].layers[0].extra.getValue("src").jsonPrimitive.content)
        assertEquals(JsonPrimitive(7), reset.project.stages[0].layers[0].extra["unknown"])
        assertEquals(main, reset.undo().project.stages[0].layers[0])
        val reopened = SnapshotCodec.decode(SnapshotCodec.encode(reset))
        assertEquals(reset, reopened); assertEquals(main, reopened.undo().project.stages[0].layers[0])
        assertTrue(reopened.undo().redo().project.stages[0].layers[0].useDefaultSprite)
        val dir = Files.createTempDirectory("image-reset").toFile()
        try {
            val assets = listOf("custom-main", "custom-bg").associate { key -> "$key.png" to File(dir, "$key.png").apply { writeBytes(byteArrayOf(1, 2, 3)) } }
            val zip = java.io.ByteArrayOutputStream().also { ProjectArchive.write(reset, assets, it) }.toByteArray()
            val restored = ProjectArchive.read(zip.inputStream(), File(dir, "restore").apply { mkdir() })
            assertEquals(reset, restored.workspace); assertEquals(main, restored.workspace.undo().project.stages[0].layers[0])
            val public = MasaoAdapter.export(reset.project)
            assertFalse(public.contains("useDefaultSprite")); assertFalse(public.contains("layerDefaults"))
        } finally { dir.walkBottomUp().forEach { it.delete() } }
    }
    @Test fun backgroundResetUsesCatalogDefaultsAndKeepsLayerImportsAndOtherSettings() {
        val p = MasaoProject.blank(width = 3, height = 3).copy(parameters = mapOf("filename_haikei" to "custom-bg.png", "filename_title" to "custom-title.png", "filename_pattern" to "pattern.gif", "game_speed" to "20"),
            localAssets = mapOf("custom-bg.png" to "bg-image", "custom-title.png" to "title-image", "pattern.gif" to "sheet"))
        val reset = Workspace(p).execute(ImageResets.background(p)!!)
        assertEquals("haikei.gif", reset.project.parameters["filename_haikei"])
        assertEquals("title.gif", reset.project.parameters["filename_title"])
        assertEquals("20", reset.project.parameters["game_speed"])
        assertEquals(mapOf("pattern.gif" to "sheet"), reset.project.localAssets)
        val loaded = SnapshotCodec.decode(SnapshotCodec.encode(reset))
        assertEquals(p.parameters, loaded.undo().project.parameters); assertEquals(p.localAssets, loaded.undo().project.localAssets)
        assertNull(ImageResets.background(reset.project))
    }
    @Test fun floorCodesRoundTripAndCandleUsesTheRuntimeFrame() {
        val p = MasaoProject.blank(width = 5, height = 2)
        val placed = p.replaceLayer(0, 0, p.stages[0].layers[0].patch(mapOf(Cell(0,0) to TileCode.Number(91), Cell(1,0) to TileCode.Number(93), Cell(2,0) to TileCode.Number(1002), Cell(3,0) to TileCode.Number(1003))))
        assertEquals(placed.stages, MasaoAdapter.import(RuntimeExport.json(placed)).stages)
        assertFalse(OriginalRuntimeCompatibilityValidator.inspect(placed).findings.any { it.code == "unknown-tile" })
        assertTrue(Parts.main.single { it.tile == TileCode.Number(91) }.matches("下から通れる"))
        assertEquals("はしご", Parts.main.single { it.tile == TileCode.Number(93) }.name)
        assertEquals(96, SpritePreviews.catalog(p)[55]!!.frame)
        assertEquals(3, SpritePreviews.catalog(p)[1002]!!.width)
        assertEquals(180, SpritePreviews.catalog(p)[1003]!!.frame)
    }
}
