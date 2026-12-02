package jp.masaomaker.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class ConstructionParametersTest {
    private fun field(key: String) = requireNotNull(ConstructionParameters.find(key))
    @Test fun completeCatalogMatchesSuppliedSourceAndAllDefaultsValidate() {
        assertEquals(306, ConstructionParameters.all.size)
        assertEquals(10, ConstructionParameters.categories.size)
        val source=File(System.getProperty("masao.runtimeSource"),"Documents/InitialValue.js")
        val sha=MessageDigest.getInstance("SHA-256").digest(source.readBytes()).joinToString(""){"%02X".format(it)}
        assertEquals(sha,ConstructionParameters.sourceSha256)
        assertTrue(ConstructionParameters.notice.contains("サンプル"))
        ConstructionParameters.all.forEach { assertNull(it.key,it.validationError(it.defaultValue));assertFalse(MasaoAdapter.isMapParameter(it.key)) }
    }
    @Test fun rowSpansKeepInheritedExplanationRangeAndIndividualDefault() {
        val one=field("score_1up_1");val two=field("score_1up_2")
        assertEquals("score_1up_1",two.sharedWith);assertEquals(one.description,two.description)
        assertEquals(one.documentedType,two.documentedType);assertEquals("1000",two.defaultValue)
        assertEquals(103,ConstructionParameters.all.count{it.sharedWith.isNotEmpty()})
        assertTrue(one.description.contains('\n'));assertFalse(one.description.contains("<br>"))
        assertTrue(field("ugokuyuka1_type").description.contains("ジャンプ台"))
    }
    @Test fun multiRangeAndOpenIntegerBoundsAreValidatedWithoutCoercion() {
        val f=field("ugokuyuka1_type")
        listOf("1","264","1001","1249").forEach{assertNull(f.validationError(it))}
        listOf("0","265","1000","1250","1.5","text","2147483648").forEach{assertNotNull(f.validationError(it))}
        assertNull(field("time_max").validationError("0"));assertNull(field("time_max").validationError("2147483647"));assertNotNull(field("time_max").validationError("-1"))
        assertNull(field("game_speed").validationError("00100"));assertNotNull(field("game_speed").validationError("999"))
    }
    @Test fun stringsAndUndocumentedTypesKeepEmptyAndLiteralText() {
        assertNull(field("url1").validationError(""));assertNull(field("url1").validationError("https://example.test/a?x=1&y=2"))
        val undocumented=ConstructionParameters.all.filter{it.documentedType.isEmpty()}
        assertEquals(setOf("variable_sleep_time","sleep_time_visible"),undocumented.map{it.key}.toSet())
        assertTrue(undocumented.all{it.validationError("custom") == null})
    }
    @Test fun searchSupportsNamesDescriptionsDefaultsCategoriesAndConfiguredOnly() {
        assertEquals("game_speed",ConstructionParameters.search(" GAME_SPEED ").single().key)
        assertTrue(ConstructionParameters.search("ジャンプ台").any{it.key=="ugokuyuka1_type"})
        assertEquals(31,ConstructionParameters.search(category="地図画面用").size)
        assertEquals("score_1up_2",ConstructionParameters.search("1000",configured=setOf("score_1up_2")).single().key)
        assertTrue(ConstructionParameters.search("no-matching-setting").isEmpty())
    }
    @Test fun applyUnsetAndUndoPreserveExactRawValuesOtherParametersAndMap() {
        val p=MasaoProject.blank().copy(parameters=mapOf("future_param" to "007"));val w=Workspace(p)
        val change=ConstructionParameters.change(p,"game_speed","00100")!!;val edited=w.execute(change)
        assertEquals("00100",edited.project.parameters["game_speed"]);assertEquals("007",edited.project.parameters["future_param"])
        assertEquals(p.stages,edited.project.stages);assertEquals(p.parameters,edited.undo().project.parameters)
        assertNull(ConstructionParameters.change(edited.project,"game_speed","00100"))
        val unset=edited.execute(ConstructionParameters.change(edited.project,"game_speed",null)!!)
        assertNull(unset.project.parameters["game_speed"]);assertEquals("00100",unset.undo().project.parameters["game_speed"])
        assertThrows(IllegalArgumentException::class.java){ConstructionParameters.change(p,"game_speed","999")}
        val empty=w.execute(ConstructionParameters.change(p,"url1","")!!);assertTrue(empty.project.parameters.containsKey("url1"));assertEquals("",empty.project.parameters["url1"])
    }
    @Test fun settingsExportAndBackupAsOrdinaryParamsWithoutCatalogMetadata() {
        val original=MasaoProject.blank();val p=Workspace(original).execute(ConstructionParameters.change(original,"serifu1-2","テスト & <文字> \"0\"")!!).project
        val json=RuntimeExport.json(p);val html=RuntimeExport.html(p)
        assertEquals(p.parameters,MasaoAdapter.import(json).parameters);assertEquals(p.parameters,MasaoAdapter.import(html).parameters)
        assertFalse(json.contains(ConstructionParameters.sourceSha256));assertFalse(html.contains("construction-parameters.json"))
        val snapshot=SnapshotCodec.decode(SnapshotCodec.encode(Workspace(p)));assertEquals(p.parameters,snapshot.project.parameters)
        val out=java.io.ByteArrayOutputStream();ProjectArchive.write(Workspace(p),emptyMap(),out)
        val staging=Files.createTempDirectory("catalog-archive").toFile();assertEquals(p.parameters,ProjectArchive.read(out.toByteArray().inputStream(),staging).workspace.project.parameters)
        val report=OriginalRuntimeCompatibilityValidator.inspect(p)
        assertFalse(report.findings.any{it.code=="unknown-parameters"})
    }
    @Test fun settingWarningsAndExportUseOneCatalogWithoutRewritingLegacyValues() {
        val p=MasaoProject.blank().copy(parameters=mapOf("time_max" to "-1","view_move_type" to "3","se_switch" to "3","future_param" to "007"))
        val issues=ConstructionParameters.issues(p)
        assertEquals(setOf("time_max","view_move_type","se_switch"),issues.map{it.key}.toSet())
        val report=OriginalRuntimeCompatibilityValidator.inspect(p)
        assertEquals(issues.map{it.key}.toSet(),report.findings.filter{it.code=="parameter-value"}.map{it.parameter}.toSet())
        assertEquals(p.parameters,MasaoAdapter.import(RuntimeExport.json(p)).parameters)
        assertEquals(p.parameters,MasaoAdapter.import(RuntimeExport.html(p)).parameters)
        val changed=Workspace(p).execute(ConstructionParameters.change(p,"time_max","0")!!)
        assertFalse(ConstructionParameters.issues(changed.project).any{it.key=="time_max"})
        assertEquals(p.parameters,changed.undo().project.parameters)
    }
    @Test fun validCatalogIntegersKeepLeadingZerosWithoutLegacyBooleanWarnings() {
        val p=MasaoProject.blank().copy(parameters=mapOf("time_max" to "0","view_move_type" to "02","easy_mode" to "01","j_fire_mkf" to "02","water_clear_switch" to "01"))
        assertTrue(ConstructionParameters.issues(p).isEmpty())
        assertFalse(OriginalRuntimeCompatibilityValidator.inspect(p).findings.any{it.code=="parameter-value"})
        assertEquals(p.parameters,MasaoAdapter.import(RuntimeExport.json(p)).parameters)
    }
    @Test fun documentedChoicesKeepLabelsContinuationsRangesAndStageVariants() {
        assertEquals("地図画面で選ぶ",field("stage_select").choice("02")!!.label)
        assertEquals(field("scroll_mode").choices,field("scroll_mode_f").choices)
        assertEquals("※Canvas版で追加",field("audio_se_switch_wave").choiceNotes)
        assertTrue(field("control_parts_visible").choiceNotes.contains("デバッグ用"))
        val athletic=field("ugokuyuka1_type")
        assertEquals(513,athletic.choices.size)
        assertEquals("ジャンプ台",athletic.choice("7")!!.label)
        assertTrue(athletic.choices.any { it.label.contains("\nここへ全部持って行くとクリア") })
        assertEquals("その番号-1000のマップチップ",athletic.choice("1249")!!.label)
        assertTrue(field("time_max").choices.isEmpty())
        assertTrue(field("game_speed").choices.isEmpty())
        assertTrue(field("backcolor_red").choices.isEmpty())
    }
    @Test fun manualChoiceOptInPreservesCustomIntegerAcrossHistoryAndExportWithoutBypassingOtherGuards() {
        val p=MasaoProject.blank()
        assertThrows(IllegalArgumentException::class.java) { ConstructionParameters.change(p,"view_move_type","00099") }
        val edited=Workspace(p).execute(ConstructionParameters.change(p,"view_move_type","00099",manualInput=true)!!)
        assertEquals("00099",edited.project.parameters["view_move_type"])
        assertEquals(p.parameters,edited.undo().project.parameters)
        assertEquals("00099",MasaoAdapter.import(RuntimeExport.json(edited.project)).parameters["view_move_type"])
        assertEquals("00099",SnapshotCodec.decode(SnapshotCodec.encode(edited)).project.parameters["view_move_type"])
        for(value in listOf("1.5","text","2147483648")) assertNotNull(field("view_move_type").validationError(value,manualInput=true))
        assertThrows(IllegalArgumentException::class.java) { ConstructionParameters.change(p,"game_speed","999",manualInput=true) }
        assertThrows(IllegalArgumentException::class.java) { ConstructionParameters.change(MasaoProject.blank(runtimeFamily=RuntimeFamily.V28),"se_switch","99",manualInput=true) }
    }
}
