package jp.masaomaker

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import java.io.File

class MigrationDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    @Test fun migrateVersionOneFixtureEditAndSaveForRestart() {
        val vm = model(); rule.waitUntil(20_000) { !vm.state.value.loading }
        val p = MasaoProject.blank("v0.1.1 移行検証", 60, 30).copy(runtimeExtra = buildJsonObject { put("unknown", "保持") })
        val w = Workspace(p, EditorSession(camera = Camera(2f, 4f, 1.5f), selected = TileCode.Number(57)))
        val root = Json.parseToJsonElement(SnapshotCodec.encode(w)).jsonObject.toMutableMap().apply { put("schemaVersion", JsonPrimitive(1)); remove("layerAssets"); remove("localAssets") }
        root["session"] = JsonObject(root.getValue("session").jsonObject.filterKeys { it !in setOf("selection", "opacity") })
        File(rule.activity.filesDir, "projects/${p.id}.json").writeText(JsonObject(root).toString())
        val bitmap = rule.activity.assets.open("masao/pattern.gif").use(BitmapFactory::decodeStream)!!
        File(rule.activity.filesDir, "sprites/${p.id}-0-0.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        rule.runOnUiThread { vm.back() }; rule.waitUntil(20_000) { vm.state.value.index.any { it.id == p.id } }
        rule.runOnUiThread { vm.open(p.id) }; rule.waitUntil(20_000) { vm.state.value.workspace?.project?.id == p.id && "0-0" in vm.state.value.sprites }
        assertEquals("0-0", vm.state.value.workspace!!.project.stages[0].layers[0].editorAsset)
        rule.runOnUiThread { vm.parameter("migration_param", "編集済み"); vm.selection(CellRect(1, 2, 3, 4)); vm.tool(Tool.SELECT); vm.save() }
        rule.waitUntil(20_000) { vm.state.value.saveStatus == "保存済み" }
        val before = vm.state.value.workspace!!; val count = vm.state.value.index.size
        rule.runOnUiThread { vm.back() }; rule.waitUntil(20_000) { vm.state.value.workspace == null }; rule.runOnUiThread { vm.open(p.id) }
        rule.waitUntil(20_000) { vm.state.value.workspace?.project?.id == p.id }; assertEquals(before, vm.state.value.workspace)
        assertEquals(1, vm.state.value.index.count { it.id == p.id }); assertEquals(count, vm.state.value.index.size)
        rule.activityRule.scenario.recreate(); rule.waitForIdle(); assertEquals(before, model().state.value.workspace)
        rule.activity.getSharedPreferences("phase2-test", 0).edit().putString("migrationId", p.id).apply()
        println("MIGRATION_DEVICE schema1 -> index + stable legacy sprite key -> schema2; idempotent; edited and saved")
    }
    @Test fun verifyMigratedFixtureAfterExternalProcessDeath() {
        assumeNotNull(InstrumentationRegistry.getArguments().getString("verifyMigrationRestart"))
        val id = rule.activity.getSharedPreferences("phase2-test", 0).getString("migrationId", null)!!
        val vm = model(); rule.waitUntil(20_000) { vm.state.value.workspace?.project?.id == id && "0-0" in vm.state.value.sprites }
        val w = vm.state.value.workspace!!
        assertEquals(Camera(2f, 4f, 1.5f), w.session.camera); assertEquals(TileCode.Number(57), w.session.selected)
        assertEquals(Tool.SELECT, w.session.tool); assertEquals(CellRect(1, 2, 3, 4), w.session.selection)
        assertEquals("編集済み", w.project.parameters["migration_param"]); assertEquals(JsonPrimitive("保持"), w.project.runtimeExtra["unknown"])
        assertEquals(1, w.session.history.undo.size); assertEquals("0-0", w.project.stages[0].layers[0].editorAsset)
        assertEquals(1, vm.state.value.index.count { it.id == id })
        rule.runOnUiThread { vm.back(); vm.delete(id) }; rule.waitUntil(20_000) { vm.state.value.index.none { it.id == id } }
        println("MIGRATION_FORCE_STOP_RESTORE_CONFIRMED maps, unknown, param, camera, tool, selection, history, local sprite, single index entry")
    }
}
