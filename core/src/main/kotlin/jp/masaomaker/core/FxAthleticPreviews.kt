package jp.masaomaker.core

import kotlinx.serialization.json.*

/** A native drawing recipe in placement-cell units. The bitmap always comes from the Project sheet. */
data class SpriteDrawing(val kind: String, val matrix: List<Float> = listOf(1f,0f,0f,1f,0f,0f),
    val frame: Int = -1, val width: Int = 1, val height: Int = 1, val mirror: Boolean = false,
    val args: List<Float> = emptyList(), val color: Int = 0xff000000.toInt(), val text: String = "") {
    fun point(x: Float,y: Float) = SpriteOffset(matrix[0]*x+matrix[2]*y+matrix[4],matrix[1]*x+matrix[3]*y+matrix[5])
    val bounds: SpriteBounds by lazy {
        val points = when {
            kind == "drawImage" -> listOf(point(0f,0f),point(width.toFloat(),0f),point(0f,height.toFloat()),point(width.toFloat(),height.toFloat()))
            kind.endsWith("Polygon") || kind == "drawLine" -> args.chunked(2).map { point(it[0],it[1]) }
            kind == "drawString" -> listOf(point(args[0],args[1]-.5f),point(args[0]+text.length*.25f,args[1]))
            else -> listOf(point(args[0],args[1]),point(args[0]+args[2],args[1]),point(args[0],args[1]+args[3]),point(args[0]+args[2],args[1]+args[3]))
        }
        SpriteBounds(points.minOf { it.x },points.minOf { it.y },points.maxOf { it.x },points.maxOf { it.y })
    }
}

/** All documented FX alternatives share setAthleticOnMap, including the two coin blocks. */
object FxAthleticPreviews {
    val keys = mapOf(75 to "ugokuyuka1_type",76 to "ugokuyuka2_type",77 to "ugokuyuka3_type",78 to "dossunsun_type",
        85 to "firebar1_type",86 to "firebar2_type",107 to "coin1_type",108 to "coin3_type",
        117 to "dokan1_type",118 to "dokan2_type",119 to "dokan3_type",120 to "dokan4_type")
    private val records by lazy {
        val data=FxAthleticPreviews::class.java.getResourceAsStream("/masao/athletic-previews.json")!!.bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        require(data.getValue("version").jsonPrimitive.int==1)
        data.getValue("records").jsonArray.associate { it.jsonObject.getValue("type").jsonPrimitive.int to it.jsonObject }
    }
    internal fun mapCode(type: Int) = when(type){in 1001..1249->type-1000;in 2..264->records[type]?.getValue("word")?.jsonPrimitive?.int?.coerceAtLeast(0) ?: 0;else->0}
    private fun color(role: String,rgba: List<Int>,parameters: Map<String,String>): Int {
        fun channel(name: String,default: Int)=parameters[name]?.toIntOrNull()?.coerceIn(0,255) ?: default
        val defaults=when(role) { "firebar1" -> listOf(255,0,0);"firebar2" -> listOf(255,192,0);else -> rgba }
        val channels=listOf("red","green","blue").mapIndexed { i,c ->
            val key=when(role){"firebar1","firebar2","grenade1","grenade2" -> "${role.dropLast(1)}_${c}${role.last()}";"mizunohadou" -> "mizunohadou_$c";else -> ""}
            channel(key,defaults[i])
        }
        return (rgba[3] shl 24) or (channels[0] shl 16) or (channels[1] shl 8) or channels[2]
    }
    fun apply(catalog: Array<SpritePreview?>,project: MasaoProject,stage: Int = 0) {
        if(project.runtimeFamily!=RuntimeFamily.FX)return
        keys.forEach { (code,key) ->
            val base=catalog.getOrNull(code) ?: return@forEach
            val type=project.parameters[key]?.toIntOrNull() ?: 1
            if(type in 1001..1249){
                val logical=type-1000
                val frame=when(logical){7->96;8->if(project.stages.size>=2 && stage+1>=project.stages.size)98 else 94;9->90;in 10..17->logical+20;31->0;else->logical}
                catalog[code]=base.copy(frame=frame,width=1,height=1,offsetX=0f,offsetY=0f,copies=emptyList(),firebar=0,motions=emptyList(),rotation=0,scale=1f,athleticType=type,containedItemFrame=null,
                    parameterDependencies=setOf(key),evidence="FX setAthleticOnMap: logical map chip $logical; MapSystem.setBank(0)")
                return@forEach
            }
            val record=records[type] ?: return@forEach // The original falls back to the placed part for unknown values.
            var drawings=record.getValue("drawings").jsonArray.map { value ->
                val r=value.jsonObject
                fun floats(name: String)=r[name]?.jsonArray?.map { it.jsonPrimitive.float }.orEmpty()
                val rgba=r.getValue("rgba").jsonArray.map { it.jsonPrimitive.int }
                SpriteDrawing(r.getValue("kind").jsonPrimitive.content,floats("matrix"),
                    frame=r["frame"]?.jsonPrimitive?.int ?: -1,width=r["width"]?.jsonPrimitive?.int ?: 1,height=r["height"]?.jsonPrimitive?.int ?: 1,
                    mirror=r["mirror"]?.jsonPrimitive?.boolean ?: false,args=floats("args"),
                    color=color(r.getValue("role").jsonPrimitive.content,rgba,project.parameters),text=r["text"]?.jsonPrimitive?.content.orEmpty())
            }
            if(type in 263..264 && project.parameters["layer_mode"]?.toIntOrNull()==1)drawings=listOf(SpriteDrawing("drawImage",frame=type-245))
            val motions=record.getValue("motions").jsonArray.map { value ->
                val r=value.jsonObject
                SpriteMotion(r.getValue("points").jsonArray.map { it.jsonPrimitive.float }.chunked(2).map { SpriteOffset(it[0],it[1]) },
                    closed=r.getValue("closed").jsonPrimitive.boolean,bidirectional=r.getValue("bidirectional").jsonPrimitive.boolean,absolute=true,
                    caption=when(type){in 205..244->"ON / OFF";135,136,153,154->"乗る・つかまると動く";else->""})
            }
            val root=drawings.any { it.kind=="drawImage" && it.frame==50 && it.matrix[4]==0f && it.matrix[5]==0f }
            val direction=if(!root)0 else if(type==18)2 else if(record.getValue("objects").jsonArray.firstOrNull()?.jsonObject?.get("vx")?.jsonPrimitive?.float?.let {it<0}==true)-1 else 1
            val preview=base.copy(frame=-1,width=1,height=1,offsetX=0f,offsetY=0f,copies=emptyList(),firebar=direction,rotation=0,scale=1f,
                drawings=drawings,athleticType=type,motions=if(type in setOf(4,5,8,9,10,15,16) && base.motions.isNotEmpty())base.motions else motions,containedItemFrame=null,parameterDependencies=setOf(key),
                evidence="FX MainProgram.setAthleticOnMap/aSet; native drawing recipe $type")
            catalog[code]=preview.copy(offsetX=preview.bounds.left,offsetY=preview.bounds.top)
        }
    }
}
