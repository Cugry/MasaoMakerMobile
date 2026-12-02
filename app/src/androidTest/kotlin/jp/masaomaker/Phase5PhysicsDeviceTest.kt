package jp.masaomaker

import android.net.Uri
import android.webkit.WebView
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Test-only fixtures and public-input controller. Original runtime bytes and physics are untouched. */
class Phase5PhysicsDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun web(v: android.view.View): WebView? = if (v is WebView) v else if (v is android.view.ViewGroup)
        (0 until v.childCount).firstNotNullOfOrNull { web(v.getChildAt(it)) } else null
    private fun eval(js: String): String {
        val done = CountDownLatch(1); var result = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js) { result = it; done.countDown() } }
        assertTrue(done.await(5, TimeUnit.SECONDS)); return result
    }
    private data class Case(val name: String, val input: JumpInput, val direction: Int = 1, val hold: Int = 120,
        val terrain: String = "flat", val speed: Int = 16, val group: String = "validation")
    private fun fixture(c: Case): MasaoProject {
        val p = MasaoProject.blank("Physics fixture ${c.name}", 120, 30)
        val rows = List(30) { y -> List(120) { x ->
            val distance = if (c.terrain == "raised2") 4 else 3
            val ahead = if (c.direction > 0) x >= 40 + distance else x <= 40 - distance
            when {
                x == 40 && y == 24 -> TileCode.Number(65)
                c.terrain == "raised" && ahead && y == 24 -> TileCode.Number(97)
                c.terrain == "raised2" && ahead && y in 23..24 -> TileCode.Number(97)
                c.terrain == "edge" && (if (c.direction > 0) x >= 45 else x <= 35) && y == 24 -> TileCode.Number(97)
                c.terrain == "lower" && ahead && y == 27 -> TileCode.Number(97)
                c.terrain == "wall" && x == (if (c.direction > 0) 43 else 37) && y in 16..24 -> TileCode.Number(97)
                c.terrain == "ceiling" && y == 22 -> TileCode.Number(97)
                y == 25 && !(c.terrain == "lower" && ahead) -> TileCode.Number(97)
                else -> EMPTY
            }
        } }
        return p.replaceLayer(0, 0, MapLayer(LayerKind.MAIN, rows)).copy(parameters = p.parameters + mapOf("time_max" to "0", "game_speed" to c.speed.toString(), "se_switch" to "2"))
    }
    private fun open(vm: EditorViewModel, p: MasaoProject) {
        val previous = vm.state.value.workspace?.project?.id
        val file = File(rule.activity.cacheDir, "phase5-physics.json").apply { writeText(RuntimeExport.json(p)) }
        rule.runOnUiThread { vm.dismissError(); vm.import(Uri.fromFile(file)) }
        rule.waitUntil(30_000) { vm.state.value.workspace?.project?.id != previous && vm.state.value.workspace?.project?.stages == p.stages }
    }
    private fun control(c: Case) {
        val press = if (c.direction > 0) "pressRight" else "pressLeft"
        val release = if (c.direction > 0) "releaseRight" else "releaseLeft"
        eval("""(()=>{const mc=game.__mc,ap=mc.masaoJSSAppletEmulator,prior=mc.options.userJSCallback;
          ap.releaseAll();window.physicsProbe={done:false,rows:[],phase:0,n:0,wait:0};
          if('${c.input.name}'==='Walking')ap.$press();if('${c.input.name}'==='Running')ap.${press}2();
          const read=()=>({x:ap.getMyXReal(),y:ap.getMyYReal(),g:ap.isRideGround(),vx:mc.mp.co_j.vx,vy:mc.mp.co_j.vy,t:performance.now()});
          mc.options.userJSCallback=function(){prior.apply(this,arguments);const p=physicsProbe,r=read();
            if(p.phase===0){if(++p.wait>150){p.done=true;p.error='approach timeout';ap.releaseAll();mc.options.userJSCallback=prior;return;}
              if(r.g!==1)return;if('${c.input.name}'==='Walking'&&Math.abs(r.vx)!==60)return;
              if('${c.input.name}'==='Running'&&Math.abs(r.vx)!==120)return;
              p.rows.push(r);p.phase=1;if('${c.input.name}'==='FromRest')ap.$press();ap.pressTrigger1();return;}
            p.rows.push(r);p.n++;if(p.n===1)ap.releaseTrigger1();if(p.n===${c.hold})ap.$release();
            if(p.n===1&&${c.hold}===0)ap.$release();
            if((p.n>1&&r.g===1)||p.n>120||mc.mp.ml_mode!==100){p.done=true;ap.releaseAll();mc.options.userJSCallback=prior;}
          };return true;})()""")
    }
    @Test fun acceptedGraphEdgesLandOnTheirOriginalRuntimeTargets() {
        val vm = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
        rule.waitUntil(30_000) { !vm.state.value.loading }
        val records = ArrayList<JsonObject>()
        for ((terrain, targetX, targetY) in listOf(Triple("flat", 43, 25), Triple("raised", 42, 24), Triple("lower", 43, 27))) {
            // One-cell launch surface admits only FromRest: no unobserved speed-setting or teleport API.
            val original = fixture(Case("graph-$terrain", JumpInput.FromRest)).let { p ->
                p.replaceLayer(0, 0, MapLayer(LayerKind.MAIN, List(30) { y -> List(120) { x -> when {
                    x == 40 && y == 24 -> TileCode.Number(65)
                    x == 40 && y == 25 || x >= targetX && y == targetY -> TileCode.Number(97)
                    else -> EMPTY
                } } }))
            }
            val launch = TracePoint(40.5f, 24.5f)
            val graph = Reachability.build(original.stages[0], 0, PhysicsContext.from(original), launch)
            val target = graph.platforms.single { it.left == targetX && it.y == targetY }
            val edge = graph.edges.singleOrNull { it.source == graph.source && it.target == target.id }
            assertNotNull("Missing intended standard route: $terrain", edge)
            assertEquals(JumpInput.FromRest, edge!!.input); assertEquals(launch, edge.launch)
            assertEquals(1, edge.direction); assertTrue(target.id in graph.reachable)
            open(vm, original); val before = vm.state.value.workspace!!; val id = before.project.id
            try {
                rule.runOnUiThread { vm.telemetry(false); vm.play() }
                rule.waitUntil(30_000) { vm.state.value.runtime?.ready == true }
                control(Case("graph-$terrain", edge.input, edge.direction))
                rule.waitUntil(15_000) { eval("physicsProbe.done") == "true" }
                val raw = MasaoAdapter.json.parseToJsonElement(eval("JSON.stringify(physicsProbe)")).jsonPrimitive.content
                val probe = MasaoAdapter.json.parseToJsonElement(raw).jsonObject
                assertNull(probe["error"])
                val rows = probe.getValue("rows").jsonArray
                fun point(row: JsonElement) = row.jsonObject.let {
                    RuntimeCoordinateMapper.center(it.getValue("x").jsonPrimitive.float, it.getValue("y").jsonPrimitive.float)
                }
                assertEquals(edge.launch, point(rows.first()))
                val landed = rows.last().jsonObject.getValue("g").jsonPrimitive.int == 1 && target.contains(point(rows.last()))
                records += buildJsonObject {
                    put("terrain", terrain); put("source", edge.source); put("target", edge.target)
                    put("input", edge.input.name); put("marginCells", edge.marginCells); put("confidence", edge.confidence.name)
                    put("predictedLanding", JsonArray(listOf(JsonPrimitive(edge.landing.x), JsonPrimitive(edge.landing.y))))
                    put("actualLanding", JsonArray(listOf(JsonPrimitive(point(rows.last()).x), JsonPrimitive(point(rows.last()).y))))
                    put("landedOnTarget", landed); put("raw", probe)
                }
                File(rule.activity.getExternalFilesDir(null), "phase5-reachability-observations.json").writeText(JsonArray(records).toString())
                assertTrue("False positive accepted edge: $terrain", landed)
                println("PHASE5_REACHABILITY terrain=$terrain accepted=true landedOnTarget=$landed marginCells=${edge.marginCells} input=${edge.input}")
                rule.runOnUiThread { vm.stopPlay() }; rule.waitUntil(30_000) { vm.state.value.runtime == null }
                assertEquals(before, vm.state.value.workspace)
            } finally {
                if (vm.state.value.runtime != null) { rule.runOnUiThread { vm.stopPlay() }; rule.waitUntil(30_000) { vm.state.value.runtime == null } }
                rule.runOnUiThread { vm.back(); vm.delete(id) }
                rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
            }
        }
        println("PHASE5_REACHABILITY_COMPLETE intendedRoutes=3 accepted=3 falsePositives=0 falseNegatives=0 scope=three-standard-fixtures")
    }

    @Test fun controlledCalibrationAndHeldOutOriginalRuntimeValidation() {
        val vm = ViewModelProvider(rule.activity)[EditorViewModel::class.java]
        rule.waitUntil(30_000) { !vm.state.value.loading }
        val cases = buildList {
            JumpInput.entries.forEach { input -> add(Case("calibration-${input.name}", input, group = "calibration")) }
            for (direction in listOf(-1, 1)) {
                JumpInput.entries.forEach { input -> add(Case("flat-$direction-${input.name}", input, direction)) }
                for (hold in listOf(0, 5)) for (input in listOf(JumpInput.FromRest, JumpInput.Walking, JumpInput.Running))
                    add(Case("hold-$hold-$direction-${input.name}", input, direction, hold))
                for (terrain in listOf("raised", "raised2", "lower")) for (input in listOf(JumpInput.Walking, JumpInput.Running))
                    add(Case("$terrain-$direction-${input.name}", input, direction, terrain = terrain))
                add(Case("wall-$direction", JumpInput.Walking, direction, terrain = "wall", group = "unsupported"))
                add(Case("edge-$direction", JumpInput.Walking, direction, terrain = "edge", group = "unsupported"))
            }
            add(Case("ceiling", JumpInput.Walking, terrain = "ceiling", group = "unsupported"))
            add(Case("timing-70", JumpInput.Walking, speed = 70))
        }
        val records = ArrayList<JsonObject>()
        for (c in cases) {
            val original = fixture(c); open(vm, original); val id = vm.state.value.workspace!!.project.id
            try {
                val before = vm.state.value.workspace!!; val exported = RuntimeExport.json(before.project)
                rule.runOnUiThread { vm.telemetry(true); vm.play() }
                rule.waitUntil(30_000) { vm.state.value.runtime?.ready == true }
                control(c); rule.waitUntil(15_000) { eval("physicsProbe.done") == "true" }
                val raw = MasaoAdapter.json.parseToJsonElement(eval("JSON.stringify(physicsProbe)")).jsonPrimitive.content
                val probe = MasaoAdapter.json.parseToJsonElement(raw).jsonObject
                assertNull(c.name + probe, probe["error"])
                val rows = probe.getValue("rows").jsonArray
                val observed = rows.mapIndexed { i, item -> val r = item.jsonObject
                    PredictionFrame(RuntimeCoordinateMapper.center(r.getValue("x").jsonPrimitive.float, r.getValue("y").jsonPrimitive.float), i)
                }
                val request = JumpRequest(observed.first().point, c.input, c.direction, c.hold)
                val predicted = StandardJumpModel.predict(before.project.stages[0], PhysicsContext.from(before.project), request)
                val duration = (rows.last().jsonObject.getValue("t").jsonPrimitive.double - rows.first().jsonObject.getValue("t").jsonPrimitive.double).toLong()
                val error = if (predicted.complete) PredictionValidation.error(predicted, observed, duration) else null
                println("PHASE5_PHYSICS ${c.name} group=${c.group} frames=${observed.size - 1} predictionFrames=${predicted.frames.size - 1} complete=${predicted.complete} errors=$error reasons=${predicted.reasons}")
                records += buildJsonObject {
                    put("case", c.name); put("group", c.group); put("input", c.input.name); put("direction", c.direction); put("holdFrames", c.hold)
                    put("terrain", c.terrain); put("gameSpeed", c.speed); put("context", PhysicsContext.from(before.project).hash)
                    put("raw", probe); put("complete", predicted.complete); put("prediction", JsonArray(predicted.frames.map { f -> JsonArray(listOf(JsonPrimitive(f.frame), JsonPrimitive(f.point.x), JsonPrimitive(f.point.y))) }))
                    put("reasons", JsonArray(predicted.reasons.map(::JsonPrimitive)))
                    if (error != null) put("error", buildJsonObject {
                        put("landingXCells", error.landingXCells); put("landingYCells", error.landingYCells); put("heightCells", error.heightCells)
                        put("trajectoryCells", error.trajectoryCells); put("durationMs", error.durationMs)
                    })
                }
                // Always preserve raw evidence even when a new model fails the quantitative gate.
                File(rule.activity.getExternalFilesDir(null), "phase5-physics-observations.json").writeText(JsonArray(records).toString())
                if (c.group == "unsupported") assertFalse(c.name, predicted.complete)
                else {
                    assertTrue(c.name + predicted.reasons, predicted.complete)
                    assertTrue(c.name + error, error!!.landingXCells <= .25 && error.landingYCells <= .1 && error.heightCells <= .1 && error.trajectoryCells <= .25)
                }
                rule.runOnUiThread { vm.stopPlay() }
                rule.waitUntil(30_000) { vm.state.value.runtime == null && vm.state.value.analysis.sessions.size == 1 && !vm.state.value.analysis.deriving && vm.state.value.analysis.statuses.isNotEmpty() }
                val session = vm.state.value.analysis.sessions.single()
                assertEquals(RevisionStatus.Current, vm.state.value.analysis.statuses[session.id]); assertNotNull(session.physicsContext)
                assertEquals(before, vm.state.value.workspace); assertEquals(exported, RuntimeExport.json(vm.state.value.workspace!!.project))
            } finally {
                if (vm.state.value.runtime != null) { rule.runOnUiThread { vm.stopPlay() }; rule.waitUntil(30_000) { vm.state.value.runtime == null } }
                rule.runOnUiThread { vm.telemetry(false); vm.back(); vm.delete(id) }
                rule.waitUntil(30_000) { vm.state.value.index.none { it.id == id } }
            }
        }
        println("PHASE5_PHYSICS_COMPLETE calibration=${cases.count { it.group == "calibration" }} validation=${cases.count { it.group == "validation" }} unsupported=${cases.count { it.group == "unsupported" }}")
    }
}
