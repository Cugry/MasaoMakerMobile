package jp.masaomaker.core

import kotlinx.serialization.json.*
import kotlin.math.*

enum class EvidenceKind { OBSERVED, PREDICTED, INFERRED, UNKNOWN }
enum class PhysicsConfidence { High, Medium, Low, Unsupported }

/** Only parameters whose effect was checked in the supplied original source. */
data class PhysicsContext(val parameters: Map<String, String>, val extensionPresent: Boolean, val runtimeFamily: RuntimeFamily = RuntimeFamily.FX) {
    val hash get() = GeometryRevision.hashText(GeometryRevision.canonical(encode()))
    val frameMs get() = (parameters["game_speed"]?.toIntOrNull() ?: 70).coerceIn(1, 500)
    val reasons get() = buildList {
        if (RuntimeProfiles.get(runtimeFamily).feature(RuntimeFeature.Prediction) != Capability.Supported) add("Version 2.8のPhysics Predictionは未検証です")
        if (runtimeFamily == RuntimeFamily.FX) {
            if (parameters["j_tokugi"] != "1") add("特殊主人公: j_tokugi")
            listOf("j_add_tokugi", "j_add_tokugi2", "j_add_tokugi3", "j_add_tokugi4").forEach {
                if (parameters[it] !in setOf("0", "1")) add("追加能力: $it")
            }
            if (parameters["scroll_area"] != "1" || parameters["view_move_type"] != "1") add("特殊scroll")
        }
        if (extensionPresent) add("JSS / user JavaScriptによる物理変更の可能性")
    }
    val supported get() = reasons.isEmpty()
    internal fun encode() = buildJsonObject {
        put("parameters", JsonObject(parameters.mapValues { JsonPrimitive(it.value) })); put("extension", extensionPresent); if (runtimeFamily != RuntimeFamily.FX) put("runtimeFamily", runtimeFamily.name)
    }
    companion object {
        private val defaults = mapOf("j_tokugi" to "1", "j_add_tokugi" to "1", "j_add_tokugi2" to "1", "j_add_tokugi3" to "1",
            "j_add_tokugi4" to "1", "scroll_area" to "1", "view_move_type" to "1", "game_speed" to "70", "variable_sleep_time" to "1")
        fun from(project: MasaoProject) = PhysicsContext(if (project.runtimeFamily == RuntimeFamily.FX) defaults.mapValues { (key, default) -> project.parameters[key] ?: default }
            else project.parameters.filterKeys { it in defaults && project.runtimeProfile.parameter(it) == Capability.Supported },
            project.runtimeExtra.keys.any { it in OriginalRuntimeCompatibilityValidator.extensionKeys } ||
                project.advancedExtra.keys.any { it in OriginalRuntimeCompatibilityValidator.extensionKeys }, project.runtimeFamily)
        internal fun decode(json: JsonObject): PhysicsContext {
            val p = json.getValue("parameters").jsonObject; require(p.size <= defaults.size && p.all { it.key in defaults && it.value.jsonPrimitive.content.length <= 32 })
            val family = json["runtimeFamily"]?.jsonPrimitive?.content?.let(RuntimeFamily::valueOf) ?: RuntimeFamily.FX
            return PhysicsContext((if (family == RuntimeFamily.FX) defaults else emptyMap()) + p.mapValues { it.value.jsonPrimitive.content }, json.getValue("extension").jsonPrimitive.boolean, family)
        }
    }
}

object StandardCollision {
    fun solid(tile: TileCode?) = tile is TileCode.Number && tile.value in 97..106
    fun empty(tile: TileCode?) = tile is TileCode.Number && (tile.value == 0 || tile.value == 46)
    // setChipValue: 49..51,55 are decoration; 57 is coin; A becomes empty.
    fun passable(tile: TileCode?) = tile is TileCode.Number && when (tile.value) { 0, 46, 49, 50, 51, 55, 57, 65 -> true; else -> false }
    fun reason(tile: TileCode?) = when (tile) {
        is TileCode.Custom -> "Custom part ${tile.id}: UNKNOWN"
        is TileCode.Number -> when (tile.value) {
            52 -> "水中"; 75, 76, 77 -> "動く床"; 91 -> "下から通れる床"; 60, 62 -> "坂"; 93 -> "はしご"; 122 -> "滑る床"
            in 66..90 -> "敵 / boss / ギミック"; else -> "未対応tile ${tile.value}"
        }
        else -> "解析範囲外"
    }
}

