package jp.masaomaker.core

/** Representative images, never collision or runtime object definitions. */
data class SpritePreview(val frame: Int, val width: Int = 1, val height: Int = 1, val mirror: Boolean = false,
    val firebar: Int = 0, val evidence: String, val parameterDependencies: Set<String> = emptySet(),
    val containedItemFrame: Int? = null,
    val offsetX: Float = 0f, val offsetY: Float = 0f, val copies: List<SpriteOffset> = emptyList(),
    val rotation: Int = 0, val scale: Float = 1f,
    val minimumAnchorX: Float? = null, val maximumAnchorX: Float? = null,
    val firebarOuterColor: Int = 0xffff0000.toInt(), val firebarInnerColor: Int = 0xffffc000.toInt(),
    val motions: List<SpriteMotion> = emptyList(),
    val drawings: List<SpriteDrawing>? = null, val athleticType: Int? = null) {
    val renderWidth get() = if(drawings!=null) bounds.width else (if (rotation % 180 == 0) width else height) * scale
    val renderHeight get() = if(drawings!=null) bounds.height else (if (rotation % 180 == 0) height else width) * scale
    val bounds: SpriteBounds = drawings?.let { commands ->
        if(commands.isEmpty()) SpriteBounds(0f,0f,1f,1f) else SpriteBounds(commands.minOf { it.bounds.left },commands.minOf { it.bounds.top },commands.maxOf { it.bounds.right },commands.maxOf { it.bounds.bottom })
    } ?: SpriteBounds(
        minOf(offsetX, copies.minOfOrNull { it.x } ?: offsetX),
        minOf(offsetY, copies.minOfOrNull { it.y } ?: offsetY),
        maxOf(maxOf(offsetX, copies.maxOfOrNull { it.x } ?: offsetX) + renderWidth, if (firebar != 0) 156/32f else 0f),
        maxOf(offsetY, copies.maxOfOrNull { it.y } ?: offsetY) + renderHeight)
    val extendsCell get() = minimumAnchorX != null || bounds.left < 0 || bounds.top < 0 || bounds.right > 1 || bounds.bottom > 1
    /** Editor annotations can remain visible after the initial sprite has left the viewport. */
    val editorBounds = if (motions.isEmpty()) bounds else SpriteBounds(
        minOf(0f,bounds.left,motions.minOf { motion -> motion.points.minOf { it.x } }),
        minOf(0f,bounds.top,motions.minOf { motion -> motion.points.minOf { it.y } }),
        maxOf(1f,bounds.right,motions.maxOf { motion -> motion.points.maxOf { it.x } + if(motion.absolute)0f else renderWidth }),
        maxOf(1f,bounds.bottom,motions.maxOf { motion -> motion.points.maxOf { it.y } + if(motion.absolute)0f else renderHeight }))
    fun anchorShift(cellX: Int): Float {
        // Native spawn uses if / else-if, including when a small stage has reversed limits.
        val x = cellX.toFloat()
        return (if (minimumAnchorX != null && x < minimumAnchorX) minimumAnchorX
            else if (maximumAnchorX != null && x > maximumAnchorX) maximumAnchorX else x) - x
    }
}
data class SpriteOffset(val x: Float, val y: Float)
/** Top-left sprite positions in placement-cell units; editor-only motion annotation. */
data class SpriteMotion(val points: List<SpriteOffset>, val closed: Boolean = false, val bidirectional: Boolean = true,
    val absolute: Boolean = false, val caption: String = "")
