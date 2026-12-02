package jp.masaomaker.core

import kotlin.math.*

data class AnalysisRegion(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun contains(p: TracePoint) = p.x >= left && p.x < right && p.y >= top && p.y < bottom
    companion object {
        fun around(stage: Stage, point: TracePoint): AnalysisRegion {
            val left = (floor(point.x).toInt() - 64).coerceIn(0, max(0, stage.width - 128))
            val top = (floor(point.y).toInt() - 40).coerceIn(0, max(0, stage.height - 80))
            return AnalysisRegion(left, top, min(stage.width, left + 128), min(stage.height, top + 80))
        }
    }
}
data class Platform(val id: String, val stage: Int, val left: Int, val right: Int, val y: Int,
    val confidence: PhysicsConfidence = PhysicsConfidence.Medium, val type: String = "通常の固体 97..106") {
    fun contains(p: TracePoint) = p.x >= left + .5f && p.x <= right - .5f && abs(p.y - (y - .5f)) < .1f
    val center get() = TracePoint((left + right) / 2f, y - .5f)
}
enum class LandingMargin(val label: String) { Comfortable("余裕あり"), Tight("狭い"), VeryTight("非常に狭い") }
data class ReachabilityEdge(val source: String, val target: String, val direction: Int, val input: JumpInput,
    val marginCells: Float, val margin: LandingMargin, val confidence: PhysicsConfidence,
    val launch: TracePoint, val landing: TracePoint, val modelVersion: String = PhysicsLab.MODEL_VERSION)
