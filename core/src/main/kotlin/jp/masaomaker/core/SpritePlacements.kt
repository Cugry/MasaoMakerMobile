package jp.masaomaker.core

/** Initial drawing footprints only. No map, collision, input or physics changes.
 * Both sources independently agree on these aSet/tSet offsets:
 * FX MainProgram.ts:setChipValue,aSet / drawGamescreenJSS.ts:drawA,drawBoss,drawDokan;
 * V28 MainProgram.js:mapsMakeStageData,aSet / drawGamescreen.js:drawA,drawBoss.
 */
internal object SpritePlacements {
    private val athleticKeys = mapOf(75 to "ugokuyuka1_type", 76 to "ugokuyuka2_type", 77 to "ugokuyuka3_type",
        78 to "dossunsun_type", 85 to "firebar1_type", 86 to "firebar2_type",
        117 to "dokan1_type", 118 to "dokan2_type", 119 to "dokan3_type", 120 to "dokan4_type")
    fun apply(catalog: Array<SpritePreview?>, project: MasaoProject, stage: Int) {
        fun change(code: Int, transform: (SpritePreview) -> SpritePreview) {
            catalog.getOrNull(code)?.let { catalog[code] = transform(it) }
        }
        change(68) { it.copy(copies = listOf(SpriteOffset(75/32f,0f), SpriteOffset(150/32f,0f))) }
        change(74) { it.copy(copies = listOf(SpriteOffset(80/32f,-40/32f), SpriteOffset(140/32f,38/32f))) }
        change(75) { it.copy(offsetX = 8/32f, offsetY = -212/32f) }
        change(76) { it.copy(offsetX = 208/32f, offsetY = 9/32f) }
        change(77) { it.copy(offsetX = 208/32f, offsetY = 9/32f, copies = listOf(SpriteOffset(320/32f,9/32f))) }
        change(78) { it.copy(offsetX = -1f) }
        change(87) { it.copy(offsetY = if (project.runtimeFamily == RuntimeFamily.V28 ||
            ((project.parameters["taiking_attack"]?.toIntOrNull() ?: 1) !in 2..5 && (project.parameters["j_tokugi"]?.toIntOrNull() ?: 1) !in 14..15)) -.5f else 0f) }
        fun fireColor(index: Int): Int {
            fun channel(name: String, default: Int)=(project.parameters["firebar_${name}$index"]?.toIntOrNull() ?: default).coerceIn(0,255)
            return (255 shl 24) or (channel("red",255) shl 16) or (channel("green",if(index==1)0 else 192) shl 8) or channel("blue",0)
        }
        for (code in listOf(85,86)) change(code) { it.copy(firebarOuterColor=fireColor(1),firebarInnerColor=fireColor(2)) }
        val fx = project.runtimeFamily == RuntimeFamily.FX
        val screenWidth = if (fx && project.parameters["mcs_screen_size"] == "1") 640 else 512
        val stageWidth = if (fx) project.stages[stage].width else 180
        for (code in listOf(83,84,90)) change(code) { it.copy(offsetX = -.5f + if (fx && project.parameters["boss_destroy_type"] == "2") 5f else 0f,
            offsetY = -1f, minimumAnchorX = (screenWidth - 64)/32f - 1, maximumAnchorX = stageWidth - 4f) }
        athleticKeys.forEach { (code,key) ->
            if (!fx && code !in 75..77) return@forEach
            val type = project.parameters[key]?.toIntOrNull() ?: 1
            if (type >= 2) change(code) { base -> athletic(base,type,fx) ?: base }
        }
        SpriteMotionGuides.apply(catalog,project)
        FxAthleticPreviews.apply(catalog,project,stage)
    }
    private fun athletic(base: SpritePreview, type: Int, fx: Boolean): SpritePreview? {
        fun image(frame: Int, width: Int = 1, height: Int = 1, x: Float = 0f, y: Float = 0f,
                  rotation: Int = 0, scale: Float = 1f) = base.copy(frame=frame,width=width,height=height,
            offsetX=x,offsetY=y,copies=emptyList(),firebar=0,rotation=rotation,scale=scale,
            minimumAnchorX=null,maximumAnchorX=null,containedItemFrame=null,
            evidence=base.evidence+"; native athletic type $type initial aSet geometry")
        return when {
            type == 2 || type == 3 -> image(180,3)
            type == 4 || type == 5 -> image(190,3,x=8/32f)
            type == 6 || (fx && type == 62) -> image(188,2,2)
            type == 7 -> image(32)
            fx && (type in 8..17 || type in 53..55 || type in 146..150) -> image(183,3,2,-1f)
            fx && type in 96..99 -> {
                val scale=if(type<=97)1.5f else 2.5f
                image(183,3,2,.5f-1.5f*scale,.5f-scale,scale=scale)
            }
            fx && type in 173..180 -> image(60+(type-173)%4*2,2,rotation=180)
            fx && type in 183..186 -> image(60+(type-183)*2,2,rotation=-90)
            fx && type in 187..190 -> image(60+(type-187)*2,2,rotation=90)
            fx && type in 205..210 -> image(190,3,x=.25f,y=.25f)
            else -> null
        }
    }
}
