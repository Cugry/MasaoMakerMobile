package jp.masaomaker

import android.os.Trace
import jp.masaomaker.core.PerformanceSections

internal object PerfettoSections : PerformanceSections.Observer {
    override fun begin(name: String) { Trace.beginSection(name) }
    override fun end() { Trace.endSection() }
    fun install() { PerformanceSections.observer = this }
}
