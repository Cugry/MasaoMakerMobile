package jp.masaomaker.core

import java.util.UUID
import kotlin.math.floor

/** Analysis is deliberately absent from MasaoProject, EditorSession and public serializers. */
enum class TraceLaunchMode { NormalPlay, PlayFromHere }
enum class TraceEnd { Recording, Stopped, Restarted, Background, RuntimeError, Interrupted, Limit }
enum class TraceEventType { PlayStart, StageStart, StageChange, Death, Restart, Respawn, PlayStop, PlayFromHereStart, StageClear, GameClear, Gap, Limit }
enum class TraceFilter { All, Normal, PlayFromHere;
    fun accepts(mode: TraceLaunchMode) = this == All || (this == Normal && mode == TraceLaunchMode.NormalPlay) || (this == PlayFromHere && mode == TraceLaunchMode.PlayFromHere)
}
data class TracePoint(val x: Float, val y: Float)
object RuntimeCoordinateMapper {
    const val TILE = 32f
    const val LEFT = 32f
    const val TOP = 320f
    // Source: MasaoJSS getMyXReal/getMyYReal; MainProgram A placement; 32px player sprite.
    fun center(rawX: Float, rawY: Float): TracePoint {
        require(rawX.isFinite() && rawY.isFinite())
        return TracePoint((rawX - LEFT + 16f) / TILE, (rawY - TOP + 16f) / TILE)
    }
    fun rawTopLeft(point: TracePoint) = TracePoint(point.x * TILE + LEFT - 16f, point.y * TILE + TOP - 16f)
    fun bucket(point: TracePoint, width: Int, height: Int) = Cell(floor(point.x).toInt().coerceIn(0, width - 1), floor(point.y).toInt().coerceIn(0, height - 1))
}
object TraceLimits {
    const val INPUTS = 20_000
    const val SAMPLES = 40_000
    const val EVENTS = 4_096
    const val DURATION_MS = 600_000L
    const val SESSIONS_PER_PROJECT = 10
    const val FILE_BYTES = 4 * 1024 * 1024
    const val PROJECT_BYTES = 32L * 1024 * 1024
    const val GLOBAL_BYTES = 128L * 1024 * 1024
}
data class TraceSample(val t: Long, val stage: Int, val rawX: Float, val rawY: Float, val mode: Int, val condition: Int, val ground: Int, val run: Int,
    val frame: Int = -1, val runtimeTime: Int = -1, val lives: Int = -1, val abilities: Int = -1, val deathCount: Int = -1)
