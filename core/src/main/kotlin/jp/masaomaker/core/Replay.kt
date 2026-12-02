package jp.masaomaker.core

import kotlin.math.hypot

/** Editor-only control transitions. Keep Z/Space separate: GameKey has different counters. */
enum class RuntimeControl { Left, Right, Up, Down, Jump, JumpZ, Fire, Auxiliary, Start, Other;
    companion object {
        fun fromKey(key: Int) = when (key) {
            37, 100 -> Left; 39, 102 -> Right; 38, 104 -> Up; 40, 98 -> Down
            32 -> Jump; 90 -> JumpZ; 88 -> Fire; 67 -> Auxiliary; 83 -> Start; else -> Other
        }
    }
}
enum class InputAction { Press, Release }
enum class InputSource { Touch, Keyboard, Synthetic, Replay }
enum class ReplayCapability { FullInput, PositionOnly, Unsupported }
data class InputEvent(val t: Long, val control: RuntimeControl, val action: InputAction,
    val source: InputSource, val sequence: Int, val frame: Int, val keyCode: Int) {
    init {
        require(t in 0..TraceLimits.DURATION_MS && sequence in 0 until TraceLimits.INPUTS && frame in 0..1_000_000)
        require(keyCode in 0..255 && control == RuntimeControl.fromKey(keyCode))
    }
}
class InputTimeline(val events: List<InputEvent> = emptyList(), val complete: Boolean = true) {
    init {
        require(events.size <= TraceLimits.INPUTS)
        require(events.withIndex().all { (i, e) -> e.sequence == i })
        require(events.zipWithNext().all { (a, b) -> a.t <= b.t && a.frame <= b.frame })
        val held = hashSetOf<Int>()
        events.forEach { require(if (it.action == InputAction.Press) held.add(it.keyCode) else held.remove(it.keyCode)) { "入力は状態遷移である必要があります" } }
    }
    fun heldAt(t: Long): Set<Int> = buildSet {
        events.takeWhile { it.t <= t }.forEach { if (it.action == InputAction.Press) add(it.keyCode) else remove(it.keyCode) }
    }
}
/** A transition builder compresses duplicates while preserving same-time arrival order. */
class InputTimelineBuilder {
    private val held = hashSetOf<Int>()
    private val events = arrayListOf<InputEvent>()
    var complete = true; private set
    fun add(t: Long, frame: Int, keyCode: Int, action: InputAction, source: InputSource): Boolean {
        require(keyCode in 0..255 && t >= (events.lastOrNull()?.t ?: 0) && frame >= (events.lastOrNull()?.frame ?: 0))
        if ((keyCode in held) == (action == InputAction.Press)) return true
        if (events.size == TraceLimits.INPUTS || t > TraceLimits.DURATION_MS) { complete = false; return false }
        events += InputEvent(t, RuntimeControl.fromKey(keyCode), action, source, events.size, frame, keyCode)
        if (action == InputAction.Press) held.add(keyCode) else held.remove(keyCode)
        return true
    }
    fun invalidate() { complete = false }
    fun snapshot() = InputTimeline(events.toList(), complete)
}
data class ReplayParent(val sessionId: String, val timestamp: Long, val frame: Int) {
    init { require(sessionId.matches(Regex("[A-Za-z0-9-]{1,80}")) && timestamp in 0..TraceLimits.DURATION_MS && frame in 0..1_000_000) }
}
data class ReplayTarget(val requestedMs: Long, val sampleIndex: Int, val timestamp: Long, val frame: Int) {
    companion object {
        fun select(session: TraceSession, requestedMs: Long): ReplayTarget {
            require(session.replayCapability == ReplayCapability.FullInput && session.samples.size > 0)
            require(requestedMs in 0..session.durationMs)
            // Seek uses the last actually observed frame at/before the requested time.
            val index = session.samples.times.binarySearch(requestedMs).let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
            return ReplayTarget(requestedMs, index, session.samples.times[index], session.samples.frames[index])
        }
    }
}
enum class FidelityResult { Exact, Close, Diverged, Unknown }
data class ReplayFidelity(val result: FidelityResult, val timestamp: Long, val expected: TraceSample,
    val actual: TraceSample, val errorCells: Float, val reasons: List<String>, val lastInput: InputEvent?)
