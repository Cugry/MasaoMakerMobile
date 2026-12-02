package jp.masaomaker.core

import kotlin.math.*

data class DangerArea(val stage: Int, val x: Int, val y: Int, val mode: TraceLaunchMode, val deaths: Int, val sessions: Int,
    val estimatedAttempts: Int, val entries: Int, val exits: Int, val dwellMs: Long, val retryCandidates: Int,
    val failedJumpCandidates: Int, val deathConcentration: Float, val inputBackedFailedJumpCandidates: Int = 0) {
    val estimatedRatio get() = if (estimatedAttempts == 0) null else deaths.toFloat() / estimatedAttempts
    val sufficient get() = estimatedAttempts >= 5 && sessions >= 2
    val confidence get() = if (sufficient) "観測数を併記した参考値" else "データ不足（5 attempts・2 sessions未満）"
    val center get() = TracePoint(x * DifficultyAnalysis.CHUNK + 8f, y * DifficultyAnalysis.CHUNK + 8f)
}
data class RevisionComparison(val hash: String?, val mode: TraceLaunchMode, val status: RevisionStatus, val sessions: Int,
    val deaths: Int, val estimatedExposure: Int, val dwellMs: Long, val recordedMs: Long, val jumps: Int,
    val difference: RevisionDifference?, val graphSummary: GraphSummary?) {
    val estimatedRate get() = if (estimatedExposure == 0) null else deaths.toFloat() / estimatedExposure
}
data class GraphSummary(val modelVersion: String, val nodes: Int, val reachable: Int, val minimumMargin: Float?, val region: AnalysisRegion, val origin: TracePoint)
object DifficultyAnalysis {
    const val CHUNK = 16
    private data class Key(val stage: Int, val x: Int, val y: Int, val mode: TraceLaunchMode)
    private class Counts {
        var deaths = 0; val sessions = HashSet<String>(); val attempts = HashSet<Pair<String, Int>>()
        var entries = 0; var exits = 0; var dwell = 0L; var retries = 0; var failed = 0; var inputFailed = 0
    }
    fun derive(sessions: List<TraceSession>, check: () -> Unit = {}): List<DangerArea> {
        val cells = LinkedHashMap<Key, Counts>()
        fun key(session: TraceSession, stage: Int, rawX: Float, rawY: Float): Key? {
            val p = RuntimeCoordinateMapper.center(rawX, rawY)
            if (p.x < 0 || p.y < 0 || p.x >= session.widths[stage] || p.y >= session.heights[stage]) return null
            return Key(stage, floor(p.x / CHUNK).toInt(), floor(p.y / CHUNK).toInt(), session.launchMode)
        }
        sessions.forEach { session ->
            check(); val s = session.samples; var previous: Key? = null; var previousRun = -1
            val lastEntry = HashMap<Key, Long>()
            for (i in 0 until s.size) {
                if (i % 1024 == 0) check()
                val k = key(session, s.stages[i], s.xs[i], s.ys[i]) ?: continue
                val c = cells.getOrPut(k) { Counts() }; c.sessions += session.id; c.attempts += session.id to s.runs[i]
                val gap = i == 0 || s.runs[i] != previousRun || s.stages[i] != s.stages[i - 1] || s.times[i] - s.times[i - 1] > max(250, session.intervalMs * 5)
                if (k != previous || gap) {
                    c.entries++
                    if (!gap) previous?.let { cells[it]?.exits = (cells[it]?.exits ?: 0) + 1 }
                    lastEntry[k]?.let { if (s.times[i] - it <= 30_000) c.retries++ }; lastEntry[k] = s.times[i]
                } else c.dwell += s.times[i] - s.times[i - 1]
                previous = k; previousRun = s.runs[i]
            }
            val jumps = TraceAnalysis.jumps(session)
            session.events.filter { it.type == TraceEventType.Death }.forEach { death ->
                val k = key(session, death.stage, death.rawX, death.rawY) ?: return@forEach
                val c = cells.getOrPut(k) { Counts() }; c.deaths++; c.sessions += session.id; c.attempts += session.id to death.run
                val point = RuntimeCoordinateMapper.center(death.rawX, death.rawY)
                if (jumps.any { j -> j.stage == death.stage && s.runs[j.last] == death.run && death.t - s.times[j.last] in 0..500 &&
                        hypot(point.x - j.end.x, point.y - j.end.y) <= 2 }) c.failed++
                if (session.replayCapability == ReplayCapability.FullInput && jumps.any { j -> j.stage == death.stage &&
                    s.runs[j.last] == death.run && death.t - s.times[j.last] in 0..500 && hypot(point.x - j.end.x, point.y - j.end.y) <= 2 &&
                    session.inputs!!.events.any { e -> e.control in setOf(RuntimeControl.Jump, RuntimeControl.JumpZ) && e.action == InputAction.Press &&
                        e.frame in s.frames[j.first]..s.frames[j.last] } }) c.inputFailed++
            }
        }
        val totals = cells.entries.groupBy { it.key.mode }.mapValues { it.value.sumOf { entry -> entry.value.deaths } }
        return cells.map { (k, c) -> DangerArea(k.stage, k.x, k.y, k.mode, c.deaths, c.sessions.size, c.attempts.size,
            c.entries, c.exits, c.dwell, c.retries, c.failed, c.deaths.toFloat() / max(1, totals[k.mode] ?: 0), c.inputFailed) }
            .sortedWith(compareByDescending<DangerArea> { it.deaths }.thenByDescending { it.retryCandidates })
    }
    fun compare(sessions: List<TraceSession>, current: List<StageGeometryFingerprint>, stage: Int,
        summaries: Map<String, GraphSummary> = emptyMap(), check: () -> Unit = {}): List<RevisionComparison> =
        sessions.groupBy { it.revisions.firstOrNull { r -> r.stage == stage }?.hash to it.launchMode }.map { (key, group) ->
            check(); val areas = derive(group, check).filter { it.stage == stage }
            val old = group.first().revisions.firstOrNull { it.stage == stage }; val now = current.firstOrNull { it.stage == stage }
            val reference = now?.hash?.let { summaries[it] }
            val summary = key.first?.let { summaries[it] }?.takeIf {
                reference != null && it.region == reference.region && it.origin == reference.origin && it.modelVersion == reference.modelVersion
            }
            val visits = HashSet<Pair<String, Int>>()
            group.forEach { session ->
                session.samples.stages.forEachIndexed { i, si -> if (si == stage) visits += session.id to session.samples.runs[i] }
                session.events.filter { it.stage == stage && it.type == TraceEventType.Death }.forEach { visits += session.id to it.run }
            }
            RevisionComparison(key.first, key.second, if (old == null || now == null) RevisionStatus.Unknown else if (old.hash == now.hash) RevisionStatus.Current else RevisionStatus.Historical,
                group.size, areas.sumOf { it.deaths }, visits.size, areas.sumOf { it.dwellMs },
                group.sumOf { it.samples.times.lastOrNull() ?: 0 }, group.sumOf { TraceAnalysis.jumps(it).count { j -> j.stage == stage } },
                if (old != null && now != null) GeometryRevision.difference(old, now) else null, summary)
        }
}
