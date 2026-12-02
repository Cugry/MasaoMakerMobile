package jp.masaomaker

import android.graphics.*
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import jp.masaomaker.core.Camera
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class MotionGuidesDeviceTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private fun save(bitmap: Bitmap,name: String) {
        File(rule.activity.getExternalFilesDir(null),"motion-guides-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
    }
    @Test fun displayedRangesContainAndMatchOriginalRuntimeTrajectories() {
        val cases=Json.parseToJsonElement(instrumentation.context.assets.open("native-motion/trajectories.json").bufferedReader().use { it.readText() }).jsonArray
        for(item in cases) {
            val r=item.jsonObject;val family=RuntimeFamily.valueOf(r.getValue("family").jsonPrimitive.content)
            val code=r.getValue("code").jsonPrimitive.int
            val name=r.getValue("name").jsonPrimitive.content
            val blank=MasaoProject.blank(runtimeFamily=family)
            val p=blank.copy(parameters=blank.parameters+r.getValue("parameters").jsonObject.mapValues { it.value.jsonPrimitive.content })
            val preview=SpritePreviews.catalog(p)[code]!!
            val trajectories=r.getValue("trajectories").jsonArray
            assertEquals(name,trajectories.size,preview.motions.size)
            preview.motions.forEachIndexed { i,motion ->
                val source=trajectories[i].jsonObject
                val points=motion.points+listOf(if(i==0)SpriteOffset(preview.offsetX,preview.offsetY)else preview.copies[i-1])
                val minX=points.minOf { it.x }*32;val maxX=points.maxOf { it.x }*32
                val minY=points.minOf { it.y }*32;val maxY=points.maxOf { it.y }*32
                assertEquals("native minX $name",source.getValue("minX").jsonPrimitive.float,minX,.001f)
                assertEquals("native maxX $name",source.getValue("maxX").jsonPrimitive.float,maxX,.001f)
                assertEquals("native minY $name",source.getValue("minY").jsonPrimitive.float,minY,.001f)
                assertEquals("native maxY $name",source.getValue("maxY").jsonPrimitive.float,maxY,.001f)
                source.getValue("points").jsonArray.forEach { point ->
                    val xy=point.jsonObject;val x=xy.getValue("x").jsonPrimitive.float;val y=xy.getValue("y").jsonPrimitive.float
                    assertTrue("range contains native sample $name",x>=minX && x<=maxX && y>=minY && y<=maxY)
                }
            }
        }
        println("NATIVE_MOTION_RANGES fixtures=${cases.size} sampledFramesPerObject=700")
    }
    @Test fun arrowsOriginAndEditingPreviewsRemainVisibleAndDoNotChangePlacementCodes() {
        val vm=ViewModelProvider(rule.activity)[EditorViewModel::class.java]
        rule.waitUntil(20_000) { !vm.state.value.loading }
        val title="Motion guide ${System.nanoTime()}"
        rule.runOnUiThread { vm.create(title,60,30) }
        rule.waitUntil(20_000) { vm.state.value.workspace?.project?.title==title && "0-0" in vm.state.value.sprites }
        val id=vm.state.value.workspace!!.project.id
        try {
            rule.runOnUiThread {
                vm.execute(EditCommand.Tiles(0,0,listOf(CellChange(Cell(2,20),EMPTY,TileCode.Number(75)),
                    CellChange(Cell(5,20),EMPTY,TileCode.Number(76)),CellChange(Cell(10,13),EMPTY,TileCode.Number(78)),
                    CellChange(Cell(2,26),EMPTY,TileCode.Number(77)))))
                vm.camera(Camera(0f,10f,.65f))
            }
            rule.waitForIdle()
            instrumentation.uiAutomation.takeScreenshot()?.let { save(it,"phone-editor");it.recycle() }
            val original=vm.state.value.workspace!!
            rule.runOnUiThread {
                val density=rule.activity.resources.displayMetrics.density;val step=32*density
                val view=StageCanvasView(rule.activity).apply {
                    measure(View.MeasureSpec.makeMeasureSpec((step*6).toInt(),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec((step*6).toInt(),View.MeasureSpec.EXACTLY))
                    layout(0,0,(step*6).toInt(),(step*6).toInt())
                }
                val bitmap=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
                val p=MasaoProject.blank(width=60,height=30)
                val layer=p.stages[0].layers[0].patch(mapOf(Cell(4,20) to TileCode.Number(75)))
                val placed=Workspace(p.replaceLayer(0,0,layer),EditorSession(camera=Camera(4f,18f),showMinimap=false))
                fun red(x: Int,y: Int,width: Int=1,height: Int=1,minRed: Int=180): Int {
                    var count=0
                    for(py in y until y+height)for(px in x until x+width) {
                        val c=bitmap.getPixel(px,py)
                        if(Color.red(c)>minRed && Color.green(c)<145 && Color.blue(c)<145)count++
                    }
                    return count
                }
                fun draw(w: Workspace) { view.bind(w,vm.state.value.sprites);view.draw(Canvas(bitmap)) }
                val before=SnapshotCodec.encode(placed)
                draw(placed)
                assertTrue("motion from an offscreen initial sprite remains visible",red((step*1.65f).toInt(),(step*.8f).toInt(),(step*.2f).toInt(),(step*.4f).toInt())>10)
                assertTrue("placement-cell marker",red(0,(step*2).toInt(),step.toInt(),step.toInt())>10)
                save(bitmap,"offscreen-range")
                draw(placed.copy(session=placed.session.copy(hidden=setOf("0:0"))))
                assertEquals("hidden layer has no arrows",0,red(0,0,bitmap.width,bitmap.height))
                draw(placed.copy(session=placed.session.copy(opacity=mapOf("0:0" to 0f))))
                assertEquals("zero-opacity layer has no arrows",0,red(0,0,bitmap.width,bitmap.height))
                fun touch(action: Int,x: Float,y: Float) { MotionEvent.obtain(0,0,action,x,y,0).also { view.onTouchEvent(it);it.recycle() } }
                val blank=Workspace(p,EditorSession(camera=Camera(4f,18f),selected=TileCode.Number(78),tool=Tool.RECTANGLE,showMinimap=false))
                draw(blank);touch(MotionEvent.ACTION_DOWN,step*2.5f,step*1.5f);touch(MotionEvent.ACTION_MOVE,step*2.6f,step*1.6f);view.draw(Canvas(bitmap))
                assertTrue("rectangle preview red range",red((step*2.3f).toInt(),(step*3).toInt(),(step*.4f).toInt(),step.toInt())>10)
                save(bitmap,"rectangle-preview")
                touch(MotionEvent.ACTION_CANCEL,0f,0f)
                val move=placed.copy(session=placed.session.copy(tool=Tool.MOVE,selection=CellRect(4,20,1,1)))
                draw(move);touch(MotionEvent.ACTION_DOWN,step*.5f,step*2.5f);touch(MotionEvent.ACTION_MOVE,step*3.5f,step*2.5f);view.draw(Canvas(bitmap))
                // The move ghost deliberately uses alpha 140, so red blends to about R=147 on this background.
                assertTrue("move preview has its own arrow",red((step*4.65f).toInt(),(step*.8f).toInt(),(step*.2f).toInt(),(step*.4f).toInt(),minRed=100)>10)
                save(bitmap,"move-preview")
                touch(MotionEvent.ACTION_CANCEL,0f,0f)
                assertEquals("annotations do not mutate the project",before,SnapshotCodec.encode(placed))
                bitmap.recycle()
            }
            assertEquals(original.project.stages,vm.state.value.workspace!!.project.stages)
            println("MOTION_UI offscreen=true origin=true hidden=true opacity=true rectangle=true move=true mapUnchanged=true")
        } finally { rule.runOnUiThread { vm.back();vm.delete(id) } }
    }
}
