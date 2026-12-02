package jp.masaomaker.core

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlinx.serialization.json.JsonPrimitive

/** Fixed native motion ranges. FX/V28 aSet + aMove; checked against native-motion-probe.cjs.
 * Endpoints include the acceleration/deceleration overshoot, not just c3/c4 reversal thresholds.
 */
internal object SpriteMotionGuides {
    fun apply(catalog: Array<SpritePreview?>, project: MasaoProject) {
        val fx=project.runtimeFamily==RuntimeFamily.FX
        val narrow=fx && project.parameters["j_tokugi"]?.toIntOrNull() in setOf(10,12,13)
        val legacyRounding=(project.runtimeExtra["bc-use-rounddown"] as? JsonPrimitive)?.content=="true"
        fun rounded(value: Double)=if(legacyRounding)value.toInt().toFloat() else floor(value).toFloat()
        fun line(x1: Int,y1: Int,x2: Int,y2: Int)=SpriteMotion(listOf(SpriteOffset(x1/32f,y1/32f),SpriteOffset(x2/32f,y2/32f)))
        val keys=mapOf(75 to "ugokuyuka1_type",76 to "ugokuyuka2_type",77 to "ugokuyuka3_type",78 to "dossunsun_type")
        keys.forEach { (code,key) ->
            val base=catalog.getOrNull(code) ?: return@forEach
            val type=if(!fx && code==78) 1 else project.parameters[key]?.toIntOrNull() ?: 1
            val motions=when {
                type<=1 -> when(code) {
                    75 -> listOf(line(8,-222,8,13))
                    76 -> listOf(if(narrow)line(1,9,208,9)else line(-5,9,211,9))
                    77 -> listOf(if(narrow)line(1,9,208,9)else line(-5,9,211,9),
                        if(narrow)line(320,9,527,9)else line(317,9,533,9))
                    else -> listOf(line(-32,0,-32,128))
                }
                type==4 || type==5 -> listOf(SpriteMotion((0 until 180).map { step ->
                    // Same angle increments and integer rounding as the native orbit.
                    val degrees=if(type==4)step*2 else (360-step*2)%360
                    val angle=degrees*3.14/180
                    SpriteOffset((136+rounded(cos(angle)*126))/32f,(9+rounded(-sin(angle)*126))/32f)
                },closed=true,bidirectional=false))
                fx && type==8 -> listOf(line(-32,-128,-32,0))
                fx && type==9 -> listOf(line(-192,0,-32,0))
                fx && type==10 -> listOf(line(-32,0,128,0))
                fx && type==15 -> listOf(line(-32,-128,-32,128))
                fx && type==16 -> listOf(line(-192,0,128,0))
                else -> emptyList()
            }
            catalog[code]=base.copy(motions=motions)
        }
    }
}
