package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.File

class EditorCoreTest {
    private fun runtime(project: MasaoProject) = MasaoAdapter.exportObject(project)
    @Test fun actualRuntimeSamplesImportAndRoundTrip() {
        val root = File(System.getProperty("masao.runtimeSource"))
        require(root.isDirectory) { "ローカル一次資料がありません" }
        val sources = listOf("Samples/game01.html", "Samples/game15.html", "Samples/game31.html")
            .map { File(root, it) } + File(root, "test/__tests__/stages").listFiles()!!.filter { it.name.endsWith(".masao.json") }
        sources.forEach { file ->
            val project = MasaoAdapter.import(file.readText())
            assertEquals(file.name, runtime(project), runtime(MasaoAdapter.import(MasaoAdapter.export(project))))
        }
        println("ACTUAL_SAMPLES ${sources.size}")
    }
    @Test fun advancedMapRoundTripPreservesUnknownParametersCustomPartsAndLayers() {
        val source = """{"version":"fx16","params":{"日本語":"猫 & <空>","unknown":"0123","layer_mode":"2"},"other":{"kept":true},"advanced-map":{"customParts":{"猫":{"extends":66,"properties":{"speed":3}}},"future":[1,2],"stages":[{"size":{"x":3,"y":2},"memo":"維持","layers":[{"type":"mapchip","id":"bg","src":"地図.gif","future":true,"map":[[0,255,1],[2,3,4]]},{"type":"main","id":"main","map":[[65,"猫",97],[0,46,56]]}]}]}}"""
        val decoded = MasaoAdapter.import(source)
        assertEquals(MasaoAdapter.json.parseToJsonElement(source), runtime(decoded))
        assertEquals(TileCode.Custom("猫"), decoded.stages[0].layers[1].rows[0][1])
        assertEquals(runtime(decoded), runtime(MasaoAdapter.import(MasaoAdapter.export(decoded))))
    }
    @Test fun legacyFourStagesAndHexBackgroundDecodeIntoRuntimeCodes() {
        val params = buildJsonObject {
            put("stage_max", "4"); put("layer_mode", "2"); put("map0-0", "Aa8"); put("map1-0", "B")
            put("map0-0-s", "C"); put("map0-0-t", "D"); put("map0-0-f", "E"); put("layer0-0", "00fFa0..")
        }
        val decoded = MasaoAdapter.import(buildJsonObject { put("params", params) }.toString())
        assertEquals(4, decoded.stages.size); assertEquals(180, decoded.stages[0].width)
        assertEquals(TileCode.Number(65), decoded.stages[0].layers[1].rows[0][0])
        assertEquals(TileCode.Number(66), decoded.stages[0].layers[1].rows[0][60])
        assertEquals(TileCode.Number(255), decoded.stages[0].layers[0].rows[0][1])
        assertEquals(TileCode.Number(69), decoded.stages[3].layers[1].rows[0][0])
        assertEquals(runtime(decoded), runtime(MasaoAdapter.import(MasaoAdapter.export(decoded))))
    }
    @Test fun appletHtmlParsesQuotedAttributesAndEntitiesWithoutExecutingScript() {
        val html = """<html><applet code="MasaoConstruction"><!-- <param name="map0-0" value="wrong"> --><param VALUE='Aa8' NAME='map0-0'><param name="message" value="猫 &amp; &quot;鳥&quot;"><param name="empty" value=""><script>throw 'must not run'</script></applet></html>"""
        val project = MasaoAdapter.import(html)
        assertEquals("猫 & \"鳥\"", project.parameters["message"])
        assertEquals("", project.parameters["empty"])
    }
    @Test fun generatedHtmlIsSafeAndCanBeImported() {
        val project = MasaoProject.blank("日本語 <題>").copy(parameters = mapOf("message" to "</script>\u2028&猫"))
        val html = MasaoAdapter.exportHtml(project)
        assertFalse(html.contains("</script>\u2028&猫"))
        assertEquals(runtime(project), runtime(MasaoAdapter.import(html)))
    }
    @Test fun hundredCellStrokeIsOneUndoAndOneRedo() {
        val original = Workspace(MasaoProject.blank(width = 180, height = 30))
        val stroke = Stroke(0, 0, original.project.stages[0].layers[0], TileCode.Number(97))
        stroke.line(Cell(0, 0), Cell(99, 0)); stroke.line(Cell(99, 0), Cell(0, 0))
        val command = stroke.command()!!
        assertEquals(100, command.changes.size)
        val changed = original.execute(command)
        assertEquals(1, changed.session.history.undo.size)
        assertEquals(runtime(original.project), runtime(changed.undo().project))
        assertEquals(runtime(changed.project), runtime(changed.undo().redo().project))
    }
    @Test fun branchingClearsRedoAndParameterEditCanUndo() {
        var workspace = Workspace(MasaoProject.blank())
        workspace = workspace.execute(EditCommand.Parameter("日本語", null, "あ"))
        assertEquals("あ", workspace.project.parameters["日本語"])
        workspace = workspace.undo(); assertFalse("日本語" in workspace.project.parameters)
        workspace = workspace.execute(EditCommand.Parameter("next", null, "2"))
        assertTrue(workspace.session.history.redo.isEmpty())
    }
    @Test fun eraserAndOutOfBoundsDoNotCreateSpuriousCommands() {
        val layer = MasaoProject.blank(width = 10, height = 10).stages[0].layers[0]
        val stroke = Stroke(0, 0, layer, EMPTY)
        stroke.add(Cell(-1, 0)); stroke.add(Cell(10, 2)); stroke.line(Cell(0, 0), Cell(9, 0))
        assertNull(stroke.command())
    }
    @Test fun snapshotRecreatesCameraSelectionAndBothHistoryStacks() {
        var original = Workspace(MasaoProject.blank("日本語🌸")).copy(session = EditorSession(camera = Camera(14f, 3f, 2.25f), selected = TileCode.Custom("亀"), tool = Tool.PAN))
        original = original.execute(EditCommand.Parameter("one", null, "1")).execute(EditCommand.Parameter("two", null, "2")).undo()
        val restored = SnapshotCodec.decode(SnapshotCodec.encode(original))
        assertEquals(original, restored)
        assertEquals(runtime(original.redo().project), runtime(restored.redo().project))
        assertEquals(runtime(original.undo().project), runtime(restored.undo().project))
    }
    @Test fun atomicRepositoryRestoreDuplicateDeleteAndCorruptionRecovery() {
        val directory = Files.createTempDirectory("masao-test").toFile()
        try {
            val repository = ProjectRepository(directory)
            val original = Workspace(MasaoProject.blank("保存🌸"))
            repository.save(original)
            val changed = original.execute(EditCommand.Parameter("hello", null, "猫"))
            repository.save(changed)
            assertEquals(changed, ProjectRepository(directory).load(original.project.id).workspace)
            File(directory, "${original.project.id}.json").writeText("broken")
            val recovered = repository.load(original.project.id)
            assertTrue(recovered.recovered); assertEquals(original, recovered.workspace)
            repository.repairRecovered(recovered.workspace); repository.save(changed)
            assertEquals(changed, repository.load(original.project.id).workspace)
            assertTrue(directory.listFiles()!!.any { ".corrupt-" in it.name })
            repository.delete(original.project.id); assertTrue(repository.list().projects.isEmpty())
        } finally { directory.deleteRecursively() }
    }
    @Test fun partialTemporaryWriteKeepsLastCompleteSnapshot() {
        val directory = Files.createTempDirectory("masao-interrupt").toFile()
        try {
            val original = Workspace(MasaoProject.blank()); ProjectRepository(directory).save(original)
            File(directory, "${original.project.id}.json.tmp").writeText("partial")
            assertEquals(original, ProjectRepository(directory).load(original.project.id).workspace)
        } finally { directory.deleteRecursively() }
    }
    @Test fun invalidMapAndFutureSchemaAreRejected() {
        val bg = MapLayer(LayerKind.MAPCHIP, listOf(listOf(EMPTY)))
        assertThrows(Exception::class.java) { bg.patch(mapOf(Cell(0, 0) to TileCode.Custom("invalid"))) }
        assertThrows(Exception::class.java) { bg.patch(mapOf(Cell(1, 0) to EMPTY)) }
        val base = """{"params":{},"advanced-map":{"stages":[{"size":{"x":1,"y":1},"layers":[{"type":"main","map":[[-1]]}]}]}}"""
        assertThrows(Exception::class.java) { MasaoAdapter.import(base) }
        assertThrows(Exception::class.java) { MasaoAdapter.import(base.replace("[-1]", "[1,2]")) }
        assertThrows(Exception::class.java) { MasaoAdapter.import(base.replace("\"main\"", "\"unknown\"")) }
        assertThrows(Exception::class.java) { SnapshotCodec.decode(SnapshotCodec.encode(Workspace(MasaoProject.blank())).replace(Regex("\"schemaVersion\":\\d+"), "\"schemaVersion\":99")) }
        assertThrows(Exception::class.java) { MasaoAdapter.import("""{"params":{"map0-0":"A","layer0-0":"ZZ","layer_mode":"2"}}""") }
    }
    @Test fun largeStageRoundTripAndSparseEditing() {
        val start = System.nanoTime()
        val initial = MasaoProject.blank(width = 1000, height = 200)
        val stage = initial.stages[0]
        val project = initial.copy(stages = listOf(stage.copy(layers = listOf(MapLayer(LayerKind.MAPCHIP, stage.layers[0].rows), stage.layers[0]))))
        val stroke = Stroke(0, 1, project.stages[0].layers[1], TileCode.Number(97))
        stroke.line(Cell(0, 100), Cell(999, 100))
        val changed = Workspace(project).execute(stroke.command()!!)
        val encoded = SnapshotCodec.encode(changed)
        assertEquals(changed, SnapshotCodec.decode(encoded))
        assertSame(project.stages[0].layers[1].rows[99], changed.project.stages[0].layers[1].rows[99])
        println("STRESS 1000x200x2 bytes=${encoded.toByteArray().size} roundTripMs=${(System.nanoTime()-start)/1_000_000}")
    }
    @Test fun layoutBoundariesPreserveIndependentSession() {
        assertEquals(EditorLayout.COMPACT, LayoutPolicy.choose(599f, 800f))
        assertEquals(EditorLayout.TWO_PANE, LayoutPolicy.choose(600f, 500f))
        assertEquals(EditorLayout.THREE_PANE, LayoutPolicy.choose(1200f, 800f))
        assertEquals(EditorLayout.COMPACT, LayoutPolicy.choose(900f, 299f))
        assertEquals(EditorLayout.COMPACT, LayoutPolicy.choose(1200f, 900f, 2f))
        val session = EditorSession(camera = Camera(10f, 8f, 2f))
        val workspace = Workspace(MasaoProject.blank(), session)
        listOf(400f, 700f, 1400f).forEach { LayoutPolicy.choose(it, 600f) }
        assertEquals(session, SnapshotCodec.decode(SnapshotCodec.encode(workspace)).session)
    }
}
