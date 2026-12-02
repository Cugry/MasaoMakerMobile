package jp.masaomaker.core

/** Optional process-local tracing. Never retained in a Project, Trace or public artifact. */
object PerformanceSections {
    interface Observer { fun begin(name: String); fun end() }
    @Volatile var observer: Observer? = null
    inline fun <T> span(name: String, block: () -> T): T {
        val listener = observer
        listener?.begin(name)
        try { return block() } finally { listener?.end() }
    }
}
