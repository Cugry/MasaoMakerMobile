package jp.masaomaker

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlinx.coroutines.runBlocking

/** Recreate each interrupted-fixture shape in the isolated test installation. */
class Phase5FixtureRecoveryTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun deleteOnlyExplicitVerifiedInterruptedFixtures() {
        val vm = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
        rule.waitUntil(30_000) { !vm.state.value.loading }
        val existing = vm.state.value.index.map { it.id }.toSet()
        val app = rule.activity.application as MakerApplication
        val repository = ProjectRepository(File(app.filesDir, "projects"))
        val fixtures = listOf("phase4" to 80, "obstacles" to 80, "wide" to 120).map { (title, width) ->
            val flat = MasaoProject.blank(title, width, 30)
            val layer = MapLayer(LayerKind.MAIN, List(30) { y -> List(width) { x ->
                when {
                    width == 120 && y == 24 && x == 40 -> TileCode.Number(65)
                    width == 120 && y == 25 -> TileCode.Number(97)
                    width == 80 && y == 28 && x == 2 -> TileCode.Number(65)
                    width == 80 && y == 29 -> TileCode.Number(97)
                    title == "obstacles" && y == 28 && x == 8 -> TileCode.Number(53)
                    title == "obstacles" && y == 27 && x in 14..21 -> TileCode.Number(97)
                    else -> EMPTY
                }
            } })
            flat.replaceLayer(0, 0, layer).copy(parameters = flat.parameters + mapOf("game_speed" to "16", "time_max" to "0"))
        }
        try {
            runBlocking { app.storage { fixtures.forEach { repository.save(Workspace(it)) } } }
            rule.runOnUiThread { vm.back() }
            rule.waitUntil(30_000) { fixtures.all { p -> vm.state.value.index.any { it.id == p.id } } }
            fixtures.forEach { fresh ->
                val id = fresh.id
                val title = fresh.title
                val workspace = repository.load(id).workspace; val p = workspace.project
                assertEquals(title, p.title); assertEquals(1, p.stages.size)
                val stage = p.stages[0]; assertEquals(30, stage.height); assertEquals(1, stage.layers.size)
                val layer = stage.layers[0]; assertEquals(LayerKind.MAIN, layer.kind)
                assertEquals("16", p.parameters["game_speed"]); assertEquals("0", p.parameters["time_max"])
                if (stage.width == 80) {
                    assertEquals(TileCode.Number(65), layer[Cell(2, 28)])
                    assertTrue((0..79).all { layer[Cell(it, 29)] == TileCode.Number(97) })
                    if (title == "phase4") assertTrue((0..28).all { y -> (0..79).all { x -> layer[Cell(x, y)] == if (x == 2 && y == 28) TileCode.Number(65) else EMPTY } })
                    else {
                        assertEquals(TileCode.Number(53), layer[Cell(8, 28)])
                        assertTrue((14..21).all { layer[Cell(it, 27)] == TileCode.Number(97) })
                    }
                } else {
                    assertEquals(120, stage.width); assertEquals(TileCode.Number(65), layer[Cell(40, 24)])
                    assertTrue((0..119).all { layer[Cell(it, 25)] == TileCode.Number(97) })
                }
                rule.runOnUiThread { if (vm.state.value.workspace?.project?.id == id) vm.back(); vm.delete(id) }
                rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
                assertFalse(File(rule.activity.filesDir, "projects/$id.json").exists())
            }
            assertTrue(vm.state.value.index.map { it.id }.containsAll(existing))
        } finally {
            runBlocking { app.storage { fixtures.forEach { repository.delete(it.id) } } }
        }
    }
}