data class SpriteBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
}
object SpritePreviews {
    // The contained item is drawn first; the question block is translucent above it.
    const val ITEM_BLOCK_ALPHA = .3f
    const val ITEM_ICON_INSET = .1f
    private val additional = mapOf(
        91 to SpritePreview(35, evidence = "MapSystem.ts:setBank(0) remaps logical15 to source35; MainProgram.ts:initStage setBank(0)"),
        93 to SpritePreview(30, evidence = "MapSystem.ts:setBank(0) remaps logical10 to source30; MainProgram.ts:initStage setBank(0)"),
        56 to SpritePreview(94, evidence = "MapSystem.ts:drawMap/drawMapBG star uses94/95 or final-stage98/99"),
        57 to SpritePreview(90, evidence = "MapSystem.ts:drawMap/drawMapBG coin uses90 + g_ac2"),
        55 to SpritePreview(96, evidence = "MapSystem.ts:drawMap/drawMapBG candle uses frame96 + g_ac2%2"),
        1002 to SpritePreview(180, 3, evidence = "MainProgram.ts:setChipValue1002 -> setAthleticOnMap2 -> aSet500; drawGamescreenJSS.ts:drawA500 frame180x3"),
        1003 to SpritePreview(180, 3, evidence = "MainProgram.ts:setChipValue1003 -> setAthleticOnMap3 -> aSet510; drawGamescreenJSS.ts:drawA500 frame180x3"),
        // MainProgram.setChipValue -> hSet/mSet item c2; mMove draws 42+c2 (1UP uses 59).
        109 to SpritePreview(40, evidence = "MainProgram.ts:setChipValue 109; mSet 2100; mMove pt42", containedItemFrame = 42),
        110 to SpritePreview(40, evidence = "MainProgram.ts:setChipValue 110; mSet 2110; mMove pt43", containedItemFrame = 43),
        111 to SpritePreview(40, evidence = "MainProgram.ts:setChipValue 111; mSet 2120; mMove pt44", containedItemFrame = 44),
        112 to SpritePreview(40, evidence = "MainProgram.ts:setChipValue 112; mSet 2130; mMove pt45", containedItemFrame = 45),
        113 to SpritePreview(40, evidence = "MainProgram.ts:setChipValue 113; mSet 2140; mMove pt46", containedItemFrame = 46),
        114 to SpritePreview(40, evidence = "MainProgram.ts:setChipValue 114; mSet 2150; mMove pt47", containedItemFrame = 47),
        115 to SpritePreview(40, evidence = "MainProgram.ts:setChipValue 115; mSet 2160; mMove pt48", containedItemFrame = 48),
        116 to SpritePreview(40, evidence = "MainProgram.ts:setChipValue 116; mSet 2170; mMove pt49", containedItemFrame = 49),
        121 to SpritePreview(40, evidence = "MainProgram.ts:setChipValue 121; mSet 2180; mMove pt59", containedItemFrame = 59),
        75 to SpritePreview(190, 3, evidence = "drawGamescreenJSS.ts:drawA pt100; MainProgram.ts:aSet c100"),
        76 to SpritePreview(190, 3, evidence = "drawGamescreenJSS.ts:drawA pt100; MainProgram.ts:aSet c110"),
        77 to SpritePreview(190, 3, evidence = "drawGamescreenJSS.ts:drawA pt100; MainProgram.ts:aSet c115/116"),
        78 to SpritePreview(183, 3, 2, evidence = "drawGamescreenJSS.ts:drawA pt400"),
        83 to SpritePreview(186, 2, 2, evidence = "drawGamescreenJSS.ts:drawBoss PATTERN_BOSS1_LEFT"),
        84 to SpritePreview(188, 2, 2, evidence = "drawGamescreenJSS.ts:drawBoss PATTERN_BOSS2_LEFT"),
        85 to SpritePreview(50, firebar = -1, evidence = "MainProgram.ts:setChipValue U word1=50; drawGamescreenJSS.ts:drawA pt1100 polygon"),
        86 to SpritePreview(50, firebar = 1, evidence = "MainProgram.ts:setChipValue V word1=50; drawGamescreenJSS.ts:drawA pt1100 polygon"),
        89 to SpritePreview(76, 2, 2, evidence = "drawGamescreenJSS.ts:drawA pt200"),
        90 to SpritePreview(238, 2, 2, evidence = "drawGamescreenJSS.ts:drawBoss PATTERN_BOSS3_LEFT"),
        117 to SpritePreview(60, 2, evidence = "MainProgram.ts:aSet c300; drawGamescreenJSS.ts:drawDokan id0"),
        118 to SpritePreview(62, 2, evidence = "MainProgram.ts:aSet c310; drawGamescreenJSS.ts:drawDokan id1"),
        119 to SpritePreview(64, 2, evidence = "MainProgram.ts:aSet c320; drawGamescreenJSS.ts:drawDokan id2"),
        120 to SpritePreview(66, 2, evidence = "MainProgram.ts:aSet c330; drawGamescreenJSS.ts:drawDokan id3"),
        43 to SpritePreview(36, evidence = "MainProgram.ts:aSet c80 -> c3=1; drawA pt800 frame35+c3"),
        45 to SpritePreview(37, evidence = "MainProgram.ts:aSet c81 -> c3=2; drawA pt800 frame35+c3"),
        42 to SpritePreview(38, evidence = "MainProgram.ts:aSet c82 -> c3=3; drawA pt800 frame35+c3"),
        47 to SpritePreview(39, evidence = "MainProgram.ts:aSet c83 -> c3=4; drawA pt800 frame35+c3")
    )
    val standard: Map<Int, SpritePreview> by lazy { Parts.main.associate { part ->
        val code = (part.tile as TileCode.Number).value
        code to (additional[code] ?: SpritePreview(requireNotNull(part.sprite), evidence = "MainProgram.ts:setChipValue; EnemyController.ts:representative pt"))
    } }
    fun catalog(project: MasaoProject, stage: Int = 0): Array<SpritePreview?> = if (project.runtimeFamily == RuntimeFamily.V28) V28Parts.catalog(project, stage) else arrayOfNulls<SpritePreview>(maxOf(256, standard.keys.max() + 1)).apply {
        standard.forEach { (code, preview) -> this[code] = preview }
        this[56] = this[56]?.copy(frame = if (project.stages.size >= 2 && stage + 1 >= project.stages.size) 98 else 94)
        // Unknown Athletic values deliberately keep the representative, with dependencies exposed in coverage.
        mapOf(75 to "ugokuyuka1_type", 76 to "ugokuyuka2_type", 77 to "ugokuyuka3_type", 78 to "dossunsun_type", 85 to "firebar1_type", 86 to "firebar2_type", 117 to "dokan1_type", 118 to "dokan2_type", 119 to "dokan3_type", 120 to "dokan4_type").forEach { (code, key) ->
            this[code] = this[code]?.copy(parameterDependencies = setOf(key))
        }
        this[52] = this[52]?.copy(parameterDependencies = setOf("water_clear_switch", "water_clear_level"))
        this[65] = this[65]?.copy(parameterDependencies = setOf("j_tokugi", "view_move_type"))
        this[65] = this[65]?.copy(mirror = project.parameters["view_move_type"] != "2", evidence = "MainProgram.ts:4330 muki=1,4407 view_move_type=2 -> muki=0; GameGraphicsForApplet.ts:drawPT mirror bank")
        SpritePlacements.apply(this, project, stage)
    }
}
