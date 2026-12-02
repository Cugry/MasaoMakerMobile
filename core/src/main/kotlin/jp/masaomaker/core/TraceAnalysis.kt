package jp.masaomaker.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.floor

data class TraceStroke(val sessionId: String, val stage: Int, val points: FloatArray, val style: Int,
    val left: Float, val top: Float, val right: Float, val bottom: Float)
data class DeathMarker(val sessionId: String, val eventIndex: Int, val event: TraceEvent, val cell: Cell)
data class HeatCell(val x: Int, val y: Int, val count: Int)
data class JumpSegment(val sessionId: String, val stage: Int, val first: Int, val last: Int, val points: FloatArray,
    val start: TracePoint, val end: TracePoint, val durationMs: Long, val distance: Float, val verticalDifference: Float,
    val maximumHeight: Float, val complete: Boolean, val detection: String = "INFERRED — ground transition + upward recorded motion")
data class AnalysisStage(val strokes: List<TraceStroke>, val deaths: List<DeathMarker>, val heatChunks: Map<Long, List<HeatCell>>,
    val jumps: List<JumpSegment>, val starts: List<Pair<TraceLaunchMode, TracePoint>>, val maximumDeaths: Int,
    val deathChunks: Map<Long, List<DeathMarker>> = emptyMap())
