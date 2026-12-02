package jp.masaomaker

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class EditorUiFixesDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun create(): EditorViewModel {
        val vm = model(); rule.waitUntil(30_000) { !vm.state.value.loading }
        val title = "Editor UI fixes ${System.nanoTime()}"
        rule.runOnUiThread { vm.create(title, 60, 30) }
        rule.waitUntil(30_000) { vm.state.value.workspace?.project?.title == title && "0-0" in vm.state.value.sprites }
        return vm
    }
    private fun clean(vm: EditorViewModel, id: String) {
        if (vm.state.value.runtime != null) { rule.runOnUiThread { vm.stopPlay() }; rule.waitUntil(30_000) { vm.state.value.runtime == null } }
        rule.runOnUiThread { vm.back(); vm.delete(id) }; rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
    }
    private fun screenshot(name: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bitmap ->
            File(rule.activity.getExternalFilesDir(null), "editor-ui-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        }
    }
    private fun web(view: View): WebView? = if (view is WebView) view else if (view is ViewGroup) (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
    private fun eval(js: String): JsonElement {
        val done = CountDownLatch(1); var value = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript("JSON.stringify($js)") { value = it; done.countDown() } }
        assertTrue(done.await(5, TimeUnit.SECONDS)); return MasaoAdapter.json.parseToJsonElement(MasaoAdapter.json.parseToJsonElement(value).jsonPrimitive.content)
    }
    private fun image(name: String, width: Int, height: Int, color: Int): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return File(rule.activity.cacheDir, name).also { file -> file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }; bitmap.recycle() }
    }
    private fun inspector() {
        rule.onNodeWithContentDescription("その他").performClick()
        rule.onNodeWithText("レイヤー・ステージ・設定").performClick()
    }
    @Test fun adaptivePanelMenuAndProminentPartsFindBothFloorTypes() {
        val vm = create(); val id = vm.state.value.workspace!!.project.id
        try {
            rule.waitForIdle()
            val panels = rule.onAllNodesWithContentDescription("パーツパネル").fetchSemanticsNodes().isNotEmpty()
            if (rule.activity.resources.configuration.screenWidthDp < 600) assertFalse(panels)
            screenshot("editor")
            rule.onNodeWithContentDescription("その他").performClick()
            if (panels) {
                rule.onNodeWithText("パネルを折りたたむ").performClick()
                rule.onNodeWithContentDescription("パーツパネル").assertDoesNotExist()
                rule.onNodeWithContentDescription("その他").performClick()
                rule.onNodeWithText("パネルを展開").performClick()
                rule.onNodeWithContentDescription("パーツパネル").assertExists()
            } else {
                rule.onNodeWithText("パネルを折りたたむ").assertDoesNotExist(); rule.onNodeWithText("パネルを展開").assertDoesNotExist()
                rule.onNodeWithText("今すぐ保存").performClick()
            }
            rule.onNodeWithText("パーツ").performClick()
            rule.onAllNodes(hasSetTextAction()).onLast().performTextInput("落ちる床")
            rule.onAllNodesWithContentDescription("落ちる床（乗ると落下）").onLast().performClick()
            rule.waitUntil(5_000) { vm.state.value.workspace!!.session.selected == TileCode.Number(1002) }
            rule.onNodeWithText("パーツ").performClick()
            rule.onAllNodes(hasSetTextAction()).onLast().performTextInput("下から通れる")
            rule.onAllNodesWithContentDescription("下から通れる床").onLast().performClick()
            rule.waitUntil(5_000) { vm.state.value.workspace!!.session.selected == TileCode.Number(91) }
            println("EDITOR_UI_ADAPTIVE widthDp=${rule.activity.resources.configuration.screenWidthDp} panels=$panels collapseMenuMatches=true floorsSearchable=true")
        } finally { clean(vm, id) }
    }
    @Test fun layerAndBackgroundImageResetUndoAndReopenPreserveImportedFiles() {
        var vm = create(); val id = vm.state.value.workspace!!.project.id
        try {
            val standard = vm.state.value.sprites.getValue("0-0")
            val custom = image("pattern.gif", 320, 800, Color.MAGENTA)
            rule.runOnUiThread { vm.importSprite(Uri.fromFile(custom)) }
            rule.waitUntil(20_000) { vm.state.value.sprites["0-0"]?.getPixel(0,0) == Color.MAGENTA && vm.state.value.saveStatus == "保存済み" }
            val imported = vm.state.value.workspace!!.project.stages[0].layers[0]
            val originalFile = SpriteFiles.layer(rule.activity, vm.state.value.workspace!!.project, 0, 0)
            // A retained v0.1.1 stage/layer filename must not reappear after reset/reopen.
            originalFile.copyTo(File(rule.activity.filesDir, "sprites/$id-0-0.png"), overwrite = true)
            rule.runOnUiThread { vm.importProjectImage(Uri.fromFile(custom)) }
            rule.waitUntil(20_000) { "pattern.gif" in vm.state.value.workspace!!.project.localAssets }
            inspector()
            rule.onAllNodesWithText("このレイヤーの画像を標準に戻す").onLast().performScrollTo().performClick()
            rule.waitUntil(20_000) { vm.state.value.workspace!!.project.stages[0].layers[0].useDefaultSprite && vm.state.value.sprites["0-0"] === standard && vm.state.value.saveStatus == "保存済み" }
            assertTrue(originalFile.exists()); assertEquals(imported.rows, vm.state.value.workspace!!.project.stages[0].layers[0].rows)
            pressBack(); rule.waitForIdle(); assertEquals(id, vm.state.value.workspace?.project?.id)
            rule.runOnUiThread { vm.undo() }
            rule.waitUntil(20_000) { vm.state.value.sprites["0-0"]?.getPixel(0,0) == Color.MAGENTA }
            rule.runOnUiThread { vm.redo() }; rule.waitUntil(20_000) { vm.state.value.sprites["0-0"] === standard && vm.state.value.saveStatus == "保存済み" }
            rule.activityRule.scenario.recreate(); vm = model()
            rule.waitUntil(30_000) { !vm.state.value.loading && vm.state.value.workspace?.project?.id == id && "0-0" in vm.state.value.sprites }
            assertTrue(vm.state.value.workspace!!.project.stages[0].layers[0].useDefaultSprite)
            assertNull(vm.state.value.workspace!!.project.stages[0].layers[0].editorAsset)
            assertNotEquals(Color.MAGENTA, vm.state.value.sprites.getValue("0-0").getPixel(0,0))
            rule.runOnUiThread { vm.addBackgroundLayer() }; rule.waitUntil(20_000) { vm.state.value.workspace!!.session.layer == 1 }
            val bg = image("custom-mapchip.png", 512, 512, Color.CYAN)
            rule.runOnUiThread { vm.importSprite(Uri.fromFile(bg)) }; rule.waitUntil(20_000) { vm.state.value.sprites["0-1"]?.getPixel(0,0) == Color.CYAN }
            rule.runOnUiThread { vm.resetLayerSprite() }; rule.waitUntil(20_000) { vm.state.value.workspace!!.project.stages[0].layers[1].useDefaultSprite && vm.state.value.sprites["0-1"]?.getPixel(0,0) != Color.CYAN }
            rule.runOnUiThread { vm.undo() }; rule.waitUntil(20_000) { vm.state.value.sprites["0-1"]?.getPixel(0,0) == Color.CYAN }
            rule.runOnUiThread { vm.redo() }; rule.waitUntil(20_000) { vm.state.value.saveStatus == "保存済み" }
            val picture = image("custom-background.png", 16, 16, Color.GRAY)
            rule.runOnUiThread { vm.importProjectImage(Uri.fromFile(picture)) }; rule.waitUntil(20_000) { "custom-background.png" in vm.state.value.workspace!!.project.localAssets }
            rule.runOnUiThread { vm.parameter("filename_haikei", "custom-background.png"); vm.parameter("filename_title", "custom-background.png") }
            rule.waitUntil(20_000) { vm.state.value.saveStatus == "保存済み" }
            inspector(); rule.onAllNodesWithText("背景・タイトル用の画像をリセット").onLast().performScrollTo().performClick()
            rule.waitUntil(20_000) { vm.state.value.workspace!!.project.parameters["filename_haikei"] == "haikei.gif" && "custom-background.png" !in vm.state.value.workspace!!.project.localAssets }
            pressBack(); rule.waitForIdle(); assertEquals(id, vm.state.value.workspace?.project?.id)
            rule.runOnUiThread { vm.undo() }
            rule.waitUntil(20_000) { "custom-background.png" in vm.state.value.workspace!!.project.localAssets && vm.state.value.workspace!!.project.parameters["filename_title"] == "custom-background.png" }
            rule.runOnUiThread { vm.redo(); vm.switchLayer(0) }; rule.waitUntil(20_000) { vm.state.value.saveStatus == "保存済み" }
            val w = vm.state.value.workspace!!; val plan = RuntimeGateway(rule.activity).prepare(w)
            assertEquals(setOf("pattern.gif", "mapchip.gif"), plan.standardImages.values.toSet())
            assertEquals(96, SpritePreviews.catalog(w.project)[55]!!.frame)
            println("EDITOR_UI_IMAGE_RESET main=true mapchip=true backgroundTitle=true undo=true reopen=true legacyOverrideIgnored=true importedFilesRetained=true trustedRuntimeSheets=true")
        } finally { clean(vm, id) }
    }
    @Test fun independentFallingFloorsAndNativeLadderOneWayCodesRun() {
        val vm = create(); val id = vm.state.value.workspace!!.project.id
        try {
            val changes = (0 until 60).map { CellChange(Cell(it,29),EMPTY,TileCode.Number(97)) } + listOf(
                CellChange(Cell(20,24),EMPTY,TileCode.Number(65)), CellChange(Cell(20,25),EMPTY,TileCode.Number(1002)),
                CellChange(Cell(26,25),EMPTY,TileCode.Number(1003)), CellChange(Cell(35,27),EMPTY,TileCode.Number(91)),
                CellChange(Cell(36,26),EMPTY,TileCode.Number(93)), CellChange(Cell(23,24),EMPTY,TileCode.Number(55)))
            rule.runOnUiThread { vm.execute(EditCommand.Tiles(0,0,changes)); vm.parameter("game_speed","16"); vm.parameter("time_max","1000"); vm.telemetry(false); vm.save(); vm.play() }
            rule.waitUntil(30_000) { vm.state.value.runtime?.ready == true || vm.state.value.runtime?.failures?.isNotEmpty() == true }
            assertTrue(vm.state.value.runtime.toString(), vm.state.value.runtime!!.ready)
            val initial = eval("(()=>{let m=game.__mc.mp;return {floors:m.co_a.filter(o=>o&&o.c===500).map(o=>({x:o.x,y:o.y,delayed:o.c4})),oneway:m.maps.map_bg[36][37],ladder:m.maps.map_bg[37][36]}})()").jsonObject
            assertEquals(2, initial.getValue("floors").jsonArray.size)
            assertEquals(setOf(0,1), initial.getValue("floors").jsonArray.map { it.jsonObject.getValue("delayed").jsonPrimitive.int }.toSet())
            assertEquals(15, initial.getValue("oneway").jsonPrimitive.int); assertEquals(10, initial.getValue("ladder").jsonPrimitive.int)
            rule.waitUntil(10_000) { eval("game.__mc.mp.co_a.some(o=>o&&o.c===500&&o.c4===0&&o.y>1120)").jsonPrimitive.boolean }
            assertTrue(vm.state.value.runtime!!.failures.isEmpty())
            screenshot("native-floors")
            println("EDITOR_UI_NATIVE_FLOORS codes1002+1003 created=true delayedModes=0,1 actualFloorFalls=true oneWay91=15 ladder93=10 candleFrame=96/97")
        } finally { clean(vm, id) }
    }
}
