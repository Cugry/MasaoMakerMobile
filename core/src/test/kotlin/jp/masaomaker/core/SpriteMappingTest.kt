package jp.masaomaker.core

import org.junit.Assert.*
import org.junit.Test

class SpriteMappingTest {
    @Test fun runtimeBankAndAnimatedMapSpritesUseActualSheetFrames() {
        val p = MasaoProject.blank()
        val frames = mapOf(91 to 35, 93 to 30, 56 to 94, 57 to 90, 55 to 96)
        frames.forEach { (code, frame) ->
            assertEquals(frame, SpritePreviews.catalog(p)[code]!!.frame)
            assertEquals(frame, Parts.sprite(p, TileCode.Number(code)))
        }
        val stages = p.copy(stages = listOf(p.stages[0], p.stages[0]))
        assertEquals(94, SpritePreviews.catalog(stages, 0)[56]!!.frame)
        assertEquals(98, SpritePreviews.catalog(stages, 1)[56]!!.frame)
        assertEquals(35, SpritePreviews.catalog(stages, 1)[91]!!.frame)
    }
}
