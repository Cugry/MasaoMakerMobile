package jp.masaomaker.core

import kotlinx.serialization.json.*
import kotlin.math.hypot

enum class CounterfactualPolicy { Stop, Continue, TakeOver }
enum class DivergenceType { Position, Ground, Stage, Condition, Ability, Death, Timing, Unsupported }
enum class DivergenceSeverity { Minor, Meaningful, Major }
enum class ChangedRegionRelation { NearChangedRegion, AwayFromChangedRegion, Unknown }
data class FirstDivergence(val frame: Int, val timestamp: Long, val expected: TraceSample, val actual: TraceSample,
    val type: DivergenceType, val severity: DivergenceSeverity, val errorCells: Float,
    val relation: ChangedRegionRelation, val reasons: List<String>)
data class CounterfactualResult(val matchedUntilFrame: Int = -1, val checks: Int = 0,
    val firstDivergence: FirstDivergence? = null, val historicalOutcome: String = "Unknown",
    val currentOutcome: String = "Running", val takeoverFrame: Int? = null,
    val comparisonCpuMs: Double = 0.0, val maxComparisonMs: Double = 0.0)
data class CounterfactualEligibility(val unchanged: Boolean, val current: List<StageGeometryFingerprint>,
    val changedRegions: Map<Int, List<CellRect>>, val warnings: List<String>)

