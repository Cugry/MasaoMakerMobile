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

/** Held-out fixtures. Only wrapper keyboard events are injected; physics and clocks are untouched. */
class Phase6PhysicsDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun web(v: android.view.View): WebView? = if (v is WebView) v else if (v is android.view.ViewGroup)
        (0 until v.childCount).firstNotNullOfOrNull { web(v.getChildAt(it)) } else null
    private fun eval(js: String): String {
        val done = CountDownLatch(1); var result = ""
        rule.runOnUiThread { web(rule.activity.window.decorView)!!.evaluateJavascript(js) { result = it; done.countDown() } }
        assertTrue(done.await(5, TimeUnit.SECONDS)); return result
    }
    private fun open(project: MasaoProject): EditorViewModel {
        val model = ViewModelProvider(rule.activity)[EditorViewModel::class.java]; rule.waitUntil(30_000) { !model.state.value.loading }
        val before = model.state.value.workspace?.project?.id
        val file = File(rule.activity.cacheDir, "phase6-physics.json").apply { writeText(RuntimeExport.json(project)) }
        rule.runOnUiThread { model.dismissError(); model.import(Uri.fromFile(file)) }
        rule.waitUntil(30_000) { model.state.value.workspace?.project?.id != before && model.state.value.workspace?.project?.stages == project.stages }
        return model
    }
    private fun clean(model: EditorViewModel) {
        val id = model.state.value.workspace!!.project.id
        if (model.state.value.runtime != null) { rule.runOnUiThread { model.stopPlay() }; rule.waitUntil(30_000) { model.state.value.runtime == null } }
        rule.runOnUiThread { model.back(); model.delete(id) }; rule.waitUntil(30_000) { model.state.value.index.none { it.id == id } }
    }
    private fun launch(model: EditorViewModel, direction: Int, jumpKey: Int = 32, hold: Int = 1, research: Boolean = false): JsonObject {
        rule.runOnUiThread { model.telemetry(true); model.play() }; rule.waitUntil(30_000) { model.state.value.runtime?.ready == true }
        eval("""(()=>{const mc=game.__mc,ap=mc.masaoJSSAppletEmulator,prior=mc.options.userJSCallback;window.phase6Physics={rows:[],done:false,n:0,phase:0,wait:0};
          mc.options.userJSCallback=function(){prior.apply(this,arguments);const p=phase6Physics,a=RuntimeTelemetry.lastState;if(!a)return;
            const yo=mc.mp.yuka_ride_id>=0&&mc.mp.yo?mc.mp.yo[mc.mp.yuka_ride_id]:null;
            const nativeFloor=(mc.mp.co_a||[]).filter(o=>o&&[100,110,115,116].includes(o.c)).slice(0,32).sort((l,r)=>Math.abs(l.x-a.x)-Math.abs(r.x-a.x))[0];
            const platform=yo?{kind:'JSS',x:yo.x,y:yo.y,condition:yo.con}:nativeFloor?{kind:'native-athletic',x:nativeFloor.x,y:nativeFloor.y,condition:nativeFloor.c}:null;
            const row={t:performance.now(),x:a.x,y:a.y,g:a.ground,c:a.c,frame:a.frame,vx:mc.mp.co_j.vx,vy:mc.mp.co_j.vy,abilities:a.abilities,ride:mc.mp.yuka_ride_id,
              athleticRide:mc.mp.j_a_id,platform:platform,relative:platform?{x:a.x-platform.x,y:a.y-platform.y}:null};
            if(p.phase===0){if(++p.wait>120){p.done=true;p.error='launch not grounded';mc.options.userJSCallback=prior;return}
              if(!$research&&a.ground!==1)return;p.rows.push(row);p.phase=1;if($direction!==0)RuntimeInput.dispatch($direction>0?39:37,true,'Synthetic');RuntimeInput.dispatch($jumpKey,true,'Synthetic');return}
            p.rows.push(row);p.n++;if(p.n===$hold)RuntimeInput.dispatch($jumpKey,false,'Synthetic');
            if((p.n>1&&a.ground===1)||p.n>=120||a.c>=200||a.y>1500){p.done=true;RuntimeInput.clear();mc.options.userJSCallback=prior}
          };return true})()""")
        rule.waitUntil(20_000) { eval("phase6Physics.done") == "true" }
        val encoded = MasaoAdapter.json.parseToJsonElement(eval("JSON.stringify(phase6Physics)")).jsonPrimitive.content
        return MasaoAdapter.json.parseToJsonElement(encoded).jsonObject
    }
    private fun fixture(name: String, row: Int = 25, direction: Int = 1, gap: Int = 2, height: Int = 0, width: Int = 60, terrain: String = "edge"): MasaoProject {
        val p = MasaoProject.blank("Phase6 Physics $name",120,30)
        val targetRow = row - height; val targetLeft = if (direction > 0) 41 + gap else 40 - gap - width
        val targetRight = targetLeft + width
        val rows = List(30) { y -> List(120) { x -> when {
            x == 40 && y == row - 1 -> TileCode.Number(65)
            terrain == "wall" && x == 43 && y in row-8 until row -> TileCode.Number(97)
            terrain == "ceiling" && y == row-3 -> TileCode.Number(97)
            terrain == "water" && x in 37..46 && y in row-8 until row -> TileCode.Number(52)
            terrain == "moving" && x == 40 && y == row -> TileCode.Number(75)
            terrain != "moving" && y == row && (terrain != "edge" || x == 40) -> TileCode.Number(97)
            terrain == "edge" && y == targetRow && x in targetLeft until targetRight -> TileCode.Number(97)
            else -> EMPTY
        } } }
        return p.replaceLayer(0,0,MapLayer(LayerKind.MAIN,rows)).copy(parameters=p.parameters+mapOf("time_max" to "0","game_speed" to "16","se_switch" to "2","jibun_left_shoki" to "8"))
    }
    @Test fun heldOutReachabilityMatrixValidatesMoreThanThreeEdgesAndExploresNarrowRejections() {
        data class Case(val name: String,val gap:Int=2,val height:Int=0,val width:Int=60,val direction:Int=1)
        val cases=listOf(Case("gap1",gap=1),Case("gap2"),Case("gap3",gap=3),Case("up1",height=1),Case("up2",gap=1,height=2),
            Case("down1",height=-1),Case("down2",height=-2),Case("left",direction=-1,width=38),Case("narrow1",width=1),Case("narrow2",width=2))
        var validated=0;val records=arrayListOf<JsonObject>()
        for(c in cases){val project=fixture(c.name,direction=c.direction,gap=c.gap,height=c.height,width=c.width)
            val launchPoint=TracePoint(40.5f,24.5f);val graph=Reachability.build(project.stages[0],0,PhysicsContext.from(project),launchPoint)
            val target=graph.platforms.firstOrNull { it.id!=graph.source && it.y==25-c.height }
            val edge=graph.edges.firstOrNull { it.source==graph.source && it.target==target?.id }
            val model=open(project)
            try {
                val before=model.state.value.workspace!!;val probe=launch(model,c.direction);assertNull(probe["error"])
                val rows=probe.getValue("rows").jsonArray;val last=rows.last().jsonObject
                val point=RuntimeCoordinateMapper.center(last.getValue("x").jsonPrimitive.float,last.getValue("y").jsonPrimitive.float)
                val foot=kotlin.math.floor(point.x-.03125f).toInt()
                val landed=last.getValue("g").jsonPrimitive.int==1 && target!=null && foot in target.left until target.right && kotlin.math.abs(point.y-(target.y-.5f))<.01f
                if(edge!=null){assertEquals(JumpInput.FromRest,edge.input);assertTrue("False positive ${c.name}: $point",landed);validated++}
                val id=model.state.value.runtime!!.plan!!.trace!!.id;rule.runOnUiThread { model.stopPlay() }
                rule.waitUntil(30_000){model.state.value.runtime==null && model.state.value.analysis.sessions.any { it.id==id }}
                val trace=model.state.value.analysis.sessions.single { it.id==id };assertEquals(ReplayCapability.FullInput,trace.replayCapability)
                val dataset=PhysicsLab.dataset(listOf(trace),GeometryRevision.capture(before.project),before.project)
                val cache=RuntimeEdgeCache();val cached=cache.observe(before.project,GeometryRevision.capture(before.project)[0],PhysicsContext.from(before.project),graph,dataset,listOf(trace))
                if (edge != null) assertTrue("Input dataset/cache missing ${c.name}: ${dataset.jumps.map { it.exclusion to it.inputEvidence?.reasons }}", cached.isNotEmpty())
                records+=buildJsonObject { put("case",c.name);put("accepted",edge!=null);put("landed",landed);put("status",if(edge!=null)"Validated" else "Unknown");put("cached",cached.size)
                    put("actual",JsonArray(listOf(JsonPrimitive(point.x),JsonPrimitive(point.y))));put("raw",probe) }
                println("PHASE6_EDGE case=${c.name} accepted=${edge!=null} landed=$landed cached=${cached.size} fitCandidates=${dataset.fitEligible}")
                assertEquals(before,model.state.value.workspace)
            } finally {clean(model)}
        }
        File(rule.activity.getExternalFilesDir(null),"phase6-reachability-results.json").writeText(JsonArray(records).toString())
        assertTrue("Only $validated validated edges",validated>3)
    }
    @Test fun standingHeldOutAndSeparateWallCeilingMovingWaterResearch() {
        val records=arrayListOf<JsonObject>()
        for(row in listOf(20,29))for(key in listOf(32,90))for(hold in listOf(1,5)){
            val name="standing-$row-$key-$hold";val p=fixture(name,row=row,terrain="flat");val model=open(p)
            try{val probe=launch(model,0,key,hold);assertNull(probe["error"]);val rows=probe.getValue("rows").jsonArray
                val observed=rows.mapIndexed { i,item -> val r=item.jsonObject;PredictionFrame(RuntimeCoordinateMapper.center(r.getValue("x").jsonPrimitive.float,r.getValue("y").jsonPrimitive.float),i) }
                val prediction=StandardJumpModel.predict(p.stages[0],PhysicsContext.from(p),JumpRequest(observed.first().point,JumpInput.Standing))
                assertTrue(prediction.complete);val error=PredictionValidation.error(prediction,observed,(rows.last().jsonObject.getValue("t").jsonPrimitive.double-rows.first().jsonObject.getValue("t").jsonPrimitive.double).toLong())
                assertEquals(0.0,error.landingXCells,0.0001);assertEquals(0.0,error.landingYCells,0.0001);assertEquals(0.0,error.heightCells,0.0001);assertEquals(0.0,error.trajectoryCells,0.0001)
                records+=buildJsonObject{put("case",name);put("group","held-out");put("raw",probe);put("trajectoryError",error.trajectoryCells);put("timeError",error.durationMs)}
                println("PHASE6_PHYSICS case=$name error=$error")
            }finally{clean(model)}
        }
        for(terrain in listOf("wall","ceiling","moving","water")){
            val p=fixture(terrain,terrain=terrain);val model=open(p)
            try{val probe=launch(model,if(terrain=="wall")1 else 0,research=terrain in setOf("moving","water"))
                val profile=when(terrain){"wall","ceiling"->PhysicsProfileId.WallCeiling;"moving"->PhysicsProfileId.MovingPlatform;else->PhysicsProfileId.Water}
                assertFalse(PhysicsProfiles.predict(profile,p.stages[0],PhysicsContext.from(p),JumpRequest(TracePoint(40.5f,24.5f))).complete)
                records+=buildJsonObject {put("case",terrain);put("group","research");put("prediction","UNKNOWN");put("raw",probe)}
                println("PHASE6_RESEARCH terrain=$terrain rows=${probe["rows"]?.jsonArray?.size} error=${probe["error"]}")
            }finally{clean(model)}
        }
        File(rule.activity.getExternalFilesDir(null),"phase6-physics-results.json").writeText(JsonArray(records).toString())
    }
}
