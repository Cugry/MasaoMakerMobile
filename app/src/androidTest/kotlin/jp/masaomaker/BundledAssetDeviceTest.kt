package jp.masaomaker

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import jp.masaomaker.core.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class BundledAssetDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]

    @Test fun newAndExistingProjectsUseBundledSpritesAndReferenceHistory() {
        val vm = model(); rule.waitUntil(15_000) { !vm.state.value.loading }
        val hashes = mapOf("pattern.gif" to "4c033e847da0437e394563def0c813c63b1a824f96e0f56cb04f2688fbfec42c",
            "mapchip.gif" to "c806f229cf8d327dd46efe17e0167b00c50005d124dccf23b1165c8a9cbe1212")
        hashes.forEach { (file, expected) ->
            val bytes = rule.activity.assets.open("masao/$file").use { it.readBytes() }
            assertEquals(expected, MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        }
        rule.runOnUiThread { vm.create("標準素材の新規・既存検証", 30, 30) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.title == "標準素材の新規・既存検証" && "0-0" in vm.state.value.sprites }
        val id = vm.state.value.workspace!!.project.id
        val image = vm.state.value.sprites.getValue("0-0")
        assertEquals(320, image.width); assertEquals(800, image.height)
        assertFalse(File(rule.activity.filesDir, "sprites/$id-0-0.png").exists())
        rule.runOnUiThread { vm.back(); vm.open(id) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.id == id && "0-0" in vm.state.value.sprites }
        assertSame(image, vm.state.value.sprites.getValue("0-0"))
        rule.runOnUiThread { vm.parameter("filename_pattern", "custom-pattern.gif") }
        rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" && vm.state.value.sprites.isEmpty() }
        rule.runOnUiThread { vm.undo() }
        rule.waitUntil(15_000) { "0-0" in vm.state.value.sprites }
        rule.runOnUiThread { vm.redo() }
        rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" && vm.state.value.sprites.isEmpty() }
        rule.runOnUiThread { vm.undo() }
        rule.waitUntil(15_000) { "0-0" in vm.state.value.sprites && vm.state.value.saveStatus == "保存済み" }
        rule.runOnUiThread { vm.parameter("filename_pattern", "pattern_pc3.gif") }
        rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" && vm.state.value.sprites["0-0"] !== image }
        assertEquals(320, vm.state.value.sprites.getValue("0-0").width)
        rule.runOnUiThread { vm.undo() }
        rule.waitUntil(15_000) { vm.state.value.sprites["0-0"] === image && vm.state.value.saveStatus == "保存済み" }
        rule.activityRule.scenario.recreate(); rule.waitForIdle()
        assertEquals(id, model().state.value.workspace!!.project.id)
        assertEquals(320, model().state.value.sprites.getValue("0-0").width)
        rule.runOnUiThread { model().back(); model().delete(id) }
        rule.waitUntil(15_000) { model().state.value.index.none { it.id == id } }
    }

    @Test fun importHonorsLayerSourcesAndKeepsCustomOverridesOnDuplicate() {
        val vm = model(); rule.waitUntil(15_000) { !vm.state.value.loading }
        val original = MasaoProject.blank(width = 30, height = 30)
        val rows = List(30) { List(30) { EMPTY } }
        val main = original.stages[0].layers[0].copy(extra = JsonObject(mapOf("src" to JsonPrimitive("./pattern.gif"))))
        val layers = listOf(main, MapLayer(LayerKind.MAPCHIP, rows),
            MapLayer(LayerKind.MAPCHIP, rows, JsonObject(mapOf("src" to JsonPrimitive("https://example.invalid/mapchip.gif")))))
        val importedData = original.copy(stages = listOf(Stage(30, 30, layers), Stage(30, 30, layers)),
            parameters = original.parameters + ("filename_pattern" to "custom.gif"))
        val input = File(rule.activity.cacheDir, "標準背景と独自素材.json").apply { writeText(MasaoAdapter.export(importedData)) }
        val previousId = vm.state.value.workspace?.project?.id
        rule.runOnUiThread { vm.import(Uri.fromFile(input)) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.id?.let { it != previousId } == true && vm.state.value.sprites.keys == setOf("0-0", "0-1", "1-0", "1-1") }
        val id = vm.state.value.workspace!!.project.id
        assertEquals(512, vm.state.value.sprites.getValue("0-1").width)
        assertEquals(512, vm.state.value.sprites.getValue("0-1").height)
        assertSame(vm.state.value.sprites.getValue("0-0"), vm.state.value.sprites.getValue("1-0"))
        assertSame(vm.state.value.sprites.getValue("0-1"), vm.state.value.sprites.getValue("1-1"))
        val custom = File(rule.activity.cacheDir, "独自背景.png")
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        custom.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }; bitmap.recycle()
        rule.runOnUiThread { vm.switchLayer(2); vm.importSprite(Uri.fromFile(custom)) }
        rule.waitUntil(15_000) { "0-2" in vm.state.value.sprites && vm.state.value.saveStatus == "保存済み" }
        assertEquals(Color.MAGENTA, vm.state.value.sprites.getValue("0-2").getPixel(10, 10))
        assertFalse("1-2" in vm.state.value.sprites)
        val beforeCopy = vm.state.value.index.map { it.id }.toSet()
        rule.runOnUiThread { vm.back(); vm.duplicate(id) }
        rule.waitUntil(15_000) { vm.state.value.index.size == beforeCopy.size + 1 }
        val copy = vm.state.value.index.first { it.id !in beforeCopy }
        rule.runOnUiThread { vm.open(copy.id) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.id == copy.id && "0-2" in vm.state.value.sprites }
        assertEquals(Color.MAGENTA, vm.state.value.sprites.getValue("0-2").getPixel(10, 10))
        assertEquals(320, vm.state.value.sprites.getValue("0-0").width)
        rule.runOnUiThread { vm.back(); vm.delete(id); vm.delete(copy.id) }
        rule.waitUntil(15_000) { vm.state.value.index.none { it.id == id || it.id == copy.id } }
    }
}