object ReplayComparison {
    const val POSITION_TOLERANCE = .25f
    fun compare(expected: TraceSample, actual: TraceSample, lastInput: InputEvent? = null): ReplayFidelity {
        val distance = hypot(expected.rawX - actual.rawX, expected.rawY - actual.rawY) / 32f
        val reasons = buildList {
            if (expected.stage != actual.stage) add("stage")
            if (expected.mode != actual.mode) add("mode")
            if (expected.condition != actual.condition) add("condition")
            if (expected.ground != actual.ground) add("ground")
            if (expected.runtimeTime >= 0 && actual.runtimeTime >= 0 && expected.runtimeTime != actual.runtimeTime) add("runtime time")
            if (expected.lives >= 0 && actual.lives >= 0 && expected.lives != actual.lives) add("life boundary")
            if (expected.abilities >= 0 && actual.abilities >= 0 && expected.abilities != actual.abilities) add("known abilities")
            if (expected.deathCount >= 0 && actual.deathCount >= 0 && expected.deathCount != actual.deathCount) add("death count")
            if (distance > POSITION_TOLERANCE) add("position")
        }
        val missing = listOf(expected.frame, actual.frame, expected.runtimeTime, actual.runtimeTime,
            expected.lives, actual.lives, expected.abilities, actual.abilities, expected.deathCount, actual.deathCount).any { it < 0 }
        val result = when { reasons.isNotEmpty() -> FidelityResult.Diverged; missing -> FidelityResult.Unknown
            distance < .0001f -> FidelityResult.Exact; else -> FidelityResult.Close }
        return ReplayFidelity(result, expected.t, expected, actual, distance, reasons, lastInput)
    }
}

data class ResolvedReplay(val session: TraceSession, val originMs: Long)
/** Resolve explicit parent prefixes; missing/pruned ancestry is never replaced by a teleport. */
object ReplayLineage {
    fun resolve(session: TraceSession, sessions: List<TraceSession>): ResolvedReplay {
        val byId = sessions.associateBy { it.id }
        val visiting = hashSetOf<String>()
        fun walk(child: TraceSession): ResolvedReplay {
            require(visiting.add(child.id)) { "Replay親記録が循環しています" }
            require(visiting.size <= TraceLimits.SESSIONS_PER_PROJECT && child.replayCapability == ReplayCapability.FullInput)
            val parent = child.replayParent ?: return ResolvedReplay(child, 0)
            val source = byId[parent.sessionId] ?: error("Replay親記録がありません（削除・保存上限）")
            require(source.projectId == child.projectId)
            require(source.widths.contentEquals(child.widths) && source.heights.contentEquals(child.heights) &&
                source.revisions.map { it.hash } == child.revisions.map { it.hash } && source.runtimeIdentity == child.runtimeIdentity) {
                "Exact Replayの親と子で地形・実行設定が異なります"
            }
            val parentAssets = source.executionContext?.get("assetsHash")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            val childAssets = child.executionContext?.get("assetsHash")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            require(parentAssets == null || childAssets == null || parentAssets == childAssets) { "Exact Replayの親と子で素材が異なります" }
            val resolved = walk(source); val prefix = resolved.session
            val cut = ReplayTarget.select(prefix, resolved.originMs + parent.timestamp)
            require(cut.frame == parent.frame + (if (source.replayParent == null) 0 else prefix.samples.frames[prefix.samples.times.indexOfFirst { it >= resolved.originMs }]))
            val origin = cut.timestamp
            require(origin + child.durationMs <= TraceLimits.DURATION_MS) { "Replay全体が10分を超えています" }
            val builder = TraceBuilder(child.copy(stage = prefix.stage, launchMode = prefix.launchMode, start = prefix.start,
                samples = TraceSamples.empty(), events = emptyList(), inputs = InputTimeline(), replayParent = null))
            for (i in 0..cut.sampleIndex) builder.add(prefix.samples[i])
            val boundary = prefix.samples[cut.sampleIndex]
            for (i in 0 until child.samples.size) builder.add(child.samples[i].let { it.copy(t = origin + it.t,
                frame = cut.frame + it.frame, run = boundary.run + it.run - 1, deathCount = boundary.deathCount + it.deathCount) })
            prefix.events.filter { it.t <= origin }.forEach(builder::event)
            child.events.forEach { builder.event(it.copy(t = origin + it.t, run = boundary.run + it.run - 1)) }
            val kept = prefix.inputs!!.events.filter { it.frame < cut.frame }
            kept.forEach { require(builder.input(it.t, it.frame, it.keyCode, it.action, it.source)) }
            val held = hashSetOf<Int>()
            kept.forEach { if (it.action == InputAction.Press) held.add(it.keyCode) else held.remove(it.keyCode) }
            held.sorted().forEach { require(builder.input(origin, cut.frame, it, InputAction.Release, InputSource.Synthetic)) }
            child.inputs!!.events.forEach { require(builder.input(origin + it.t, cut.frame + it.frame, it.keyCode, it.action, it.source)) }
            return ResolvedReplay(builder.snapshot(child.end, child.endedAt), origin)
        }
        return walk(session)
    }
}
