package jp.masaomaker.core

/** Independent mapping: Sources_v28/mapsMakeStageData, tMove, drawGamescreen and MapSystem. */
object V28Parts {
    private const val SOURCE = "Sources_v28/MainProgram.js:mapsMakeStageData,tMove; drawGamescreen.js; MapSystem.js:drawMapScroll"
    val previews: Map<Int, SpritePreview> by lazy {
        val frames = mutableMapOf(65 to 100, 55 to 96, 56 to 94, 57 to 90, 122 to 69,
            66 to 140, 67 to 140, 68 to 140, 69 to 143, 70 to 150, 71 to 152, 72 to 147, 73 to 147, 74 to 147,
            75 to 190, 76 to 190, 77 to 190, 78 to 183, 79 to 154, 80 to 158, 81 to 160, 82 to 164,
            83 to 186, 84 to 188, 85 to 50, 86 to 50, 87 to 166, 88 to 167, 89 to 76, 90 to 238,
            117 to 60, 118 to 62, 119 to 64, 120 to 66, 43 to 36, 45 to 37, 42 to 38, 47 to 39)
        (49..54).forEach { frames[it] = it - 48 }; (97..106).forEach { frames[it] = it - 77 }
        (107..116).forEach { frames[it] = 40 }; frames[121] = 40
        frames.mapValues { (code, frame) -> SpritePreview(frame,
            width = when (code) { 75,76,77,78 -> 3; 83,84,89,90,117,118,119,120 -> 2; else -> 1 },
            height = if (code in setOf(78,83,84,89,90)) 2 else 1,
            mirror = code == 65, firebar = if (code == 85) -1 else if (code == 86) 1 else 0,
            evidence = SOURCE, containedItemFrame = if (code in 109..116) code - 67 else if (code == 121) 59 else null)
        }
    }
    val parts by lazy { Parts.main.filter { (it.tile as TileCode.Number).value in RuntimeCatalog.v28Codes }.map { part ->
        val code = (part.tile as TileCode.Number).value
        part.copy(sprite = previews[code]?.frame, description = "Version 2.8 原本配置コード ${Parts.label(part.tile)}。動作は2.8のparamに従います。", parameters = part.parameters.filter { RuntimeProfiles.v28.parameter(it) == Capability.Supported })
    } }
    fun catalog(project: MasaoProject, stage: Int): Array<SpritePreview?> = arrayOfNulls<SpritePreview>(256).apply {
        previews.forEach { (code, preview) -> this[code] = preview }
        this[56] = this[56]?.copy(frame = if ((project.parameters["stage_max"]?.toIntOrNull() ?: project.stages.size) >= 2 && stage + 1 >= (project.parameters["stage_max"]?.toIntOrNull() ?: project.stages.size)) 98 else 94)
        SpritePlacements.apply(this, project, stage)
    }
}
