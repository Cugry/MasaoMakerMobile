package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RuntimeSoundTest {
    @Test fun testPlayKeepsEffectSettingsAndDoesNotWriteDefaultsIntoProject() {
        listOf(emptyMap(), mapOf("se_switch" to "1"), mapOf("se_switch" to "2"),
            mapOf("se_switch" to "01", "se_filename" to "2", "audio_se_switch_wave" to "2", "filename_se_jump" to "coin.au")).forEach { settings ->
            val p = MasaoProject.blank().copy(parameters = settings)
            val before = RuntimeExport.json(p)
            val params = RuntimeDocument.data(p, 0)["params"]!!.jsonObject
            settings.forEach { (key, value) -> assertEquals(value, params[key]!!.jsonPrimitive.content) }
            if ("se_switch" !in settings) assertFalse("se_switch" in params)
            assertEquals(before, RuntimeExport.json(p))
        }
    }
    @Test fun officialSoundFormatsAreKnownWhileCustomNamesRemainExternal() {
        assertEquals(48, StandardSounds.files.size)
        listOf("jump.wav" to "audio/wav", "jump.mp3" to "audio/mpeg", "jump.ogg" to "audio/ogg").forEach { (file, mime) -> assertEquals(mime, StandardSounds.mimeType(file)) }
        listOf("jump.au", "../jump.wav", "CanvasMasao.js", "custom.wav").forEach { assertNull(StandardSounds.mimeType(it)) }
        val p = MasaoProject.blank().copy(parameters = mapOf("se_switch" to "1", "filename_se_jump" to "jump.au"))
        assertFalse(OriginalRuntimeCompatibilityValidator.inspect(p).findings.any { it.code == "external-asset" })
        assertTrue(OriginalRuntimeCompatibilityValidator.inspect(p.copy(parameters = p.parameters + ("filename_se_jump" to "custom.au"))).findings.any { it.asset == "custom.au" })
    }
}
