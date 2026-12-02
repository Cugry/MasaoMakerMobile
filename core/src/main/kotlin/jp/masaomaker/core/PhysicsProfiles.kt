package jp.masaomaker.core

import kotlin.math.floor

enum class PhysicsProfileId { StandardGround, EdgeGround, WallCeiling, MovingPlatform, Water, SpecialPlayer }
data class PhysicsProfile(val id: PhysicsProfileId, val version: String, val predictive: Boolean, val evidence: String)
/** Registry is extensible; research profiles cannot silently use the standard collision model. */
object PhysicsProfiles {
    val profiles = listOf(
        PhysicsProfile(PhysicsProfileId.StandardGround, PhysicsLab.MODEL_VERSION, true, "元Runtimeで検証した通常地面の離散モデル"),
        PhysicsProfile(PhysicsProfileId.EdgeGround, "edge-research-1", false, "端での離陸・着地は独立検証。全幅支持がない場合UNKNOWN"),
        PhysicsProfile(PhysicsProfileId.WallCeiling, "collision-research-1", false, "壁・天井の応答は通常モデルへ混ぜない"),
        PhysicsProfile(PhysicsProfileId.MovingPlatform, "moving-research-1", false, "移動床の相対位置・離陸時刻は研究対象"),
        PhysicsProfile(PhysicsProfileId.Water, "water-research-1", false, "水中は別物理。PredictionはUNKNOWN"),
        PhysicsProfile(PhysicsProfileId.SpecialPlayer, "special-research-1", false, "獲得能力・特殊主人公の根拠不足"))
    fun get(id: PhysicsProfileId) = profiles.single { it.id == id }
    fun predict(id: PhysicsProfileId, stage: Stage, context: PhysicsContext, request: JumpRequest, check: () -> Unit = {}): JumpPrediction {
        val profile = get(id)
        return if (profile.predictive) StandardJumpModel.predict(stage, context, request, check)
        else JumpPrediction(listOf(PredictionFrame(request.launch, 0)), null, 0f, 0, PhysicsConfidence.Unsupported,
            listOf(profile.evidence), null, request, profile.version, EvidenceKind.UNKNOWN, id)
    }
    fun select(stage: Stage, context: PhysicsContext, point: TracePoint, abilities: Int = 0): PhysicsProfile {
        if (!context.supported || abilities > 0 && abilities and 64 == 0) return get(PhysicsProfileId.SpecialPlayer)
        val layer = stage.layers.first { it.kind == LayerKind.MAIN }
        val x = floor(point.x).toInt(); val y = floor(point.y).toInt()
        val tiles = (x - 1..x + 1).flatMap { xx -> (y - 1..y + 1).map { yy -> (layer[Cell(xx, yy)] as? TileCode.Number)?.value } }
        if (52 in tiles || abilities and 64 != 0) return get(PhysicsProfileId.Water)
        if (tiles.any { it in setOf(75, 76, 77, 93) }) return get(PhysicsProfileId.MovingPlatform)
        val supportY = floor(point.y + .5f).toInt()
        if (StandardCollision.solid(layer[Cell(x, y - 1)]) || StandardCollision.solid(layer[Cell(x - 1, y)]) || StandardCollision.solid(layer[Cell(x + 1, y)])) return get(PhysicsProfileId.WallCeiling)
        val left = floor(point.x - .5f + .001f).toInt(); val right = floor(point.x + .5f - .001f).toInt()
        if (!(left..right).all { StandardCollision.solid(layer[Cell(it, supportY)]) }) return get(PhysicsProfileId.EdgeGround)
        return get(PhysicsProfileId.StandardGround)
    }
}

data class JumpInputEvidence(val events: List<InputEvent>, val horizontalAtLaunch: Set<RuntimeControl>,
    val jumpPressMs: Long?, val holdMs: Long?, val directionChanges: Int, val fitEligible: Boolean, val reasons: List<String>)
object InputAwarePhysics {
    fun evidence(session: TraceSession, jump: JumpSegment): JumpInputEvidence {
        val start = session.samples.times[jump.first]; val end = session.samples.times[jump.last]
        val input = session.inputs
        val events = input?.events?.filter { it.t in (start - 250).coerceAtLeast(0)..end }.orEmpty()
        val press = events.lastOrNull { it.control in setOf(RuntimeControl.Jump, RuntimeControl.JumpZ) && it.action == InputAction.Press && it.t <= start + session.intervalMs * 2 }
        val release = press?.let { p -> input?.events?.firstOrNull { it.sequence > p.sequence && it.keyCode == p.keyCode && it.action == InputAction.Release } }
        val held = input?.heldAt(start)?.map(RuntimeControl::fromKey)?.filter { it in setOf(RuntimeControl.Left, RuntimeControl.Right) }?.toSet().orEmpty()
        val reasons = buildList {
            if (session.replayCapability != ReplayCapability.FullInput) add("FullInputではない")
            if (press == null) add("離陸に対応するJump入力がない")
            if (!jump.complete) add("着地未観測")
            if ((jump.first..jump.last).any { session.samples.abilities[it] != 0 }) add("獲得能力・状態が標準と確認できない")
        }
        val directions = events.filter { it.control in setOf(RuntimeControl.Left, RuntimeControl.Right) && it.action == InputAction.Press }.map { it.control }
        return JumpInputEvidence(events, held, press?.t, release?.let { it.t - press!!.t },
            directions.zipWithNext().count { (a, b) -> a != b }, reasons.isEmpty(), reasons)
    }
}