/** Eligibility is independent of Export and Exact Replay. No historical map snapshot is restored. */
object CounterfactualComparison {
    fun eligibility(source: TraceSession, project: MasaoProject, current: List<StageGeometryFingerprint>,
        availableKeys: Set<String>, localResourcesAvailable: Boolean = true): CounterfactualEligibility {
        RuntimeIdentity.requireReplay(source, project)
        require(source.projectId == project.id && source.replayCapability == ReplayCapability.FullInput && source.samples.size > 0) { "完全な入力と観測frameを持つ記録が必要です" }
        require(source.runtimeIdentity != null && source.runtimeInfo.contains("CanvasMasao v5.6.3 original")) { "対応Runtimeの記録が必要です" }
        require(source.launchMode == TraceLaunchMode.NormalPlay) { "比較Replayは通常のStage Start記録が対象です。PFHは通常Replayを使用してください" }
        require(source.revisions.size == project.stages.size && source.widths.size == project.stages.size && current.size == source.revisions.size) { "Stage構成・記録時のRevisionが不足しています" }
        require((1 until source.samples.size).all { source.samples.frames[it - 1] < source.samples.frames[it] }) { "観測frameが欠落・重複しています" }
        require(source.samples.runtimeTimes.all { it >= 0 } && source.samples.lives.all { it >= 0 } && source.samples.abilities.all { it >= 0 } && source.samples.deathCounts.all { it >= 0 }) { "比較に必要な主人公状態が不足しています" }
        require(project.runtimeExtra.keys.none { it in OriginalRuntimeCompatibilityValidator.extensionKeys } && project.provenance?.get("extraction")?.jsonPrimitive?.content != "Partial") { "JS拡張・部分抽出作品は比較Replayに対応していません" }
        val compatibility = OriginalRuntimeCompatibilityValidator.inspect(project, availableKeys)
        require(compatibility.canExport && localResourcesAvailable) { "現在の必須素材・Runtime互換性を確認してください" }
        val oldClass = source.executionContext?.get("compatibility")?.jsonPrimitive?.content
        if (oldClass != null) require(oldClass == compatibility.status.name) { "記録時と現在の公開Runtime互換クラスが異なります" }
        val warnings = buildList {
            if (source.revisions.zip(current).any { it.first.parameterHash != it.second.parameterHash }) {
                require(oldClass != null) { "古い記録では変更前の互換クラスを検証できません。Phase 8で記録した入力を使用してください" }
                add("地形以外の実行設定も変わっています。差の原因を地形だけに限定できません。")
            }
            if (oldClass == null) add("旧記録には素材hashがありません。標準素材と同一設定の範囲で比較します。")
            if (source.executionContext == null) require(project.localAssets.isEmpty() && project.stages.all { s -> s.layers.all { it.editorAsset == null } }) { "独自素材の比較にはPhase 8の新しい記録が必要です" }
            add("敵・弾・乱数等でも差が出ます。変更領域付近であっても原因を断定しません。")
        }
        val regions = source.revisions.zip(current).filter { (old,now) -> old.width==now.width && old.height==now.height }.associate { (old,now) -> now.stage to GeometryRevision.difference(old,now).changedBounds }
        return CounterfactualEligibility(source.revisions.zip(current).all { it.first.hash == it.second.hash }, current, regions, warnings)
    }
    fun compare(expected: TraceSample, actual: TraceSample, changedRegions: Map<Int,List<CellRect>> = emptyMap()): FirstDivergence? {
        require(expected.frame == actual.frame && expected.frame >= 0) { "同じengine frameだけを比較してください" }
        val distance = hypot(expected.rawX-actual.rawX,expected.rawY-actual.rawY)/32f
        val reasons = buildList {
            if (expected.stage != actual.stage) add("stage")
            if (expected.deathCount != actual.deathCount || expected.lives != actual.lives) add("death")
            if (expected.condition != actual.condition || expected.mode != actual.mode) add("condition")
            if (expected.ground != actual.ground) add("ground")
            if (expected.abilities != actual.abilities) add("abilities")
            if (expected.runtimeTime != actual.runtimeTime) add("runtime time")
            if (distance > .0001f) add("position")
        }
        if (reasons.isEmpty()) return null
        val missing = listOf(expected.runtimeTime,actual.runtimeTime,expected.lives,actual.lives,expected.abilities,actual.abilities,expected.deathCount,actual.deathCount).any{it<0}
        val type = when { missing -> DivergenceType.Unsupported; "stage" in reasons -> DivergenceType.Stage; "death" in reasons -> DivergenceType.Death
            "condition" in reasons -> DivergenceType.Condition; "ground" in reasons -> DivergenceType.Ground; "abilities" in reasons -> DivergenceType.Ability
            "runtime time" in reasons -> DivergenceType.Timing; else -> DivergenceType.Position }
        val severity = if(type in setOf(DivergenceType.Stage,DivergenceType.Death,DivergenceType.Unsupported)||distance>1f) DivergenceSeverity.Major
            else if(type!=DivergenceType.Position||distance>.25f) DivergenceSeverity.Meaningful else DivergenceSeverity.Minor
        val rects = changedRegions[actual.stage]
        val points = listOf(RuntimeCoordinateMapper.center(expected.rawX,expected.rawY),RuntimeCoordinateMapper.center(actual.rawX,actual.rawY))
        val relation = if(rects==null) ChangedRegionRelation.Unknown else if(rects.any { r -> points.any { it.x>=r.left-1 && it.x<=r.right+1 && it.y>=r.top-1 && it.y<=r.bottom+1 } }) ChangedRegionRelation.NearChangedRegion else ChangedRegionRelation.AwayFromChangedRegion
        return FirstDivergence(expected.frame,expected.t,expected,actual,type,severity,distance,relation,reasons)
    }
    fun sample(value: TraceSample) = JsonArray(listOf(JsonPrimitive(value.t),JsonPrimitive(value.frame),JsonPrimitive(value.stage),JsonPrimitive(value.rawX),JsonPrimitive(value.rawY),
        JsonPrimitive(value.mode),JsonPrimitive(value.condition),JsonPrimitive(value.ground),JsonPrimitive(value.runtimeTime),JsonPrimitive(value.lives),JsonPrimitive(value.abilities),JsonPrimitive(value.deathCount)))
    fun sample(value: JsonArray): TraceSample { require(value.size==12); return TraceSample(value[0].jsonPrimitive.long,value[2].jsonPrimitive.int,value[3].jsonPrimitive.float,value[4].jsonPrimitive.float,
        value[5].jsonPrimitive.int,value[6].jsonPrimitive.int,value[7].jsonPrimitive.int,1,value[1].jsonPrimitive.int,value[8].jsonPrimitive.int,value[9].jsonPrimitive.int,value[10].jsonPrimitive.int,value[11].jsonPrimitive.int) }
    fun encode(result: CounterfactualResult) = buildJsonObject {
        put("matchedUntilFrame",result.matchedUntilFrame);put("checks",result.checks);put("historicalOutcome",result.historicalOutcome);put("currentOutcome",result.currentOutcome)
        result.takeoverFrame?.let { put("takeoverFrame",it) };put("comparisonCpuMs",result.comparisonCpuMs);put("maxComparisonMs",result.maxComparisonMs)
        result.firstDivergence?.let { d -> put("firstDivergence",buildJsonObject { put("frame",d.frame);put("timestamp",d.timestamp);put("expected",sample(d.expected));put("actual",sample(d.actual));
            put("type",d.type.name);put("severity",d.severity.name);put("errorCells",d.errorCells);put("relation",d.relation.name);put("reasons",JsonArray(d.reasons.map(::JsonPrimitive))) }) }
    }
    fun decode(value: JsonObject) = CounterfactualResult(value.getValue("matchedUntilFrame").jsonPrimitive.int,value.getValue("checks").jsonPrimitive.int,
        value["firstDivergence"]?.takeUnless{it==JsonNull}?.jsonObject?.let { d -> FirstDivergence(d.getValue("frame").jsonPrimitive.int,d.getValue("timestamp").jsonPrimitive.long,
            sample(d.getValue("expected").jsonArray),sample(d.getValue("actual").jsonArray),DivergenceType.valueOf(d.getValue("type").jsonPrimitive.content),DivergenceSeverity.valueOf(d.getValue("severity").jsonPrimitive.content),
            d.getValue("errorCells").jsonPrimitive.float,ChangedRegionRelation.valueOf(d.getValue("relation").jsonPrimitive.content),d.getValue("reasons").jsonArray.map{it.jsonPrimitive.content}) },
        value.getValue("historicalOutcome").jsonPrimitive.content,value.getValue("currentOutcome").jsonPrimitive.content,value["takeoverFrame"]?.takeUnless{it==JsonNull}?.jsonPrimitive?.int,
        value["comparisonCpuMs"]?.jsonPrimitive?.double ?: 0.0,value["maxComparisonMs"]?.jsonPrimitive?.double ?: 0.0)
}
