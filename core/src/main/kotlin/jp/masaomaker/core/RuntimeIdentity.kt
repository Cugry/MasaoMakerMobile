package jp.masaomaker.core

import kotlinx.serialization.json.*

object RuntimeIdentity {
    fun family(context: JsonObject?, legacyInfo: String? = null): RuntimeFamily? {
        val declared = context?.get("runtimeFamily")?.jsonPrimitive?.content?.let { runCatching { RuntimeFamily.valueOf(it) }.getOrNull() }
        if (context?.containsKey("runtimeFamily") == true && declared == null) return null
        val hash = context?.get("runtimeHash")?.jsonPrimitive?.content
        val known = RuntimeProfiles.byHash(hash)?.family
        if (declared != null) return declared.takeIf { hash != null && known == declared }
        if (hash != null) return known
        // Phase 6/7 FullInput traces explicitly name the only bundled original runtime of that release.
        return RuntimeFamily.FX.takeIf { legacyInfo == "CanvasMasao v5.6.3 original" }
    }
    fun requireReplay(source: TraceSession, project: MasaoProject) {
        require(source.runtimeFamily == project.runtimeFamily) { "Runtime Familyが異なる／不明のTraceはReplayできません" }
        val hash = source.executionContext?.get("runtimeHash")?.jsonPrimitive?.content
        require(hash == null || hash == project.runtimeProfile.runtimeHash) { "TraceとProjectのRuntime hashが異なります" }
        require(project.runtimeProfile.feature(RuntimeFeature.ExactReplay) == Capability.Supported) { "${project.runtimeFamily.label}のExact / Counterfactual Replayは未対応です" }
    }
}
val TraceSession.runtimeFamily get() = RuntimeIdentity.family(executionContext, runtimeInfo)

data class FamilyConversionAnalysis(val source: RuntimeFamily, val target: RuntimeFamily, val findings: List<CompatibilityFinding>, val losslessCandidate: Boolean)
object FamilyConversion {
    /** Analysis only: no Project or Trace mutation, no deletion or implicit default conversion. */
    fun analyze(project: MasaoProject, target: RuntimeFamily): FamilyConversionAnalysis {
        val report = RuntimeProfiles.get(target).adapter.validate(project.copy(runtimeFamily = target), null)
        val uncertain = report.findings.filter { it.severity == CompatibilitySeverity.ERROR || it.code.startsWith("unknown") || it.code in setOf("standard-extension", "asset-delivery", "external-asset", "partial-import") }.toMutableList()
        if (project.runtimeFamily != target) uncertain += CompatibilityFinding("cross-family-behavior", "配置・paramの構文が共通でも動作同一は未検証です。各Familyの原本で確認が必要です。")
        return FamilyConversionAnalysis(project.runtimeFamily, target, uncertain, uncertain.isEmpty())
    }
}
