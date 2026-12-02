package jp.masaomaker

import android.net.Uri
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Explicit fixtures for bundled/user-imported sprites and restoration after an external force-stop. */
class RuntimeAssetDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    @Test fun importProvidedRuntimeSpriteAndSaveDocument() {
        val file = File.createTempFile("standard-import-", ".gif", rule.activity.cacheDir)
        try {
            rule.activity.assets.open("masao/pattern.gif").use { input ->
                file.outputStream().use(input::copyTo)
            }
            saveFixture("素材・復元検証", file)
        } finally {
            file.delete()
        }
    }
    @Test fun createWithBundledSpritesAndSaveDocument() {
        saveFixture("標準素材・復元検証", null)
    }
    private fun saveFixture(title: String, file: File?) {
        val vm = model(); rule.waitUntil(15_000) { !vm.state.value.loading }
        val previousId = vm.state.value.workspace?.project?.id
        rule.runOnUiThread { rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT; vm.create(title, 60, 30) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.let { it.title == title && it.id != previousId } == true && !vm.state.value.busy }
        if (file != null) {
            rule.runOnUiThread { vm.importSprite(Uri.fromFile(file)) }
            rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" && SpriteFiles.layer(rule.activity, vm.state.value.workspace!!.project, 0, 0).isFile }
        }
        rule.waitUntil(15_000) { "0-0" in vm.state.value.sprites || vm.state.value.error != null }
        assertNull(vm.state.value.error)
        assertEquals(320, vm.state.value.sprites.getValue("0-0").width)
        assertEquals(800, vm.state.value.sprites.getValue("0-0").height)
        rule.runOnUiThread {
            fun line(a: Cell, b: Cell, value: Int) {
                val w = vm.state.value.workspace!!; val draft = Stroke(0, 0, w.project.stages[0].layers[0], TileCode.Number(value))
                draft.line(a, b); vm.execute(draft.command()!!)
            }
            line(Cell(0, 29), Cell(59, 29), 98)
            line(Cell(8, 25), Cell(14, 25), 97)
            val w = vm.state.value.workspace!!
            vm.execute(EditCommand.Tiles(0, 0, listOf(Cell(1, 28) to 65, Cell(55, 28) to 56, Cell(9, 24) to 57, Cell(11, 24) to 57,
                Cell(13, 24) to 57, Cell(5, 27) to 53).map { (cell, code) -> CellChange(cell, w.project.stages[0].layers[0][cell]!!, TileCode.Number(code)) }))
            vm.camera(Camera(0f, 18f, 1.25f)); vm.select(TileCode.Number(57)); vm.save()
        }
        rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" }
        // Importing an image has been undoable since image reset support was introduced.
        assertEquals(if (file == null) 3 else 4, vm.state.value.workspace!!.session.history.undo.size)
        println("SPRITE_${if (file == null) "BUNDLED" else "IMPORTED"} 320x800; SESSION_SAVED zoom=1.25 history=${if (file == null) 3 else 4}")
    }
    @Test fun restoredDocumentAfterExternalForceStop() {
        val enabled = InstrumentationRegistry.getArguments().getString("verifyRestart")
        assumeNotNull(enabled)
        val title = InstrumentationRegistry.getArguments().getString("fixtureTitle") ?: "素材・復元検証"
        val vm = model()
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.title == title && "0-0" in vm.state.value.sprites }
        val workspace = vm.state.value.workspace!!
        assertEquals(Camera(0f, 18f, 1.25f), workspace.session.camera)
        assertEquals(TileCode.Number(57), workspace.session.selected)
        assertEquals(if (title == "標準素材・復元検証") 3 else 4, workspace.session.history.undo.size)
        assertEquals(TileCode.Number(98), workspace.project.stages[0].layers[0][Cell(59, 29)])
        assertEquals(TileCode.Number(65), workspace.project.stages[0].layers[0][Cell(1, 28)])
        assertEquals(320, vm.state.value.sprites.getValue("0-0").width)
        if (title == "標準素材・復元検証") assertFalse(File(rule.activity.filesDir, "sprites/${workspace.project.id}-0-0.png").exists())
        println("FORCE_STOP_RESTORE_CONFIRMED camera, selected, history, map, sprites")
    }
}