/** Columnar primitive storage, no retained object per sample. Arrays are copied at snapshot boundaries. */
class TraceSamples internal constructor(val times: LongArray, val stages: IntArray, val xs: FloatArray, val ys: FloatArray,
    val modes: IntArray, val conditions: IntArray, val grounds: IntArray, val runs: IntArray,
    val frames: IntArray = IntArray(times.size) { -1 }, val runtimeTimes: IntArray = IntArray(times.size) { -1 },
    val lives: IntArray = IntArray(times.size) { -1 }, val abilities: IntArray = IntArray(times.size) { -1 },
    val deathCounts: IntArray = IntArray(times.size) { -1 }) {
    val size get() = times.size
    init {
        require(size <= TraceLimits.SAMPLES && listOf(stages.size, xs.size, ys.size, modes.size, conditions.size, grounds.size, runs.size, frames.size, runtimeTimes.size, lives.size, abilities.size, deathCounts.size).all { it == size })
        require(times.indices.all { times[it] in 0..TraceLimits.DURATION_MS && (it == 0 || times[it] >= times[it - 1]) && stages[it] in 0..3 && xs[it].isFinite() && ys[it].isFinite() && grounds[it] in -1..1 && runs[it] >= 0 })
        require(frames.all { it in -1..1_000_000 } && runtimeTimes.all { it >= -1 } && lives.all { it >= -1 } && abilities.all { it in -1..255 } && deathCounts.all { it in -1..TraceLimits.EVENTS })
    }
    operator fun get(i: Int) = TraceSample(times[i], stages[i], xs[i], ys[i], modes[i], conditions[i], grounds[i], runs[i], frames[i], runtimeTimes[i], lives[i], abilities[i], deathCounts[i])
    fun point(i: Int) = RuntimeCoordinateMapper.center(xs[i], ys[i])
    companion object { fun empty() = TraceSamples(LongArray(0), IntArray(0), FloatArray(0), FloatArray(0), IntArray(0), IntArray(0), IntArray(0), IntArray(0)) }
}
data class TraceEvent(val t: Long, val type: TraceEventType, val stage: Int, val rawX: Float, val rawY: Float, val run: Int = 0, val detail: String = "") {
    init { require(t in 0..TraceLimits.DURATION_MS && stage in 0..3 && rawX.isFinite() && rawY.isFinite() && run >= 0 && detail.length <= 256) }
    val point get() = RuntimeCoordinateMapper.center(rawX, rawY)
}
data class TraceSession(val id: String = UUID.randomUUID().toString(), val projectId: String, val sourceModifiedAt: Long,
    val startedAt: Long, val endedAt: Long?, val launchMode: TraceLaunchMode, val stage: Int, val start: Cell?,
    val widths: IntArray, val heights: IntArray, val intervalMs: Int, val samples: TraceSamples = TraceSamples.empty(),
    val events: List<TraceEvent> = emptyList(), val end: TraceEnd = TraceEnd.Recording, val telemetryVersion: Int = 1,
    val runtimeInfo: String = "CanvasMasao v5.6.3 original", val revisions: List<StageGeometryFingerprint> = emptyList(),
    val physicsContext: PhysicsContext? = null, val inputs: InputTimeline? = null, val replayParent: ReplayParent? = null,
    val runtimeIdentity: String? = null, val executionContext: kotlinx.serialization.json.JsonObject? = null,
    val counterfactual: kotlinx.serialization.json.JsonObject? = null,
    val analysisOrigin: kotlinx.serialization.json.JsonObject? = null) {
    init {
        require(id.matches(Regex("[A-Za-z0-9-]{1,80}")) && projectId.matches(Regex("[A-Za-z0-9-]{1,80}")))
        require(stage in widths.indices && widths.size in 1..4 && widths.size == heights.size && widths.all { it in 1..4096 } && heights.all { it in 1..4096 })
        require(events.size <= TraceLimits.EVENTS && intervalMs in 16..200 && telemetryVersion in 1..2)
        require(replayParent?.sessionId != id)
        require(runtimeIdentity == null || runtimeIdentity.matches(Regex("[0-9a-f]{64}")))
        require(executionContext?.toString()?.toByteArray()?.size?.let { it <= 2048 } != false)
        require(counterfactual?.toString()?.toByteArray()?.size?.let { it <= 8192 } != false)
        require(analysisOrigin?.toString()?.toByteArray()?.size?.let { it <= 1024 } != false)
        require(revisions.size <= widths.size && revisions.map { it.stage }.distinct().size == revisions.size)
        require(revisions.all { it.stage in widths.indices && it.width == widths[it.stage] && it.height == heights[it.stage] })
        require(samples.stages.all { it in widths.indices } && events.all { it.stage in widths.indices })
        require(events.zipWithNext().all { (a, b) -> a.t <= b.t })
    }
    val durationMs get() = maxOf(samples.times.lastOrNull() ?: 0, events.lastOrNull()?.t ?: 0)
    val deaths get() = events.count { it.type == TraceEventType.Death }
    val replayCapability get() = when {
        inputs == null -> ReplayCapability.PositionOnly
        !inputs.complete || end in setOf(TraceEnd.Interrupted, TraceEnd.RuntimeError, TraceEnd.Limit, TraceEnd.Background) ||
            events.any { it.type == TraceEventType.Gap || it.type == TraceEventType.Limit } || samples.frames.any { it < 0 } -> ReplayCapability.Unsupported
        else -> ReplayCapability.FullInput
    }
}
class TraceBuilder(private val base: TraceSession) {
    private var capacity = 512; private var count = 0
    private var times = LongArray(capacity); private var stages = IntArray(capacity); private var xs = FloatArray(capacity); private var ys = FloatArray(capacity)
    private var modes = IntArray(capacity); private var conditions = IntArray(capacity); private var grounds = IntArray(capacity); private var runs = IntArray(capacity)
    private var frames = IntArray(capacity); private var runtimeTimes = IntArray(capacity); private var lives = IntArray(capacity); private var abilities = IntArray(capacity); private var deathCounts = IntArray(capacity)
    private val inputBuilder = if (base.inputs != null) InputTimelineBuilder() else null
    private val events = mutableListOf<TraceEvent>()
    var limited = false; private set
    val size get() = count
    @Synchronized fun add(sample: TraceSample): Boolean {
        if (count >= TraceLimits.SAMPLES || sample.t > TraceLimits.DURATION_MS) { limited = true; return false }
        require(sample.t >= 0 && (count == 0 || sample.t >= times[count - 1]) && sample.stage in base.widths.indices && sample.rawX.isFinite() && sample.rawY.isFinite() && sample.ground in -1..1 && sample.run >= 0)
        if (count == capacity) {
            capacity = minOf(capacity * 2, TraceLimits.SAMPLES)
            times = times.copyOf(capacity); stages = stages.copyOf(capacity); xs = xs.copyOf(capacity); ys = ys.copyOf(capacity)
            modes = modes.copyOf(capacity); conditions = conditions.copyOf(capacity); grounds = grounds.copyOf(capacity); runs = runs.copyOf(capacity)
            frames = frames.copyOf(capacity); runtimeTimes = runtimeTimes.copyOf(capacity); lives = lives.copyOf(capacity); abilities = abilities.copyOf(capacity); deathCounts = deathCounts.copyOf(capacity)
        }
        times[count] = sample.t; stages[count] = sample.stage; xs[count] = sample.rawX; ys[count] = sample.rawY
        modes[count] = sample.mode; conditions[count] = sample.condition; grounds[count] = sample.ground; runs[count] = sample.run
        frames[count] = sample.frame; runtimeTimes[count] = sample.runtimeTime; lives[count] = sample.lives; abilities[count] = sample.abilities; deathCounts[count] = sample.deathCount; count++; return true
    }
    @Synchronized fun input(t: Long, frame: Int, key: Int, action: InputAction, source: InputSource): Boolean = inputBuilder?.add(t, frame, key, action, source) ?: false
    @Synchronized fun incompleteInputs() { inputBuilder?.invalidate() }
    @Synchronized fun event(event: TraceEvent): Boolean {
        val closing = event.type in setOf(TraceEventType.PlayStop, TraceEventType.Restart, TraceEventType.Limit)
        if (events.size >= TraceLimits.EVENTS || (!closing && events.size >= TraceLimits.EVENTS - 2)) { limited = true; return false }
        require(event.stage in base.widths.indices); events += event; return true
    }
    @Synchronized fun snapshot(end: TraceEnd = TraceEnd.Recording, endedAt: Long? = null): TraceSession = base.copy(
        samples = TraceSamples(times.copyOf(count), stages.copyOf(count), xs.copyOf(count), ys.copyOf(count), modes.copyOf(count), conditions.copyOf(count), grounds.copyOf(count), runs.copyOf(count), frames.copyOf(count), runtimeTimes.copyOf(count), lives.copyOf(count), abilities.copyOf(count), deathCounts.copyOf(count)),
        events = events.sortedBy { it.t }, inputs = inputBuilder?.snapshot(), end = end, endedAt = endedAt)
}
