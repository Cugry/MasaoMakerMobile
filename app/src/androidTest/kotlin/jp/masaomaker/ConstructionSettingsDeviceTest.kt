package jp.masaomaker

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import jp.masaomaker.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ConstructionSettingsDeviceTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private fun model()=ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun open():EditorViewModel {
        val vm=model();rule.waitUntil(30_000){!vm.state.value.loading}
        val title="設定一覧検証 ${System.nanoTime()}"
        rule.runOnUiThread{vm.dismissError();vm.create(title,60,30)}
        rule.waitUntil(30_000){vm.state.value.workspace?.project?.title==title}
        rule.runOnUiThread{vm.parameter("future_param","007")}
        rule.waitUntil(20_000){!vm.state.value.busy&&vm.state.value.workspace?.project?.parameters?.get("future_param")=="007"}
        rule.onNodeWithContentDescription("その他").performClick()
        rule.onNodeWithText("設定項目一覧（まさおコンストラクション）").performClick()
        rule.onNodeWithText("まさおコンストラクション · 全306項目").assertIsDisplayed()
        screenshot("list")
        return vm
    }
    private fun select(key:String) {
        val search=rule.onNode(hasSetTextAction() and hasText("名前・説明・初期値を検索"))
        search.performTextClearance();search.performTextInput(key)
        rule.onNode(hasText(key) and !hasSetTextAction()).performClick()
    }
    private fun value(text:String) {
        if(rule.onAllNodes(hasSetTextAction() and hasText("設定値")).fetchSemanticsNodes().isEmpty()) {
            rule.onNodeWithContentDescription("数値を手動入力").performScrollTo().performClick()
        }
        val input=rule.onNode(hasSetTextAction() and hasText("設定値"))
        input.performScrollTo();input.performTextClearance();if(text.isNotEmpty())input.performTextInput(text)
    }
    private fun click(label:String)=rule.onNodeWithText(label).performScrollTo().performClick()
    private fun screenshot(name:String) {
        rule.waitForIdle();Thread.sleep(350) // Native Dialog window animation is outside the Compose clock.
        val bitmap=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val directory=java.io.File(rule.activity.getExternalFilesDir(null),"catalog-verification").apply{mkdirs()}
        java.io.File(directory,"$name.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()
    }
    private fun changed(vm:EditorViewModel,key:String,expected:String?)=rule.waitUntil(20_000){!vm.state.value.busy&&vm.state.value.workspace!!.project.parameters[key]==expected}
    private fun clean(vm:EditorViewModel,id:String) {
        rule.onNodeWithContentDescription("設定一覧へ戻る").performClick()
        rule.onNodeWithContentDescription("設定一覧を閉じる").performClick()
        rule.runOnUiThread{vm.back()};rule.waitUntil(30_000){vm.state.value.workspace==null}
        rule.runOnUiThread{vm.delete(id)};rule.waitUntil(30_000){vm.state.value.index.none{it.id==id}}
    }
    @Test fun nativeIntegerSettingValidatesUndoUnsetRecreateAndSavesOrdinaryParam() {
        var vm=open();val original=vm.state.value.workspace!!.project;val id=original.id
        select("game_speed")
        assertEquals(original.parameters,vm.state.value.workspace!!.project.parameters)
        rule.onNodeWithText("資料の初期値：「70」").assertExists()
        value("999");rule.onNodeWithText("この値を適用").assertIsNotEnabled()
        value("00100");click("この値を適用");changed(vm,"game_speed","00100")
        rule.onNodeWithText("Undo").performClick();changed(vm,"game_speed",null)
        rule.onNodeWithText("Redo").performClick();changed(vm,"game_speed","00100")
        click("初期値を入力");click("この値を適用");changed(vm,"game_speed","70")
        click("設定解除（未設定に戻す）");changed(vm,"game_speed",null)
        rule.onNodeWithText("Undo").performClick();changed(vm,"game_speed","70")
        rule.runOnUiThread{vm.save()};rule.waitUntil(20_000){vm.state.value.saveStatus=="保存済み"}
        rule.activityRule.scenario.recreate();vm=model();rule.waitForIdle()
        rule.onNodeWithText("game_speed").assertExists();assertEquals("70",vm.state.value.workspace!!.project.parameters["game_speed"])
        screenshot("integer-detail")
        val saved=ProjectRepository(java.io.File(rule.activity.filesDir,"projects")).load(id).workspace.project
        assertEquals("70",saved.parameters["game_speed"]);assertEquals("007",saved.parameters["future_param"]);assertEquals(original.stages,saved.stages)
        assertEquals(saved.parameters,MasaoAdapter.import(RuntimeExport.json(saved)).parameters)
        assertEquals(saved.parameters,MasaoAdapter.import(RuntimeExport.html(saved)).parameters)
        println("CONSTRUCTION_CATALOG integer validation/Undo/Redo/unset/recreation/save/public JSON+HTML PASS")
        clean(vm,id)
    }
    @Test fun nativeStringSettingPreservesLiteralAndEmptyAndSupportsConfiguredFilter() {
        val vm=open();val id=vm.state.value.workspace!!.project.id
        rule.onNodeWithText("すべての分類 ▾").performClick();rule.onNodeWithText("地図画面用").performClick()
        rule.onNodeWithText("31件 · ${vm.state.value.saveStatus}").assertExists()
        rule.onNodeWithText("地図画面用 ▾").performClick();rule.onNodeWithText("すべての分類").performClick()
        select("serifu1-2")
        rule.onNodeWithText("serifu1-1と共通の説明・有効範囲です。").assertExists()
        val literal="p & <文字> \"0\""
        value(literal);assertNull(vm.state.value.runtime);click("この値を適用");changed(vm,"serifu1-2",literal)
        value("");click("この値を適用");changed(vm,"serifu1-2","")
        assertTrue(vm.state.value.workspace!!.project.parameters.containsKey("serifu1-2"))
        rule.onNodeWithContentDescription("設定一覧へ戻る").performClick()
        rule.onNodeWithContentDescription("設定済みだけ表示").performClick()
        rule.onNode(hasText("serifu1-2") and !hasSetTextAction()).assertIsDisplayed()
        rule.onNode(hasText("serifu1-2") and !hasSetTextAction()).performClick();click("設定解除（未設定に戻す）");changed(vm,"serifu1-2",null)
        println("CONSTRUCTION_CATALOG categories/shared description/literal string/empty vs absent/filter PASS")
        clean(vm,id)
    }
    @Test fun inspectorHasOneStandardEditorAndRedirectsKnownRawKeys() {
        val vm=open();val id=vm.state.value.workspace!!.project.id
        rule.onNodeWithContentDescription("設定一覧を閉じる").performClick()
        if(rule.onAllNodes(hasSetTextAction() and hasText("param名")).fetchSemanticsNodes().isEmpty()) {
            rule.onNodeWithContentDescription("その他").performClick()
            rule.onNodeWithText("レイヤー・ステージ・設定").performClick()
        }
        rule.onNode(hasSetTextAction() and hasText("ゲーム速度")).assertDoesNotExist()
        rule.onNode(hasSetTextAction() and hasText("制限時間（秒）")).assertDoesNotExist()
        val raw=rule.onNode(hasSetTextAction() and hasText("param名"))
        raw.performScrollTo();raw.performTextClearance();raw.performTextInput("game_speed")
        rule.onNodeWithText("適用（Undo可能）").assertDoesNotExist()
        val redirect=rule.onNodeWithText("この項目を設定一覧で開く")
        redirect.performScrollTo();screenshot("unified-inspector-redirect");redirect.performClick()
        rule.onNode(hasText("game_speed") and !hasSetTextAction()).assertExists()
        value("00100");click("この値を適用");changed(vm,"game_speed","00100")
        assertEquals("007",vm.state.value.workspace!!.project.parameters["future_param"])
        screenshot("unified-standard-detail")
        clean(vm,id)
    }
    @Test fun importedLegacyValuesStayIntactAndWarningsOpenTheirStandardSetting() {
        val vm=open();val original=vm.state.value.workspace!!.project;val id=original.id
        rule.runOnUiThread{vm.parameter("time_max","-1");vm.parameter("view_move_type","3")}
        changed(vm,"view_move_type","3")
        rule.runOnUiThread{vm.previewExport(id,false)}
        rule.waitUntil(20_000){vm.state.value.exportPreview!=null}
        val warning=vm.state.value.exportPreview!!.report.findings.single{it.code=="parameter-value"&&it.parameter=="time_max"}
        rule.runOnUiThread{vm.navigateCompatibility(id,warning)}
        rule.waitUntil(20_000){vm.state.value.focusedParameter=="time_max"}
        rule.onNodeWithText("time_max").assertExists()
        assertEquals("-1",vm.state.value.workspace!!.project.parameters["time_max"])
        rule.onNodeWithText("現在の設定：「-1」").assertExists()
        value("0");click("この値を適用");changed(vm,"time_max","0")
        rule.onNodeWithText("Undo").performClick();changed(vm,"time_max","-1")
        rule.onNodeWithText("Redo").performClick();changed(vm,"time_max","0")
        val p=vm.state.value.workspace!!.project
        assertEquals("3",p.parameters["view_move_type"]);assertEquals(original.stages,p.stages)
        assertEquals(p.parameters,MasaoAdapter.import(RuntimeExport.json(p)).parameters)
        screenshot("legacy-warning-detail")
        clean(vm,id)
    }
    @Test fun backgroundEditingAndTestPlayHonorTheExplicitStandardLayerSetting() {
        val vm=open();val id=vm.state.value.workspace!!.project.id
        select("layer_mode");value("1");click("この値を適用");changed(vm,"layer_mode","1")
        rule.runOnUiThread{vm.addBackgroundLayer()}
        rule.waitUntil(20_000){!vm.state.value.busy&&vm.state.value.workspace!!.project.stages[0].layers.size==2}
        assertEquals("1",vm.state.value.workspace!!.project.parameters["layer_mode"])
        rule.onNodeWithText("Undo").performClick()
        rule.waitUntil(20_000){vm.state.value.workspace!!.project.stages[0].layers.size==1}
        assertEquals("1",vm.state.value.workspace!!.project.parameters["layer_mode"])
        rule.onNodeWithText("Redo").performClick()
        rule.waitUntil(20_000){vm.state.value.workspace!!.project.stages[0].layers.size==2}
        val workspace=vm.state.value.workspace!!
        val off=RuntimeGateway(rule.activity).prepare(workspace)
        assertTrue(off.html.contains("\"layer_mode\":\"1\""))
        assertEquals(workspace,vm.state.value.workspace)
        val implicit=workspace.copy(project=workspace.project.copy(parameters=workspace.project.parameters-"layer_mode"))
        assertTrue(RuntimeGateway(rule.activity).prepare(implicit).html.contains("\"layer_mode\":\"2\""))
        assertFalse(implicit.project.parameters.containsKey("layer_mode"))
        screenshot("layer-setting-priority")
        clean(vm,id)
    }
    @Test fun documentedChoicePickerAndManualOverridePreserveCustomValuesAcrossUndoSaveAndReopen() {
        var vm=open();val id=vm.state.value.workspace!!.project.id
        select("view_move_type")
        rule.onNode(hasSetTextAction() and hasText("設定値")).assertDoesNotExist()
        rule.onNodeWithText(ConstructionParameters.find("view_move_type")!!.description).assertDoesNotExist()
        rule.onNodeWithContentDescription("設定値を選択").performScrollTo().performClick()
        screenshot("choice-list")
        rule.onNodeWithText("2  左進行用の視界").performClick()
        assertNull(vm.state.value.workspace!!.project.parameters["view_move_type"])
        click("この値を適用");changed(vm,"view_move_type","2")
        screenshot("choice-detail")
        value("00099");click("この値を適用");changed(vm,"view_move_type","00099")
        rule.onNodeWithText("Undo").performClick();changed(vm,"view_move_type","2")
        rule.onNodeWithText("Redo").performClick();changed(vm,"view_move_type","00099")
        value("1.5");rule.onNodeWithText("この値を適用").assertIsNotEnabled()
        value("00099")
        rule.runOnUiThread { vm.save() };rule.waitUntil(20_000) { vm.state.value.saveStatus=="保存済み" }
        rule.activityRule.scenario.recreate();vm=model();rule.waitForIdle()
        rule.onNode(hasSetTextAction() and hasText("設定値")).assertTextContains("00099")
        screenshot("choice-manual")
        assertEquals("00099",MasaoAdapter.import(RuntimeExport.json(vm.state.value.workspace!!.project)).parameters["view_move_type"])
        rule.onNodeWithContentDescription("数値を手動入力").performScrollTo().performClick()
        rule.onNodeWithContentDescription("設定値を選択").performClick()
        rule.onNodeWithText("1  右進行用の視界").performClick()
        click("この値を適用");changed(vm,"view_move_type","1")
        rule.onNodeWithContentDescription("設定一覧へ戻る").performClick()
        select("ugokuyuka1_type")
        rule.onNodeWithContentDescription("設定値を選択").performScrollTo().performClick()
        rule.onNode(hasSetTextAction() and hasText("番号・選択肢を検索")).performTextInput("1249")
        rule.onNodeWithText("1249  その番号-1000のマップチップ").performClick()
        click("この値を適用");changed(vm,"ugokuyuka1_type","1249")
        println("CONSTRUCTION_CHOICES picker=true noDuplicateDescription=true manualOutOfRange=true undo=true reopen=true export=true searchableRange=true")
        clean(vm,id)
    }
}
