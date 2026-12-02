package jp.masaomaker.benchmark

import android.content.Intent
import androidx.benchmark.macro.*
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalMetricApi::class)
class Phase10Macrobenchmark {
    @get:Rule val rule = MacrobenchmarkRule()
    private val target="jp.masaomaker.benchmark"
    private val device get()=androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val iterations get()=InstrumentationRegistry.getArguments().getString("iterations")?.toInt() ?: 3
    private fun prepare(family:String) {
        device.executeShellCommand("am force-stop $target")
        device.executeShellCommand("am start -W -n $target/jp.masaomaker.BenchmarkSetupActivity --es fixture $family-family")
        check(device.wait(Until.hasObject(By.text("BENCHMARK_PREPARED")),60_000))
        device.executeShellCommand("am force-stop $target")
    }
    private fun intent()=Intent().setClassName(target,"jp.masaomaker.BenchmarkActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    private fun command(name:String) { check(device.executeShellCommand("am broadcast --receiver-foreground -n $target/jp.masaomaker.BenchmarkControlReceiver --es command $name").contains("OK $name")) }
    private fun open(family:String) {
        prepare(family)
        rule.measureRepeated(target,listOf(StartupTimingMetric(),TraceSectionMetric("ProjectLoad"),TraceSectionMetric("SnapshotDecode")), compilationMode=CompilationMode.Full(),startupMode=StartupMode.COLD,iterations=iterations,
            setupBlock={pressHome()},measureBlock={startActivityAndWait(intent());check(device.wait(Until.hasObject(By.descContains("ステージキャンバス")),60_000));device.waitForIdle()})
    }
    private fun scenario(family:String,name:String,section:String) {
        prepare(family)
        rule.measureRepeated(target,listOf(TraceSectionMetric("Scenario.$name"),TraceSectionMetric(section,TraceSectionMetric.Mode.Sum)),compilationMode=CompilationMode.Full(),iterations=iterations,
            setupBlock={startActivityAndWait(intent());check(device.wait(Until.hasObject(By.descContains("ステージキャンバス")),60_000));if(name=="play-family")command("prepare-family-play")},
            measureBlock={command(name)})
    }
    @Test fun fxProjectOpen()=open("fx")
    @Test fun v28ProjectOpen()=open("v28")
    @Test fun fxTestPlay()=scenario("fx","play-family","NativeCanvasDraw")
    @Test fun v28TestPlay()=scenario("v28","play-family","NativeCanvasDraw")
    @Test fun fxPublish()=scenario("fx","publish-family","PublishZip")
    @Test fun v28Publish()=scenario("v28","publish-family","PublishZip")
}