data class ObservedJump(val segment: JumpSegment, val launchMode: TraceLaunchMode, val context: PhysicsContext?,
    val revision: StageGeometryFingerprint?, val status: RevisionStatus, val grounds: IntArray, val times: LongArray,
    val eligible: Boolean, val exclusion: List<String>, val positionEvidence: EvidenceKind = EvidenceKind.OBSERVED,
    val boundaryEvidence: EvidenceKind = EvidenceKind.INFERRED, val inputEvidence: JumpInputEvidence? = null) {
    val fitEligible get() = eligible && inputEvidence?.fitEligible == true
}
data class ObservedJumpDataset(val jumps: List<ObservedJump>) {
    val eligible get() = jumps.count { it.eligible }
    val excluded get() = jumps.size - eligible
    val fitEligible get() = jumps.count { it.fitEligible }
}
object PhysicsLab {
    const val MODEL_VERSION = "standard-discrete-1"
    fun dataset(sessions: List<TraceSession>, current: List<StageGeometryFingerprint>, project: MasaoProject,
        check: () -> Unit = {}): ObservedJumpDataset = ObservedJumpDataset(sessions.flatMap { session ->
        check(); val status = GeometryRevision.status(session, current)
        TraceAnalysis.jumps(session).map { jump ->
            val range = jump.first..jump.last; val s = session.samples
            val reasons = buildList {
                if (!jump.complete) add("着地未観測")
                if (status != RevisionStatus.Current) add("${status.name} revision")
                if (session.physicsContext == null) add("PhysicsContext不明")
                addAll(session.physicsContext?.reasons.orEmpty())
                if (range.any { s.grounds[it] < 0 || s.stages[it] != jump.stage || s.runs[it] != s.runs[jump.first] }) add("ground / stage / run不明")
                if ((jump.first + 1..jump.last).any { s.times[it] - s.times[it - 1] > max(250, session.intervalMs * 5) } ||
                    session.events.any { it.type == TraceEventType.Gap && it.t in s.times[jump.first]..s.times[jump.last] }) add("Telemetry Gap")
                // MasaoJSS.getMode() returns 101..104 for normal stages; MainProgram.ml_mode is 100.
                // Preserve version-1 synthetic/legacy fixtures which used the internal mode.
                if (range.any { s.conditions[it] !in 100..199 ||
                    !(s.modes[it] == 101 + s.stages[it] || session.telemetryVersion == 1 && s.modes[it] == 100) }) add("特殊状態")
                if (status == RevisionStatus.Current) {
                    val layer = project.stages.getOrNull(jump.stage)?.layers?.first { it.kind == LayerKind.MAIN }
                    if (layer == null || range.any { i ->
                        val p = RuntimeCoordinateMapper.center(s.xs[i], s.ys[i]); val x = floor(p.x).toInt(); val y = floor(p.y).toInt()
                        (x - 1..x + 1).any { xx -> (y - 1..y + 1).any { yy ->
                            val tile = layer[Cell(xx, yy)]; tile != null && !StandardCollision.solid(tile) && !StandardCollision.passable(tile)
                        } }
                    }) add("付近に未対応の環境 / moving platform / 水中等")
                }
            }.distinct()
            ObservedJump(jump, session.launchMode, session.physicsContext, session.revisions.firstOrNull { it.stage == jump.stage },
                status, s.grounds.copyOfRange(jump.first, jump.last + 1), s.times.copyOfRange(jump.first, jump.last + 1), reasons.isEmpty(), reasons,
                inputEvidence = InputAwarePhysics.evidence(session, jump))
        }
    })
}

