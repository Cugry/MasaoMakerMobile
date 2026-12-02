package jp.masaomaker.benchmark

import android.content.Intent
import androidx.benchmark.macro.*
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalMetricApi::class)
class Phase9Macrobenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()
    private val target = "jp.masaomaker.benchmark"
    private val activity = "$target/jp.masaomaker.BenchmarkActivity"
    private val device get() = androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val iterations get() = InstrumentationRegistry.getArguments().getString("iterations")?.toInt() ?: 5
    private fun prepareFixture(fixture: String) {
        device.executeShellCommand("am force-stop $target")
        device.executeShellCommand("am start -W -n $target/jp.masaomaker.BenchmarkSetupActivity --es fixture $fixture")
        check(device.wait(Until.hasObject(By.text("BENCHMARK_PREPARED")), 60_000)) { "fixture setup failed" }
        device.executeShellCommand("am force-stop $target")
    }
    private fun launch() { device.executeShellCommand("am start -W -n $activity"); device.waitForIdle() }
    private fun command(value: String) {
        val result = device.executeShellCommand("am broadcast --receiver-foreground -n $target/jp.masaomaker.BenchmarkControlReceiver --es command $value")
        check(result.contains("OK $value")) { result }
    }
    private fun intent() = Intent().setClassName(target, "jp.masaomaker.BenchmarkActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    private fun startup(fixture: String, mode: StartupMode) {
        prepareFixture(fixture)
        val metrics = listOf(StartupTimingMetric(), TraceSectionMetric("ProjectLoad"), TraceSectionMetric("SnapshotDecode"), TraceSectionMetric("EditorFirstCompose", TraceSectionMetric.Mode.First), TraceSectionMetric("NativeCanvasBind"), TraceSectionMetric("NativeCanvasDraw", TraceSectionMetric.Mode.First)) + if(mode == StartupMode.HOT && fixture == "library") emptyList() else listOf(FrameTimingMetric())
        benchmark.measureRepeated(target, metrics,
            compilationMode = CompilationMode.Full(), startupMode = mode, iterations = iterations,
            setupBlock = { pressHome() }, measureBlock = { startActivityAndWait(intent()); device.waitForIdle() })
    }
    @Test fun coldLibrary() = startup("library", StartupMode.COLD)
    @Test fun warmLibrary() = startup("library", StartupMode.WARM)
    @Test fun hotLibrary() = startup("library", StartupMode.HOT)
    @Test fun coldLargeProject() = startup("large", StartupMode.COLD)
    @Test fun coldLargeFirstThreePans() {
        prepareFixture("large")
        benchmark.measureRepeated(target, listOf(FrameTimingMetric(), TraceSectionMetric("NativeCanvasDraw", TraceSectionMetric.Mode.Sum), TraceSectionMetric("Pan1"), TraceSectionMetric("Pan2"), TraceSectionMetric("Pan3")), compilationMode = CompilationMode.Full(), iterations = iterations,
            setupBlock = { killProcess(); startActivityAndWait(intent()); check(device.wait(Until.hasObject(By.descContains("ステージキャンバス")), 60_000)); command("prepare-pan"); device.waitForIdle() },
            measureBlock = {
                val canvas = device.findObject(By.descContains("ステージキャンバス")).visibleBounds
                // Pan uses the production analysis gesture (one finger pans), without warm-up swipes.
                repeat(3) { index -> command("pan-start-${index+1}"); device.swipe(canvas.centerX()+canvas.width()/5, canvas.centerY(), canvas.centerX()-canvas.width()/5, canvas.centerY(), 24); command("pan-end-${index+1}"); device.waitForIdle() }
            })
    }
    private fun scenario(commandName: String, prepare: List<String>, section: String) {
        prepareFixture("play"); launch()
        if(commandName.startsWith("play-") || commandName.startsWith("archive-")) command("record-baseline")
        val metrics = listOf(TraceSectionMetric("Scenario.$commandName"), TraceSectionMetric(section, TraceSectionMetric.Mode.Sum)) + if(commandName.startsWith("play-")) listOf(FrameTimingMetric()) else emptyList()
        benchmark.measureRepeated(target, metrics,
            compilationMode = CompilationMode.Full(), iterations = iterations,
            setupBlock = { startActivityAndWait(intent()); device.waitForIdle(); prepare.forEach(::command) }, measureBlock = { command(commandName) })
    }
    @Test fun publishSamePlan() = scenario("publish", listOf("prepare-publish"), "PublishZip")
    @Test fun publishValidationAndHashing() = scenario("publish-preview", emptyList(), "PublishValidate")
    @Test fun controlledHttpImport() = scenario("remote", listOf("prepare-remote"), "RemoteImportAnalyze")
    @Test fun manualPlay() = scenario("play-normal", listOf("prepare-play"), "NativeCanvasDraw")
    @Test fun recordedPlay() = scenario("play-record", listOf("prepare-play"), "NativeCanvasDraw")
    @Test fun exactReplay() = scenario("play-exact", listOf("prepare-play"), "ReplaySummaryDecode")
    @Test fun counterfactualReplay() = scenario("play-cf", listOf("prepare-cf"), "ReplaySummaryDecode")
    @Test fun analysisExport() = scenario("archive-export", listOf("prepare-archive"), "AnalysisExport")
    @Test fun analysisValidate() = scenario("archive-validate", listOf("prepare-archive", "prepare-validate"), "AnalysisValidate")
    @Test fun analysisImport() = scenario("archive-import", listOf("prepare-archive", "prepare-import"), "AnalysisImport")
}
