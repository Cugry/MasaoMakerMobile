package jp.masaomaker

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.webkit.WebView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Measures the original engine's decoded buffers and nonzero output during real touch input. */
class RuntimeSoundDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun model() = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
    private fun web(v: android.view.View): WebView? = if (v is WebView) v else if (v is android.view.ViewGroup)
        (0 until v.childCount).firstNotNullOfOrNull { web(v.getChildAt(it)) } else null
    private fun eval(js: String): String {
        val done = CountDownLatch(1); var result = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js) { result = it; done.countDown() } }
        assertTrue(done.await(5, TimeUnit.SECONDS)); return result
    }
    private fun open(): EditorViewModel {
        val vm = model(); rule.waitUntil(15_000) { !vm.state.value.loading }
        val title = "音声検証 ${System.nanoTime()}"
        rule.runOnUiThread { vm.dismissError(); vm.telemetry(false); vm.create(title, 60, 30) }
        rule.waitUntil(15_000) { vm.state.value.workspace?.project?.title == title }
        rule.runOnUiThread {
            val layer = vm.state.value.workspace!!.project.stages[0].layers[0]
            val ground = Stroke(0, 0, layer, TileCode.Number(97)); ground.line(Cell(0, 29), Cell(59, 29)); vm.execute(ground.command()!!)
            vm.execute(EditCommand.Tiles(0, 0, listOf(CellChange(Cell(2, 28), EMPTY, TileCode.Number(65)),
                CellChange(Cell(6, 28), EMPTY, TileCode.Number(57)))))
            vm.constructionParameter("time_max", "0")
            vm.constructionParameter("game_speed", "16")
        }
        rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" }
        return vm
    }
    private fun change(vm: EditorViewModel, key: String, value: String?) {
        rule.runOnUiThread { vm.constructionParameter(key, value) }
        rule.waitUntil(15_000) { vm.state.value.saveStatus == "保存済み" && vm.state.value.workspace!!.project.parameters[key] == value }
    }
    private fun play(vm: EditorViewModel) {
        rule.runOnUiThread { vm.play() }
        rule.waitUntil(25_000) { vm.state.value.runtime?.ready == true }
    }
    private fun stop(vm: EditorViewModel) {
        rule.runOnUiThread { vm.stopPlay() }; rule.waitUntil(10_000) { vm.state.value.runtime == null }
    }
    private fun clean(vm: EditorViewModel, id: String) {
        if (vm.state.value.runtime != null) stop(vm)
        rule.runOnUiThread { vm.back(); vm.delete(id) }
        rule.waitUntil(15_000) { vm.state.value.index.none { it.id == id } }
    }
    private fun touchKey(code: Int, holdMs: Long = 120) {
        val encoded = MasaoAdapter.json.parseToJsonElement(eval("JSON.stringify((()=>{let r=document.querySelector('button[data-key=\"$code\"]').getBoundingClientRect();return [(r.left+r.right)/2,(r.top+r.bottom)/2,innerWidth,innerHeight]})())")).jsonPrimitive.content
        val rect = MasaoAdapter.json.parseToJsonElement(encoded).jsonArray.map { it.jsonPrimitive.float }
        var x = 0f; var y = 0f
        rule.runOnUiThread {
            val v = web(rule.activity.window.decorView)!!; val location = IntArray(2); v.getLocationOnScreen(location)
            x = location[0] + rect[0] * v.width / rect[2]; y = location[1] + rect[1] * v.height / rect[3]
        }
        val down = SystemClock.uptimeMillis()
        fun event(action: Int) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        event(MotionEvent.ACTION_DOWN).let { assertTrue(ui.injectInputEvent(it, true)); it.recycle() }
        Thread.sleep(holdMs)
        event(MotionEvent.ACTION_UP).let { assertTrue(ui.injectInputEvent(it, true)); it.recycle() }
    }
    private fun probe() {
        eval("""window.audioProbe={peak:0,trusted:false};let s=game.__mc.gs,a=s.context.createAnalyser();a.fftSize=256;s.dest.disconnect();s.dest.connect(a);a.connect(s.context.destination);window.probeAnalyser=a;document.addEventListener('pointerdown',e=>audioProbe.trusted=e.isTrusted,{once:true});window.probeTimer=setInterval(()=>{let b=new Float32Array(a.fftSize);a.getFloatTimeDomainData(b);for(let v of b)audioProbe.peak=Math.max(audioProbe.peak,Math.abs(v))},5)""")
    }
    @Test fun enabledEffectsDecodeAndProduceJumpAndCoinOutputInAllThreeFormats() {
        val vm = open(); val id = vm.state.value.workspace!!.project.id
        try {
            change(vm, "se_switch", "1")
            listOf("wav", "mp3", "ogg").forEach { format ->
                change(vm, "audio_se_switch_wave", if (format == "wav") "1" else "2")
                change(vm, "audio_se_switch_mp3", if (format == "mp3") "1" else "2")
                change(vm, "audio_se_switch_ogg", if (format == "ogg") "1" else "2")
                change(vm, "se_filename", if (format == "mp3") "2" else "1")
                val before = vm.state.value.workspace!!; val exported = RuntimeExport.json(before.project)
                play(vm)
                rule.waitUntil(15_000) { eval("game.__mc.gs.context.state==='running'&&game.__mc.gs.s_data.filter(Boolean).length===27") == "true" }
                assertTrue(vm.state.value.runtime!!.failures.toString(), vm.state.value.runtime!!.failures.isEmpty())
                assertEquals("true", eval("!!game.__mc.gs.audioCache['jump.$format']"))
                probe(); touchKey(32)
                rule.waitUntil(5000) { eval("!!game.__mc.gs.sourceNodes[3]&&audioProbe.peak>0.001&&audioProbe.trusted") == "true" }
                val jumpPeak = eval("audioProbe.peak")
                eval("audioProbe.peak=0")
                // Let the jump land before walking across the fixture coin with an actual touch.
                Thread.sleep(1000); touchKey(39, 1900)
                try { rule.waitUntil(5000) { eval("!!game.__mc.gs.sourceNodes[6]&&audioProbe.peak>0.001") == "true" } }
                catch (e: androidx.compose.ui.test.ComposeTimeoutException) { fail("Coin diagnostics: ${eval("JSON.stringify({x:game.__mc.mp.co_j.x,y:game.__mc.mp.co_j.y,mode:game.__mc.mp.ml_mode,sources:Object.keys(game.__mc.gs.sourceNodes),peak:audioProbe.peak})")}") }
                println("AUDIO_$format buffers=27 context=running trustedTouch=true jumpPeak=$jumpPeak coinPeak=${eval("audioProbe.peak")}")
                val audio = rule.activity.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                println("AUDIO_DEVICE musicActive=${audio.isMusicActive} volume=${audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)}/${audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)} muted=${audio.isStreamMute(android.media.AudioManager.STREAM_MUSIC)}")
                // Same stop hook used by native Stop, Restart, background, and WebView disposal.
                eval("window.closedAudio=game.__mc.gs.context;clearInterval(probeTimer);stopMasao()")
                rule.waitUntil(5000) { eval("closedAudio.state==='closed'") == "true" }
                stop(vm)
                assertEquals(before, vm.state.value.workspace); assertEquals(exported, RuntimeExport.json(vm.state.value.workspace!!.project))
            }
            // A subsequent launch creates and resumes a fresh AudioContext.
            play(vm); rule.waitUntil(15_000) { eval("game.__mc.gs.context.state==='running'&&!!game.__mc.gs.s_data[3]") == "true" }
            probe(); touchKey(32); rule.waitUntil(5000) { eval("audioProbe.peak>0.001") == "true" }
            println("AUDIO_RELAUNCH fresh context and jump output confirmed")
        } finally { clean(vm, id) }
    }
    @Test fun disabledAndUnsetEffectsStaySilentAfterEnabling() {
        val vm = open(); val id = vm.state.value.workspace!!.project.id
        try {
            change(vm, "se_switch", "1"); play(vm)
            rule.waitUntil(15_000) { eval("!!game.__mc.gs.s_data[3]") == "true" }; stop(vm)
            listOf("2", null).forEach { value ->
                change(vm, "se_switch", value); play(vm); probe(); touchKey(32)
                Thread.sleep(300)
                assertEquals("true", eval("!game.__mc.gs.use_f&&game.__mc.gs.s_data.filter(Boolean).length===0&&!game.__mc.gs.sourceNodes[3]&&audioProbe.peak===0"))
                assertTrue(vm.state.value.runtime!!.failures.isEmpty()); stop(vm)
            }
            println("AUDIO_OFF explicit2 and unset original default both silent")
        } finally { clean(vm, id) }
    }
    @Test fun customMissingSoundIsReportedWithoutSubstitutingStandardSound() {
        val vm = open(); val id = vm.state.value.workspace!!.project.id
        try {
            change(vm, "se_switch", "1"); change(vm, "se_filename", "1"); change(vm, "filename_se_jump", "custom-missing.au")
            play(vm)
            rule.waitUntil(10_000) { vm.state.value.runtime!!.failures.any { it.kind == RuntimeErrorKind.MISSING_ASSET && it.detail.contains("custom-missing.wav") } }
            rule.waitUntil(10_000) { eval("game.__mc.gs.s_data.filter(Boolean).length===26") == "true" }
            assertEquals("true", eval("game.__mc.gs.s_data[3]===null"))
            assertEquals("custom-missing.au", vm.state.value.workspace!!.project.parameters["filename_se_jump"])
            println("AUDIO_MISSING custom-missing.wav reported; no silent replacement; other26 effects decoded")
        } finally { clean(vm, id) }
    }
    @Test fun nativeRestartStopAndBackgroundCloseEnabledAudio() {
        val vm = open(); val id = vm.state.value.workspace!!.project.id
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun foreground() {
            instrumentation.targetContext.startActivity(android.content.Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            rule.waitUntil(15_000) { rule.activity.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED }
        }
        fun watchClose(): java.util.concurrent.atomic.AtomicReference<String?> {
            val status = java.util.concurrent.atomic.AtomicReference<String?>()
            rule.runOnUiThread { web(rule.activity.window.decorView)!!.webChromeClient = object : android.webkit.WebChromeClient() {
                override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                    if (message.message().startsWith("AUDIO_TEST_CLOSE:")) status.set(message.message().substringAfter(':'))
                    return true
                }
            } }
            eval("(()=>{let original=stopMasao;window.stopMasao=function(){let c=window.game&&game.__mc.gs.context;original();if(c)console.log('AUDIO_TEST_CLOSE:'+c.state)}})()")
            return status
        }
        fun loaded() { rule.waitUntil(15_000) { eval("game.__mc.gs.context.state==='running'&&!!game.__mc.gs.s_data[3]") == "true" } }
        try {
            change(vm, "se_switch", "1"); val before = vm.state.value.workspace!!
            play(vm); loaded()
            val oldPlan = vm.state.value.runtime!!.plan; val restartClosed = watchClose()
            rule.runOnUiThread { vm.restartPlay() }
            rule.waitUntil(25_000) { vm.state.value.runtime?.let { it.plan !== oldPlan && it.ready } == true }
            rule.waitUntil(5000) { restartClosed.get() != null }; assertEquals("closed", restartClosed.get()); loaded()
            val stopClosed = watchClose(); stop(vm)
            rule.waitUntil(5000) { stopClosed.get() != null }; assertEquals("closed", stopClosed.get())
            play(vm); loaded(); val backgroundClosed = watchClose()
            assertTrue(instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
            rule.waitUntil(15_000) { vm.state.value.runtime == null && backgroundClosed.get() != null }
            assertEquals("closed", backgroundClosed.get()); foreground()
            assertEquals(before, vm.state.value.workspace)
            println("AUDIO_LIFECYCLE native Restart, Stop, Home each closed context; editor snapshot unchanged")
        } finally { foreground(); clean(vm, id) }
    }
}