data class AnalysisOverlay(val stages: Map<Int, AnalysisStage>, val sessionIds: Set<String>, val sampleCount: Int) {
    companion object { val EMPTY = AnalysisOverlay(emptyMap(), emptySet(), 0) }
}
object TraceAnalysis {
    fun chunkKey(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)
    /** Merge disconnected local segments by session/style and 32-cell spatial bucket.
     * NaN pairs are pen-up separators in this derived cache only, never in recorded samples. */
    private fun spatial(strokes: List<TraceStroke>): List<TraceStroke> {
        data class Key(val session: String, val style: Int, val chunk: Long)
        data class Segment(val ax: Int, val ay: Int, val bx: Int, val by: Int)
        val buckets = linkedMapOf<Key, MutableList<Float>>()
        val seen = mutableMapOf<String, MutableSet<Segment>>()
        strokes.forEach { s ->
            for (i in 2 until s.points.size step 2) {
                val x0=s.points[i-2];val y0=s.points[i-1];val x1=s.points[i];val y1=s.points[i+1]
                // Repeated traversal of exactly the same geometry needs only one opaque display stroke.
                // This never changes samples, run/event counts or Jump statistics.
                val segment = if(x0<x1||(x0==x1&&y0<=y1)) Segment(x0.toBits(),y0.toBits(),x1.toBits(),y1.toBits()) else Segment(x1.toBits(),y1.toBits(),x0.toBits(),y0.toBits())
                if(!seen.getOrPut(s.sessionId){hashSetOf()}.add(segment))continue
                val length=hypot(x1-x0,y1-y0)
                // A huge discontinuity is an observed gap, not an inferred route through the world.
                if (length > 64f) continue
                val pieces=maxOf(1, kotlin.math.ceil(length/16f).toInt())
                for (part in 0 until pieces) {
                    val a=part.toFloat()/pieces;val b=(part+1f)/pieces
                    val ax=x0+(x1-x0)*a;val ay=y0+(y1-y0)*a;val bx=x0+(x1-x0)*b;val by=y0+(y1-y0)*b
                    val key=Key(s.sessionId,s.style,chunkKey(floor((ax+bx)/64f).toInt(),floor((ay+by)/64f).toInt()))
                    val points=buckets.getOrPut(key){mutableListOf()}
                    if(points.isNotEmpty()){points+=Float.NaN;points+=Float.NaN}
                    points+=ax;points+=ay;points+=bx;points+=by
                }
            }
        }
        return buckets.map { (key, points) ->
            var l=Float.MAX_VALUE;var t=Float.MAX_VALUE;var r=-Float.MAX_VALUE;var b=-Float.MAX_VALUE
            for(i in points.indices step 2) if(points[i].isFinite()){l=minOf(l,points[i]);r=maxOf(r,points[i]);t=minOf(t,points[i+1]);b=maxOf(b,points[i+1])}
            TraceStroke(key.session,strokes.first().stage,points.toFloatArray(),key.style,l,t,r,b)
        }
    }
    fun jumps(session: TraceSession): List<JumpSegment> {
        val s = session.samples; val output = mutableListOf<JumpSegment>(); var first = -1
        fun finish(last: Int, complete: Boolean) {
            if (first < 0 || last <= first) { first = -1; return }
            val start = s.point(first); val end = s.point(last); var high = start.y
            val points = FloatArray((last - first + 1) * 2)
            for (i in first..last) { val p = s.point(i); high = minOf(high, p.y); points[(i - first) * 2] = p.x; points[(i - first) * 2 + 1] = p.y }
            output += JumpSegment(session.id, s.stages[first], first, last, points, start, end, s.times[last] - s.times[first], end.x - start.x, end.y - start.y, start.y - high, complete)
            first = -1
        }
        for (i in 1 until s.size) {
            if (s.stages[i] != s.stages[i - 1] || s.runs[i] != s.runs[i - 1] || s.grounds[i] == -1) { finish(i - 1, false); continue }
            if (first < 0 && s.grounds[i - 1] == 1 && s.grounds[i] == 0 && s.ys[i] < s.ys[i - 1]) first = i - 1
            if (first >= 0 && s.grounds[i] == 1) finish(i, true)
        }
        finish(s.size - 1, false); return output
    }
    /** Derived, disposable cache. Runs/stages are split before radial and bounded display reduction. */
    fun derive(sessions: List<TraceSession>, filter: TraceFilter = TraceFilter.All, selected: Set<String>? = null): AnalysisOverlay {
        val chosen = sessions.filter { filter.accepts(it.launchMode) && (selected == null || it.id in selected) }
        val strokes = mutableMapOf<Int, MutableList<TraceStroke>>(); val deaths = mutableMapOf<Int, MutableList<DeathMarker>>()
        val heat = mutableMapOf<Int, MutableMap<Long, Int>>(); val jump = mutableMapOf<Int, MutableList<JumpSegment>>()
        val starts = mutableMapOf<Int, MutableList<Pair<TraceLaunchMode, TracePoint>>>()
        chosen.forEachIndexed { style, session ->
            val s = session.samples; val stride = maxOf(1, (s.size + 7999) / 8000)
            var points = mutableListOf<Float>(); var currentStage = -1; var run = -1; var previous: TracePoint? = null
            fun flush() {
                if (points.size >= 4) {
                    val array = points.toFloatArray(); var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
                    for (i in array.indices step 2) { l = minOf(l, array[i]); r = maxOf(r, array[i]); t = minOf(t, array[i + 1]); b = maxOf(b, array[i + 1]) }
                    strokes.getOrPut(currentStage) { mutableListOf() } += TraceStroke(session.id, currentStage, array, style, l, t, r, b)
                }
                points = mutableListOf(); previous = null
            }
            for (i in 0 until s.size) {
                if (s.stages[i] != currentStage || s.runs[i] != run) { flush(); currentStage = s.stages[i]; run = s.runs[i] }
                val p = s.point(i)
                val endpoint = i == s.size - 1 || s.stages[i + 1] != currentStage || s.runs[i + 1] != run
                if (endpoint || previous == null || (i % stride == 0 && hypot(p.x - previous!!.x, p.y - previous!!.y) >= .08f)) {
                    points += p.x; points += p.y; previous = p
                    if (points.size >= 512) { flush(); points += p.x; points += p.y; previous = p }
                }
            }
            flush()
            session.events.forEachIndexed { index, event -> if (event.type == TraceEventType.Death) {
                val cell = RuntimeCoordinateMapper.bucket(event.point, session.widths[event.stage], session.heights[event.stage])
                deaths.getOrPut(event.stage) { mutableListOf() } += DeathMarker(session.id, index, event, cell)
                val key = chunkKey(cell.x, cell.y); val counts = heat.getOrPut(event.stage) { mutableMapOf() }; counts[key] = (counts[key] ?: 0) + 1
            } }
            jumps(session).forEach { jump.getOrPut(it.stage) { mutableListOf() } += it }
            val first = (0 until s.size).firstOrNull { s.stages[it] == session.stage }
            if (first != null) starts.getOrPut(session.stage) { mutableListOf() } += session.launchMode to s.point(first)
        }
        val stageKeys = strokes.keys + deaths.keys + jump.keys + starts.keys
        return AnalysisOverlay(stageKeys.associateWith { stage ->
            val cells = heat[stage].orEmpty().map { (key, count) -> HeatCell((key shr 32).toInt(), key.toInt(), count) }
            val markers = deaths[stage].orEmpty()
            // One visible X per occupied cell at the latest exact observed pixel position; all deaths remain in the list.
            val visibleMarkers = markers.groupBy { it.cell }.values.map { it.last() }
            AnalysisStage(spatial(strokes[stage].orEmpty()), markers, cells.groupBy { chunkKey(it.x / 32, it.y / 32) }, jump[stage].orEmpty(), starts[stage].orEmpty(), cells.maxOfOrNull { it.count } ?: 0,
                visibleMarkers.groupBy { chunkKey(it.cell.x / 32, it.cell.y / 32) })
        }, chosen.map { it.id }.toSet(), chosen.sumOf { it.samples.size })
    }
}