data class ReachabilityGraph(val platforms: List<Platform>, val edges: List<ReachabilityEdge>, val reachable: Set<String>,
    val source: String?, val region: AnalysisRegion, val truncated: Boolean, val probes: Int, val unknownReasons: List<String>,
    val modelVersion: String = PhysicsLab.MODEL_VERSION, val origin: TracePoint = TracePoint(0f, 0f)) {
    val minimumMargin get() = edges.filter { it.source in reachable }.minOfOrNull { it.marginCells }
}
object Reachability {
    const val NODE_LIMIT = 512
    const val PROBE_LIMIT = 12_000
    const val NO_ROUTE = "現在の標準移動モデルでは到達経路を確認できません"
    fun start(stage: Stage): TracePoint? {
        val layer = stage.layers.first { it.kind == LayerKind.MAIN }
        layer.rows.forEachIndexed { y, row -> row.forEachIndexed { x, code -> if (code == TileCode.Number(65)) return TracePoint(x + .5f, y + .5f) } }
        return null
    }
    fun extract(stage: Stage, index: Int, region: AnalysisRegion, check: () -> Unit = {}): Pair<List<Platform>, Boolean> {
        val layer = stage.layers.first { it.kind == LayerKind.MAIN }; val result = ArrayList<Platform>()
        for (y in max(1, region.top)..min(stage.height - 1, region.bottom - 1)) {
            check(); var begin = -1
            for (x in region.left..region.right) {
                val surface = x < region.right && StandardCollision.solid(layer[Cell(x, y)]) && StandardCollision.passable(layer[Cell(x, y - 1)])
                if (surface && begin < 0) begin = x
                if (!surface && begin >= 0) {
                    result += Platform("$index:$y:$begin:$x", index, begin, x, y); begin = -1
                    if (result.size >= NODE_LIMIT) return result to true
                }
            }
        }
        return result to false
    }
    fun build(stage: Stage, index: Int, context: PhysicsContext, launch: TracePoint, check: () -> Unit = {}): ReachabilityGraph {
        val region = AnalysisRegion.around(stage, launch); val (platforms, capped) = extract(stage, index, region, check)
        val source = platforms.firstOrNull { it.contains(launch) }?.id
        if (!context.supported || ModelValidation.validationCount == 0) return ReachabilityGraph(platforms, emptyList(), emptySet(), source,
            region, capped, 0, context.reasons.ifEmpty { listOf("実Runtimeの検証データ不足。ReachabilityはUNKNOWN") }, origin = launch)
        // Spatial lookup of the landing row. Launches are spaced by four cells,
        // rather than comparing every pair of platforms.
        val buckets = HashMap<Pair<Int, Int>, MutableList<Platform>>()
        platforms.forEach { p -> for (bucket in p.left / 8..(p.right - 1) / 8) buckets.getOrPut(p.y to bucket) { ArrayList() }.add(p) }
        val edges = LinkedHashMap<Pair<String, String>, ReachabilityEdge>(); val unknown = linkedSetOf<String>(); var probes = 0
        nodes@ for (p in platforms) {
            check()
            for (direction in listOf(-1, 1)) for (input in listOf(JumpInput.FromRest, JumpInput.Walking, JumpInput.Running)) {
                val approach = when (input) { JumpInput.Running -> 2f; JumpInput.Walking -> .5f; else -> 0f }
                if (p.right - p.left < 1 + approach) continue
                val end = if (direction > 0) p.right - .5f else p.left + .5f
                val middle = (p.left + p.right) / 2f
                val launches = buildList {
                    add(end); add(middle)
                    if (p.id == source) add(launch.x)
                    if (p.right - p.left > 4) for (xx in p.left until p.right step 4) add(xx + .5f)
                }.distinct()
                for (x in launches) {
                    if (x - direction * approach !in p.left + .5f..p.right - .5f) continue
                    if (++probes > PROBE_LIMIT) break@nodes
                    val request = JumpRequest(TracePoint(x, p.y - .5f), input, direction)
                    val prediction = StandardJumpModel.predict(stage, context, request, check)
                    if (!prediction.complete) { unknown.addAll(prediction.reasons); continue }
                    val landing = prediction.landing!!; if (!region.contains(landing)) continue
                    val target = buckets[round(landing.y + .5f).toInt() to floor(landing.x / 8).toInt()]?.firstOrNull { it.contains(landing) } ?: continue
                    if (target.id == p.id) continue
                    val shift = input.speed / 320f
                    val variants = listOf(-shift, shift).distinct().map { offset ->
                        StandardJumpModel.predict(stage, context, request.copy(launch = TracePoint(x + offset, p.y - .5f)), check)
                    }
                    if (variants.any { !it.complete || !target.contains(it.landing!!) }) { unknown += "入力Timingの幅で着地 / 経路を確認できない候補"; continue }
                    val envelope = LandingEnvelope(min(landing.x, variants.minOf { it.landing!!.x }), max(landing.x, variants.maxOf { it.landing!!.x }))
                    val margin = min(envelope.minimum - (target.left + .5f), target.right - .5f - envelope.maximum)
                    if (margin < 0f) { unknown += "Landing Envelopeが足場端へ達する候補"; continue }
                    val grade = if (margin >= .75f) LandingMargin.Comfortable else if (margin >= .25f) LandingMargin.Tight else LandingMargin.VeryTight
                    val edge = ReachabilityEdge(p.id, target.id, direction, input, margin, grade, prediction.confidence, request.launch, landing)
                    val key = p.id to target.id; if (margin > (edges[key]?.marginCells ?: -1f)) edges[key] = edge
                }
            }
        }
        val outgoing = edges.values.groupBy { it.source }; val visited = linkedSetOf<String>(); val queue = ArrayDeque<String>()
        source?.let { queue.add(it); visited.add(it) }
        while (queue.isNotEmpty()) { check(); outgoing[queue.removeFirst()].orEmpty().forEach { if (visited.add(it.target)) queue.add(it.target) } }
        return ReachabilityGraph(platforms, edges.values.toList(), visited, source, region, capped || probes > PROBE_LIMIT,
            min(probes, PROBE_LIMIT), unknown.take(12), origin = launch)
    }
}

data class PhysicsResult(val fingerprint: String, val context: PhysicsContext, val dataset: ObservedJumpDataset,
    val prediction: JumpPrediction?, val graph: ReachabilityGraph?, val unsupportedTiles: List<String>, val elapsedMs: Long,
    val runtimeEdges: Map<String, RuntimeEdgeEvidence> = emptyMap())

/** Bounded editor-memory cache. No runtime export or project serialization references this class. */
class PhysicsCache(private val capacity: Int = 4) {
    private val entries = LinkedHashMap<String, PhysicsResult>(capacity, .75f, true)
    init { require(capacity in 1..4) }
    @Synchronized fun get(key: String) = entries[key]
    @Synchronized fun put(key: String, result: PhysicsResult) { entries[key] = result; while (entries.size > capacity) entries.remove(entries.keys.first()) }
    @Synchronized fun clear() = entries.clear()
    @Synchronized fun size() = entries.size
}
