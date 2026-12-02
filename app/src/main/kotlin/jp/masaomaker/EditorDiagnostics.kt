package jp.masaomaker

/** Opt-in instrumentation counters; no per-frame collection in production, no document/export state. */
internal object EditorDiagnostics {
    var enabled = false
    var draws = 0L; var binds = 0L; var editorCompositions = 0L; var partsCompositions = 0L; var inspectorCompositions = 0L; var cameraCommits = 0L
    var drawNanos = 0L
    var activityOpened = 0L; var firstAppComposeMs = 0.0
    private var projectOpened = 0L
    private val timings = linkedMapOf<String, Double>()
    fun activityOpen() { activityOpened = System.nanoTime(); firstAppComposeMs = 0.0 }
    fun appCompose() { if (firstAppComposeMs == 0.0 && activityOpened != 0L) firstAppComposeMs = (System.nanoTime() - activityOpened) / 1_000_000.0 }
    @Synchronized fun projectOpen() { if (enabled) { projectOpened = System.nanoTime(); timings.clear() } }
    @Synchronized fun mark(name: String) { if (enabled && projectOpened != 0L && name !in timings && timings.size < 32) timings[name] = (System.nanoTime() - projectOpened) / 1_000_000.0 }
    @Synchronized fun duration(name: String, ns: Long) { if (enabled && name !in timings && timings.size < 32) timings[name] = ns / 1_000_000.0 }
    @Synchronized fun startupSummary() = "activityFirstComposeMs=$firstAppComposeMs " + timings.entries.joinToString(" ") { "${it.key}Ms=${it.value}" }
    fun reset() { draws = 0; binds = 0; editorCompositions = 0; partsCompositions = 0; inspectorCompositions = 0; cameraCommits = 0; drawNanos = 0 }
    fun summary() = "draws=$draws binds=$binds editorCompositions=$editorCompositions partsCompositions=$partsCompositions inspectorCompositions=$inspectorCompositions cameraCommits=$cameraCommits drawTotalMs=${drawNanos / 1_000_000.0}"
}
