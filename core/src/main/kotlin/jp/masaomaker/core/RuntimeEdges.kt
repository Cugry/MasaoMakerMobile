package jp.masaomaker.core

import kotlin.math.abs

enum class EdgeEvidence { Predicted, Validated, Rejected, Unknown }
data class RuntimeEdgeKey(val projectId: String, val geometry: String, val context: String, val modelVersion: String,
    val profileVersion: String, val stage: Int, val source: String, val target: String, val launch: TracePoint,
    val direction: Int, val input: JumpInput)
data class RuntimeEdgeEvidence(val key: RuntimeEdgeKey, val status: EdgeEvidence, val sessionId: String,
    val actualLanding: TracePoint, val inputSignature: String)

/** Fixed budget; a validated label covers this exact launch/input and geometry, not all routes. */
class RuntimeEdgeCache(private val capacity: Int = 128) {
    init { require(capacity in 1..512) }
    private val entries = linkedMapOf<RuntimeEdgeKey, RuntimeEdgeEvidence>()
    @Synchronized fun put(evidence: RuntimeEdgeEvidence) {
        require(evidence.key.geometry.matches(Regex("[0-9a-f]{64}")) && evidence.key.context.matches(Regex("[0-9a-f]{64}")))
        entries.remove(evidence.key); entries[evidence.key] = evidence
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }
    @Synchronized fun get(key: RuntimeEdgeKey) = entries[key]
    @Synchronized fun clear() = entries.clear()
    @Synchronized fun size() = entries.size
    fun key(projectId: String, geometry: String, context: PhysicsContext, stage: Int, edge: ReachabilityEdge) =
        RuntimeEdgeKey(projectId, geometry, context.hash, edge.modelVersion, PhysicsProfiles.get(PhysicsProfileId.StandardGround).version,
            stage, edge.source, edge.target, edge.launch, edge.direction, edge.input)
    fun observe(project: MasaoProject, geometry: StageGeometryFingerprint, context: PhysicsContext,
        graph: ReachabilityGraph, dataset: ObservedJumpDataset, sessions: List<TraceSession>, check: () -> Unit = {}): Map<String, RuntimeEdgeEvidence> {
        val byId = sessions.associateBy { it.id }
        for (observed in dataset.jumps.filter { it.fitEligible && it.segment.stage == geometry.stage }) {
            check(); val jump = observed.segment; val session = byId[jump.sessionId] ?: continue
            val s = session.samples; val frame = s.frames[jump.first]
            val prior = (jump.first - 1 downTo 0).firstOrNull { s.runs[it] == s.runs[jump.first] && s.grounds[it] == 1 && s.frames[it] < frame } ?: continue
            val deltaFrame = frame - s.frames[prior]; if (deltaFrame !in 1..10) continue
            val speed = abs(s.xs[jump.first] - s.xs[prior]) / deltaFrame
            val held = session.inputs!!.events.takeWhile { it.frame <= frame }.fold(mutableSetOf<Int>()) { set, event ->
                if (event.action == InputAction.Press) set.add(event.keyCode) else set.remove(event.keyCode); set }
            val direction = when { held.any { RuntimeControl.fromKey(it) == RuntimeControl.Right } -> 1
                held.any { RuntimeControl.fromKey(it) == RuntimeControl.Left } -> -1; else -> 0 }
            val input = when { speed < .01f && direction != 0 -> JumpInput.FromRest; speed < .01f -> JumpInput.Standing
                abs(speed - 6f) < .01f -> JumpInput.Walking; abs(speed - 12f) < .01f -> JumpInput.Running; else -> continue }
            if (session.inputs.events.any { it.frame in frame until s.frames[jump.last] && it.action == InputAction.Release && RuntimeControl.fromKey(it.keyCode) in setOf(RuntimeControl.Left, RuntimeControl.Right) }) continue
            val edge = graph.edges.firstOrNull { it.input == input && it.direction == direction &&
                abs(it.launch.x - jump.start.x) < .001f && abs(it.launch.y - jump.start.y) < .001f && graph.platforms.any { p -> p.id == it.target && p.contains(jump.end) } } ?: continue
            val key = key(project.id, geometry.hash, context, geometry.stage, edge)
            val signature = GeometryRevision.hashText(session.inputs.events.joinToString(";") { "${it.frame},${it.keyCode},${it.action.ordinal}" })
            put(RuntimeEdgeEvidence(key, EdgeEvidence.Validated, session.id, jump.end, signature))
        }
        return graph.edges.mapNotNull { edge -> get(key(project.id, geometry.hash, context, geometry.stage, edge))?.let { "${edge.source}->${edge.target}" to it } }.toMap()
    }
}
