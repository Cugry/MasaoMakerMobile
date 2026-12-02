package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class Phase9DiagnosticsTest {
    @Test fun auditDescribesReferencesWithoutChangingExportOrExecutingCallbacks() {
        val p = MasaoProject.blank().copy(parameters = mapOf("filename_pattern" to "https://example.com/p.gif", "filename_se_coin" to "https://example.com/s.wav", "se_switch" to "2"),
            runtimeExtra = buildJsonObject { put("scripts", JsonArray(listOf(JsonPrimitive("https://example.com/masaojss-helper.js"), JsonPrimitive("https://example.com/game.js")))); put("userJS", "fetch('https://example.com/data')") })
        val before = RuntimeExport.json(p); val audit = DependencyAudit.inspect(p)
        assertEquals(DependencyType.entries.toSet(), audit.map { it.type }.toSet())
        assertTrue(audit.all { !it.included && it.destination == it.url && it.sourceField.isNotBlank() })
        assertEquals(before, RuntimeExport.json(p))
        val hash = GeometryRevision.hashText("asset")
        val downloaded = p.copy(provenance = buildJsonObject { put("assets", JsonArray(listOf(buildJsonObject { put("url", "https://example.com/original.gif"); put("reference", "original.gif"); put("sha256", hash) }))) })
        val included = DependencyAudit.inspect(downloaded, listOf(PublishFile("assets/image.gif", PublishSource.bytes("image.gif", byteArrayOf()), hash, "Local"))).single { it.included }
        assertEquals("assets/image.gif", included.destination); assertEquals("https://example.com/original.gif", included.url)
    }
    @Test fun unsupportedExtractionExplainsDynamicMutationDomAndSourcePosition() {
        val sources = listOf(
            "const p=buildMap(); new CanvasMasao.Game(p,'g');" to "dynamic function call",
            "const p={map0_0:'..'}; p.x=1; new CanvasMasao.Game(p,'g');" to "unknown mutation",
            "const p=document.getElementById('map'); new CanvasMasao.Game(p,'g');" to "DOM-generated map",
            "new CanvasMasao.Game(missing,'g');" to "未解決の変数")
        sources.forEach { (script, reason) ->
            val result = MasaoHtmlExtractor.extract("<html>\n<body>\n<script>$script</script></body></html>", "https://example.com/a.html")
            val game = result.games.single(); assertEquals(ExtractionStatus.DynamicUnsupported, game.status)
            assertEquals(3, game.line); assertTrue(game.column > 1); assertTrue(game.warnings.joinToString().contains(reason))
            assertTrue(game.warnings.joinToString().contains("https://example.com/a.html#script-1:3:"))
        }
        val dynamic = MasaoHtmlExtractor.extract("<script>document.write('<applet/>');</script><script type='module'>import x from './x.js';</script>", "https://example.com/a.html")
        assertTrue(dynamic.warnings.any { it.contains("document.write") && it.contains("a.html") })
        assertTrue(dynamic.warnings.any { it.contains("module import") })
    }
}
