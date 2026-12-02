package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.jsoup.Jsoup

enum class RuntimeDetectionStatus { DetectedFX, DetectedV28, Ambiguous, Unknown }
data class RuntimeDetection(val status: RuntimeDetectionStatus, val family: RuntimeFamily?, val confidence: ImportConfidence,
    val evidence: List<String>, val original: Boolean = false, val familyHint: RuntimeFamily? = null) {
    fun encode() = buildJsonObject {
        put("status", status.name); family?.let { put("family", it.name) }; put("confidence", confidence.name); put("original", original)
        familyHint?.let { put("familyHint", it.name) }; put("evidence", JsonArray(evidence.map(::JsonPrimitive)))
    }
}

object RuntimeDetector {
    fun references(html: String): List<String> {
        require(html.toByteArray().size <= 8 * 1024 * 1024)
        return Jsoup.parse(html).select("script[src]").take(64).map { it.attr("src") }
    }
    fun knownFilename(name: String) = name.substringAfterLast('/').substringBefore('?').substringBefore('#').lowercase() in setOf("canvasmasao.js", "canvasmasao_v28.js")
    fun inspect(root: JsonObject?, html: String = "", engines: JsonArray = JsonArray(emptyList())): RuntimeDetection {
        val proofs = mutableSetOf<RuntimeFamily>(); val hints = mutableSetOf<RuntimeFamily>(); val evidence = mutableListOf<String>()
        var original = false
        engines.forEach { element ->
            val e = element.jsonObject; val hash = e["sha256"]?.jsonPrimitive?.content; val profile = RuntimeProfiles.byHash(hash)
            if (profile != null) { proofs += profile.family; original = true; evidence += "SHA-256一致: ${profile.family.label} · $hash" }
            else { evidence += "改造／未確認Runtime hash: $hash"; e["url"]?.jsonPrimitive?.content?.let { url ->
                if (knownFilename(url)) hints += if (url.substringBefore('?').endsWith("CanvasMasao_v28.js", true)) RuntimeFamily.V28 else RuntimeFamily.FX
            } }
        }
        val refs = if (html.isBlank()) emptyList() else references(html)
        refs.filter(::knownFilename).forEach { name ->
            val family = if (name.substringBefore('?').endsWith("CanvasMasao_v28.js", true)) RuntimeFamily.V28 else RuntimeFamily.FX
            hints += family; evidence += "Runtime filename候補: $name（原本一致の証明ではありません）"
        }
        if (root?.containsKey("advanced-map") == true) { proofs += RuntimeFamily.FX; evidence += "FX専用advanced-map構造" }
        // Local source/sample signature combines the dedicated v28 filename and a native constructor/replacement plus row data.
        if (engines.isEmpty() && hints == setOf(RuntimeFamily.V28) && root?.get("params")?.jsonObject?.keys?.any { it.startsWith("map0-") } == true &&
            (html.contains("CanvasMasao.Game") || html.contains("JSMasao.replace"))) {
            proofs += RuntimeFamily.V28; evidence += "2.8専用filename + 正規Game/APPLET replacement + legacy map param構造"
        }
        if (proofs.size > 1 || hints.size > 1 || proofs.isNotEmpty() && hints.any { it !in proofs }) return RuntimeDetection(RuntimeDetectionStatus.Ambiguous, null, ImportConfidence.Low, evidence)
        val family = proofs.singleOrNull()
        if (family != null) return RuntimeDetection(if (family == RuntimeFamily.FX) RuntimeDetectionStatus.DetectedFX else RuntimeDetectionStatus.DetectedV28,
            family, if (original) ImportConfidence.High else ImportConfidence.Medium, evidence, original, hints.singleOrNull())
        return RuntimeDetection(if (hints.isNotEmpty()) RuntimeDetectionStatus.Ambiguous else RuntimeDetectionStatus.Unknown, null,
            ImportConfidence.Low, evidence.ifEmpty { listOf("Family固有のRuntime hash／構造がありません。制作ターゲットを選択してください。") }, false, hints.singleOrNull())
    }
}
