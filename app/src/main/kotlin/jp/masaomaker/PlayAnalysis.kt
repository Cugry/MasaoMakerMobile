package jp.masaomaker

import android.os.SystemClock
import jp.masaomaker.core.*
import kotlinx.serialization.json.*

data class AnalysisState(val sessions: List<TraceSession> = emptyList(), val overlay: AnalysisOverlay = AnalysisOverlay.EMPTY,
    val bytes: Long = 0, val errors: List<String> = emptyList(), val filter: TraceFilter = TraceFilter.All,
    val selection: String = "Latest", val paths: Boolean = false, val deaths: Boolean = false, val heat: Boolean = false,
    val jumps: Boolean = false, val inspectMode: Boolean = false, val detail: String? = null, val selectedJump: JumpSegment? = null,
    val panel: Boolean = false, val automatic: Boolean = true, val deriving: Boolean = false,
    val revisions: List<StageGeometryFingerprint> = emptyList(), val statuses: Map<String, RevisionStatus> = emptyMap(),
    val revisionFilter: RevisionFilter = RevisionFilter.Included, val lab: Boolean = false, val predicted: Boolean = false,
    val reachability: Boolean = false, val danger: Boolean = false, val request: JumpRequest? = null,
    val physics: PhysicsResult? = null, val dangerAreas: List<DangerArea> = emptyList(), val comparisons: List<RevisionComparison> = emptyList(),
    val counterfactual: CounterfactualOverlay? = null, val comparisonPaths: Boolean = true,
    val replayTargets: Map<String, Long> = emptyMap()) {
    val visible get() = paths || deaths || heat || jumps || predicted || reachability || danger || comparisonPaths && counterfactual != null
    val physicsEnabled get() = lab || predicted || reachability
}
data class CounterfactualOverlay(val source: TraceSession?, val actual: TraceSession, val result: CounterfactualResult)

/** One bounded primitive builder survives Activity recreation; only wrapper batches enter it. */
internal class PlayRecorder(val base: TraceSession) {
    private val builder = TraceBuilder(base)
    private val born = SystemClock.elapsedRealtime()
    private var stream = ""; private var offset = 0L; private var generation = -1
    private var pfhEmitted = false
    private var wrapperTime = 0L
    private var lastDrain = born
    private var inputSequence = 0
    var latest = TraceSample(0, base.stage, 32f, 320f, 0, 0, -1, 0); private set
    var halted = false; private set
    val size get() = builder.size
    fun attach(id: String) {
        if (stream == id) return
        offset = if (generation < 0) 0 else SystemClock.elapsedRealtime() - born; generation++; stream = id
        inputSequence = 0
        if (generation > 0) builder.event(TraceEvent(time(), TraceEventType.Gap, latest.stage, latest.rawX, latest.rawY, latest.run, "WebView recreated; a new observed run"))
    }
    private fun time() = (wrapperTime + SystemClock.elapsedRealtime() - lastDrain).coerceIn(0, TraceLimits.DURATION_MS)
    fun ingest(id: String, value: String) {
        if (id != stream || halted) return
        val encoded = MasaoAdapter.json.parseToJsonElement(value).jsonPrimitive.contentOrNull ?: return
        if (encoded == "null") return
        val batch = MasaoAdapter.json.parseToJsonElement(encoded).jsonObject
        wrapperTime = offset + (batch["time"]?.jsonPrimitive?.longOrNull ?: wrapperTime)
        lastDrain = SystemClock.elapsedRealtime()
        val columns = batch["columns"]?.jsonPrimitive?.int ?: 8; require(columns in setOf(8, 13))
        val flat = batch.getValue("samples").jsonArray; require(flat.size <= 2048 * columns && flat.size % columns == 0)
        for (i in flat.indices step columns) {
            fun n(k: Int) = flat[i + k].jsonPrimitive
            val t = offset + n(0).long
            val sample = TraceSample(t, n(1).int - 1, n(2).float, n(3).float, n(4).int, n(5).int, n(6).int, generation * 100_000 + n(7).int,
                if (columns == 13) n(8).int else -1, if (columns == 13) n(9).int else -1, if (columns == 13) n(10).int else -1,
                if (columns == 13) n(11).int else -1, if (columns == 13) n(12).int else -1)
            if (!builder.add(sample)) { halted = true; break }; latest = sample
            if (!pfhEmitted && base.launchMode == TraceLaunchMode.PlayFromHere) {
                builder.event(TraceEvent(t, TraceEventType.PlayFromHereStart, sample.stage, sample.rawX, sample.rawY, sample.run, "temporary A start; source Project unchanged")); pfhEmitted = true
            }
        }
        batch["inputs"]?.jsonArray?.also { require(it.size <= 2048) }?.forEach { item ->
            val a = item.jsonArray; require(a.size == 6)
            if (a[5].jsonPrimitive.int != inputSequence++) { builder.incompleteInputs(); halted = true; breakInputOrder() }
            if (!builder.input(offset + a[0].jsonPrimitive.long, a[1].jsonPrimitive.int, a[2].jsonPrimitive.int,
                    InputAction.entries[a[3].jsonPrimitive.int], InputSource.valueOf(a[4].jsonPrimitive.content))) halted = true
        }
        if (batch["inputComplete"]?.jsonPrimitive?.booleanOrNull == false || generation > 0) builder.incompleteInputs()
        val events = batch.getValue("events").jsonArray; require(events.size <= 512)
        for (item in events) {
            val a = item.jsonArray; require(a.size == 7)
            val t = (offset + a[0].jsonPrimitive.long).coerceAtMost(TraceLimits.DURATION_MS)
            val e = TraceEvent(t, TraceEventType.valueOf(a[1].jsonPrimitive.content), a[2].jsonPrimitive.int - 1,
                a[3].jsonPrimitive.float, a[4].jsonPrimitive.float, generation * 100_000 + a[5].jsonPrimitive.int, a[6].jsonPrimitive.content.take(256))
            if (!builder.event(e)) halted = true
        }
        halted = halted || batch["halt"]?.jsonPrimitive?.booleanOrNull == true || builder.limited
    }
    private fun breakInputOrder(): Nothing = error("入力のsequenceに欠落・順序逆転があります")
    fun snapshot() = builder.snapshot()
    fun close(reason: TraceEnd, detail: String = ""): TraceSession {
        builder.event(TraceEvent(time(), if (reason == TraceEnd.Restarted) TraceEventType.Restart else TraceEventType.PlayStop,
            latest.stage, latest.rawX, latest.rawY, latest.run, "${reason.name} $detail".trim().take(256)))
        return builder.snapshot(if (halted) TraceEnd.Limit else reason, System.currentTimeMillis())
    }
}
