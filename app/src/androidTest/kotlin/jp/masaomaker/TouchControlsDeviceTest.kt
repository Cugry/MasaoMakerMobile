package jp.masaomaker

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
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

/** Real touchscreen events, including holds longer than Android's long-press timeout. */
class TouchControlsDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun web(view: View): WebView? = if (view is WebView) view else if (view is ViewGroup)
        (0 until view.childCount).firstNotNullOfOrNull { web(view.getChildAt(it)) } else null
    private fun eval(js: String): JsonElement {
        val done = CountDownLatch(1); var result = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript("JSON.stringify($js)") { result = it; done.countDown() } }
        assertTrue("JavaScript response", done.await(5, TimeUnit.SECONDS))
        return MasaoAdapter.json.parseToJsonElement(MasaoAdapter.json.parseToJsonElement(result).jsonPrimitive.content)
    }
    private fun assertControlLayout() {
        val layout = eval("""(() => {
            const key = code => document.querySelector('button[data-key="' + code + '"]').getBoundingClientRect();
            const [left, right, up, down, z, x, jump] = [37, 39, 38, 40, 90, 88, 32].map(key);
            const game = document.querySelector('#game canvas').getBoundingClientRect();
            const directions = [left, right, up, down], actions = [z, x, jump];
            return {
                visible: [game, ...directions, ...actions].every(r =>
                    r.width >= 24 && r.height >= 24 && r.left >= 0 && r.top >= 0 &&
                    r.right <= innerWidth && r.bottom <= innerHeight),
                cross: left.right <= up.left && up.right <= right.left &&
                    up.bottom <= left.top && left.bottom <= down.top &&
                    Math.abs(up.left - down.left) < 1 && Math.abs(left.top - right.top) < 1,
                clear: innerWidth > innerHeight
                    ? directions.every(r => r.right <= game.left) && actions.every(r => r.left >= game.right)
                    : [...directions, ...actions].every(r => r.top >= game.bottom)
            };
        })()""").jsonObject
        assertTrue("Game and controls are visible", layout.getValue("visible").jsonPrimitive.boolean)
        assertTrue("Directional keys form a cross", layout.getValue("cross").jsonPrimitive.boolean)
        assertTrue("Controls flank the game in landscape and sit below it in portrait", layout.getValue("clear").jsonPrimitive.boolean)
    }
    private fun point(code: Int): Pair<Float, Float> {
        val rect = eval("(()=>{let r=document.querySelector('button[data-key=\"$code\"]').getBoundingClientRect();return {x:r.x+r.width/2,y:r.y+r.height/2,w:innerWidth}})()").jsonObject
        var result = 0f to 0f
        rule.runOnUiThread {
            val view = web(rule.activity.window.decorView)!!; val location = IntArray(2); view.getLocationOnScreen(location)
            val scale = view.width / rect.getValue("w").jsonPrimitive.float
            result = location[0] + rect.getValue("x").jsonPrimitive.float * scale to location[1] + rect.getValue("y").jsonPrimitive.float * scale
        }
        return result
    }
    private fun touch(down: Long, action: Int, points: List<Pair<Float, Float>>) {
        val properties = Array(points.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(points.size) { i -> MotionEvent.PointerCoords().apply { x = points[i].first; y = points[i].second; pressure = 1f; size = 1f } }
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, points.size, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0).also {
            try { assertTrue("Touch injection", InstrumentationRegistry.getInstrumentation().uiAutomation.injectInputEvent(it, true)) } finally { it.recycle() }
        }
    }
    private fun state() = eval("({held:Array.from(RuntimeInput.held).sort((a,b)=>a-b),selected:String(window.getSelection()),frames:__masaoStatus.frames,x:game.__mc.mp.co_j.x,y:game.__mc.mp.co_j.y,events:window.touchControlEvents})").jsonObject
    private fun assertNoSelectionMenu() {
        assertEquals("No selected text", "", state().getValue("selected").jsonPrimitive.content)
        fun selectedMenu(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
            if (node.viewIdResourceName in setOf("android:id/copy", "android:id/selectAll", "android:id/select_all", "android:id/floating_toolbar")) return true
            if (node.text?.toString() in setOf("コピー", "Copy", "すべて選択", "Select all", "全て選択")) return true
            return (0 until node.childCount).any { i -> node.getChild(i)?.let(::selectedMenu) == true }
        }
        val windows = InstrumentationRegistry.getInstrumentation().uiAutomation.windows
        assertFalse("No native copy/selection toolbar", windows.any { it.root?.let(::selectedMenu) == true })
    }
    @Test fun longHoldsReleaseAndMultitouchKeepGameplayWithoutCopyMenu() {
        val model = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
        rule.waitUntil(30_000) { !model.state.value.loading }
        val title = "Touch controls regression ${System.nanoTime()}"
        rule.runOnUiThread { model.create(title, 200, 30) }
        rule.waitUntil(30_000) { model.state.value.workspace?.project?.title == title }
        val id = model.state.value.workspace!!.project.id
        try {
            rule.runOnUiThread {
                val changes = (0 until 200).map { CellChange(Cell(it, 29), EMPTY, TileCode.Number(97)) } + CellChange(Cell(100, 28), EMPTY, TileCode.Number(65))
                model.execute(EditCommand.Tiles(0, 0, changes)); model.parameter("game_speed", "16"); model.parameter("time_max", "1000"); model.telemetry(false); model.save()
            }
            rule.waitUntil(30_000) { model.state.value.saveStatus == "保存済み" }
            val before = model.state.value.workspace!!
            rule.runOnUiThread { model.play() }
            rule.waitUntil(30_000) { model.state.value.runtime?.ready == true || model.state.value.runtime?.failures?.isNotEmpty() == true }
            assertTrue(model.state.value.runtime.toString(), model.state.value.runtime!!.ready)
            assertControlLayout()
            eval("(()=>{window.touchControlEvents=[];['keydown','keyup'].forEach(type=>window.addEventListener(type,e=>touchControlEvents.push([e.keyCode,type,RuntimeInput.source])));return true})()")
            for (code in listOf(37, 39, 38, 40, 90, 88, 32)) {
                val first = state(); val p = point(code); val down = SystemClock.uptimeMillis()
                touch(down, MotionEvent.ACTION_DOWN, listOf(p))
                try {
                    SystemClock.sleep(1800)
                    val held = state()
                    if (code == 37) {
                        val label = InstrumentationRegistry.getArguments().getString("touchLabel") ?: "latest"
                        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bitmap ->
                            java.io.File(rule.activity.getExternalFilesDir(null), "touch-controls-$label.png").outputStream().use { out -> bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out) }; bitmap.recycle()
                        }
                    }
                    assertNoSelectionMenu()
                    assertEquals("Held key $code; snapshot=$held", listOf(code), held.getValue("held").jsonArray.map { it.jsonPrimitive.int })
                    assertTrue("Runtime progresses during hold", held.getValue("frames").jsonPrimitive.int > first.getValue("frames").jsonPrimitive.int)
                    if (code == 37) assertTrue("Left moves protagonist", held.getValue("x").jsonPrimitive.double < first.getValue("x").jsonPrimitive.double)
                    if (code == 39) assertTrue("Right moves protagonist", held.getValue("x").jsonPrimitive.double > first.getValue("x").jsonPrimitive.double)
                    assertNoSelectionMenu()
                } finally { touch(down, MotionEvent.ACTION_UP, listOf(p)) }
                rule.waitUntil(5_000) { state().getValue("held").jsonArray.isEmpty() }
                val events = state().getValue("events").jsonArray.takeLast(2)
                assertEquals(listOf("keydown", "keyup"), events.map { it.jsonArray[1].jsonPrimitive.content })
                assertTrue(events.all { it.jsonArray[0].jsonPrimitive.int == code && it.jsonArray[2].jsonPrimitive.content == "Touch" })
                assertNoSelectionMenu()
                println("TOUCH_CONTROL_LONG_HOLD key=$code durationMs=1800 release=true selectionMenu=false")
            }
            SystemClock.sleep(800)
            val beforeJump = state(); val right = point(39); val jump = point(32); val down = SystemClock.uptimeMillis()
            touch(down, MotionEvent.ACTION_DOWN, listOf(right))
            try {
                touch(down, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(right, jump))
                SystemClock.sleep(180)
                val jumping = state()
                assertEquals(listOf(32, 39), jumping.getValue("held").jsonArray.map { it.jsonPrimitive.int })
                assertTrue("Jump lifts protagonist", jumping.getValue("y").jsonPrimitive.double < beforeJump.getValue("y").jsonPrimitive.double)
                assertTrue("Move while jumping", jumping.getValue("x").jsonPrimitive.double > beforeJump.getValue("x").jsonPrimitive.double)
                touch(down, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(right, jump))
                SystemClock.sleep(100)
                assertEquals(listOf(39), state().getValue("held").jsonArray.map { it.jsonPrimitive.int })
                assertNoSelectionMenu()
            } finally { touch(down, MotionEvent.ACTION_UP, listOf(right)) }
            rule.waitUntil(5_000) { state().getValue("held").jsonArray.isEmpty() }
            println("TOUCH_CONTROL_MULTITOUCH right+jump movement=true jumping=true separateRelease=true finalReleaseClears=true")
            rule.runOnUiThread { model.stopPlay() }
            rule.waitUntil(30_000) { model.state.value.runtime == null }
            assertEquals("Editor state after Test Play", before, model.state.value.workspace)
        } finally {
            if (model.state.value.runtime != null) {
                rule.runOnUiThread { model.stopPlay() }; rule.waitUntil(30_000) { model.state.value.runtime == null }
            }
            rule.runOnUiThread { model.back(); model.delete(id) }
            rule.waitUntil(30_000) { model.state.value.index.none { it.id == id } }
        }
    }
}