enum class JumpInput(val label: String, val speed: Int, val vertical: Int) {
    Standing("静止", 0, -150), FromRest("静止から方向入力", 15, -230), Walking("歩行速度から", 60, -260), Running("走行速度から", 120, -340)
}
data class JumpRequest(val launch: TracePoint, val input: JumpInput = JumpInput.Walking, val direction: Int = 1, val holdFrames: Int = 120) {
    init { require(direction in setOf(-1, 1) && holdFrames in 0..120 && launch.x.isFinite() && launch.y.isFinite()) }
}
data class PredictionFrame(val point: TracePoint, val frame: Int)
data class LandingEnvelope(val minimum: Float, val maximum: Float, val assumptions: String = "離陸位置 ±1 frame分の水平移動（推定）")
data class JumpPrediction(val frames: List<PredictionFrame>, val landing: TracePoint?, val maximumHeight: Float,
    val durationMs: Long, val confidence: PhysicsConfidence, val reasons: List<String>, val envelope: LandingEnvelope?,
    val request: JumpRequest, val modelVersion: String = PhysicsLab.MODEL_VERSION, val evidence: EvidenceKind = EvidenceKind.PREDICTED,
    val profile: PhysicsProfileId = PhysicsProfileId.StandardGround) {
    val complete get() = landing != null && confidence != PhysicsConfidence.Unsupported
}

/** Ground acceleration 15, air acceleration 10, gravity 25; velocities are tenths of px.
 * MainProgram.jMove integrates X before jump, clamps upward displacement to -320,
 * and truncates signed displacements toward zero (GlobalFunctions.rounddown).
 * Wall/ceiling/special collision responses are intentionally UNKNOWN, never simulated here.
 */
object StandardJumpModel {
    fun predict(stage: Stage, context: PhysicsContext, request: JumpRequest, check: () -> Unit = {}): JumpPrediction {
        val layer = stage.layers.first { it.kind == LayerKind.MAIN }
        val points = arrayListOf(PredictionFrame(request.launch, 0))
        fun result(landing: TracePoint?, reason: String? = null): JumpPrediction {
            val unknown = context.reasons + listOfNotNull(reason)
            val shift = request.input.speed / 10f / 32f
            return JumpPrediction(points.toList(), landing, request.launch.y - points.minOf { it.point.y },
                (points.size - 1).toLong() * context.frameMs, if (unknown.isNotEmpty()) PhysicsConfidence.Unsupported else ModelValidation.confidence(request.input),
                unknown.ifEmpty { listOf(ModelValidation.reason, "時間はgame_speedによる目安。RAF・処理時間で変化します") },
                landing?.let { LandingEnvelope(it.x - shift, it.x + shift) }, request)
        }
        if (!context.supported) return result(null)
        var x = request.launch.x * 32f; var y = request.launch.y * 32f
        val sourceY = round(request.launch.y + .5f).toInt()
        if (abs(request.launch.y + .5f - sourceY) > .04f || !StandardCollision.solid(layer[Cell(floor(request.launch.x).toInt(), sourceY)]))
            return result(null, "通常地面からの離陸を確認できません")
        var vx = request.input.speed * request.direction; var vy = request.input.vertical
        for (frame in 1..120) {
            check()
            if (frame > 1) {
                if (frame <= request.holdFrames && request.input != JumpInput.Standing) {
                    if (request.direction > 0 && vx < 60) vx = min(60, vx + 10)
                    if (request.direction < 0 && vx > -60) vx = max(-60, vx - 10)
                }
                vy = min(160, vy + 25)
            }
            val oldY = y; x += (vx / 10).toFloat(); y += (max(-320, vy) / 10).toFloat()
            val left = floor((x - 16 + .01f) / 32).toInt(); val right = floor((x + 16 - .01f) / 32).toInt()
            val top = floor((min(oldY, y) - 16 + .01f) / 32).toInt(); val bottom = floor((max(oldY, y) + 16 - .01f) / 32).toInt()
            if (left < 0 || right >= stage.width || top < 0 || bottom >= stage.height) {
                points += PredictionFrame(TracePoint(x / 32, y / 32), frame); return result(null, "解析範囲外 / stage境界")
            }
            var landingY: Int? = null
            for (yy in top..bottom) for (xx in left..right) {
                val tile = layer[Cell(xx, yy)]
                if (!StandardCollision.passable(tile) && !StandardCollision.solid(tile)) {
                    points += PredictionFrame(TracePoint(x / 32, y / 32), frame); return result(null, StandardCollision.reason(tile))
                }
                if (StandardCollision.solid(tile)) {
                    if (vy > 0 && oldY + 16 <= yy * 32 + .01f && y + 16 >= yy * 32) landingY = min(landingY ?: yy, yy)
                    else { points += PredictionFrame(TracePoint(x / 32, y / 32), frame); return result(null, "壁 / ceilingとの相互作用: UNKNOWN") }
                }
            }
            // A full player-width landing is required, unlike the engine's permissive centre-foot tests.
            val surface = landingY ?: if (vy > 0 && abs((y + 16) % 32) < .01f) ((y + 16) / 32).toInt().takeIf {
                (left..right).any { xx -> StandardCollision.solid(layer[Cell(xx, it)]) }
            } else null
            if (surface != null) {
                y = surface * 32f - 16
                points += PredictionFrame(TracePoint(x / 32, y / 32), frame)
                if ((left..right).any { !StandardCollision.solid(layer[Cell(it, surface)]) }) return result(null, "足場端の着地余裕不足: UNKNOWN")
                return result(points.last().point)
            }
            points += PredictionFrame(TracePoint(x / 32, y / 32), frame)
        }
        return result(null, "120 frame上限。経路はUNKNOWN")
    }
}

/** This evidence is replaced only after controlled tests against the original runtime. */
object ModelValidation {
    const val calibrationCount = 4
    const val validationCount = 41
    const val reason = "元Runtimeの独立検証41条件（Phase 6の静止8条件を含む）：着地X/Y・最大高さ・frame位置の最大誤差0 cell (0px)。通常地上の幾何はMedium、時間は目安。特殊環境はUNKNOWN。"
    private val counts = mapOf(JumpInput.Standing to 10, JumpInput.FromRest to 6, JumpInput.Walking to 13, JumpInput.Running to 12)
    fun confidence(input: JumpInput): PhysicsConfidence = if (counts.getValue(input) >= 5) PhysicsConfidence.Medium else PhysicsConfidence.Low
}

data class PredictionError(val landingXCells: Double, val landingYCells: Double, val heightCells: Double,
    val trajectoryCells: Double, val durationMs: Double)
object PredictionValidation {
    fun error(prediction: JumpPrediction, observed: List<PredictionFrame>, observedDurationMs: Long): PredictionError {
        require(prediction.landing != null && observed.size >= 2)
        val landing = observed.last().point
        val trajectory = observed.map { actual ->
            prediction.frames.firstOrNull { it.frame == actual.frame }?.point?.let { hypot((it.x - actual.point.x).toDouble(), (it.y - actual.point.y).toDouble()) }
                ?: Double.NaN
        }.filter { it.isFinite() }
        require(trajectory.isNotEmpty())
        return PredictionError(abs(prediction.landing.x - landing.x).toDouble(), abs(prediction.landing.y - landing.y).toDouble(),
            abs(prediction.maximumHeight - (observed.first().point.y - observed.minOf { it.point.y })).toDouble(),
            trajectory.average(), abs(prediction.durationMs - observedDurationMs).toDouble())
    }
    fun percentile(values: List<Double>, fraction: Double): Double {
        require(values.isNotEmpty() && fraction in 0.0..1.0)
        val sorted = values.sorted(); return sorted[ceil(fraction * (sorted.size - 1)).toInt()]
    }
}
