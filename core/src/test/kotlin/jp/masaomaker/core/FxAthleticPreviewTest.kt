package jp.masaomaker.core

import org.junit.Assert.*
import org.junit.Test

class FxAthleticPreviewTest {
    @Test fun sharedAlternativesCoverEverySettingIncludingCoinBlocksAndPreserveUnknownValues() {
        val p=MasaoProject.blank()
        for(type in listOf(2,19,25,67,98,123,183,205,237,263)) {
            val configured=p.copy(parameters=p.parameters+FxAthleticPreviews.keys.values.associateWith { type.toString() })
            val catalog=SpritePreviews.catalog(configured)
            val expected=catalog[75]!!
            FxAthleticPreviews.keys.forEach { (code,key) ->
                assertEquals("$key type $type",expected.drawings,catalog[code]!!.drawings)
                assertEquals(expected.bounds,catalog[code]!!.bounds)
                assertEquals(type,catalog[code]!!.athleticType)
            }
            assertEquals(configured.parameters,MasaoAdapter.import(RuntimeExport.json(configured)).parameters)
        }
        val base=SpritePreviews.catalog(p)
        for(value in listOf("1","0","-1","265","1000","1250","2147483647")) {
            val configured=p.copy(parameters=p.parameters+FxAthleticPreviews.keys.values.associateWith { value })
            FxAthleticPreviews.keys.keys.forEach { code ->
                assertEquals("fallback $code=$value",base[code]!!.bounds,SpritePreviews.catalog(configured)[code]!!.bounds)
                assertEquals(base[code]!!.frame,SpritePreviews.catalog(configured)[code]!!.frame)
            }
        }
        for((type,frame) in mapOf(1007 to 96,1008 to 94,1009 to 90,1010 to 30,1015 to 35,1031 to 0,1249 to 249)) {
            assertEquals(frame,SpritePreviews.catalog(p.copy(parameters=p.parameters+mapOf("coin1_type" to "$type")))[107]!!.frame)
        }
        val v28=MasaoProject.blank(runtimeFamily=RuntimeFamily.V28)
        assertNull(SpritePreviews.catalog(v28.copy(parameters=v28.parameters+mapOf("dossunsun_type" to "98")))[78]!!.drawings)
    }
    @Test fun wallBoundMotionUsesPlacementTerrainAndRebuildsAfterTerrainEdit() {
        var p=MasaoProject.blank(width=40,height=30).copy(parameters=mapOf("coin3_type" to "53"))
        val changes=mutableMapOf(Cell(10,6) to TileCode.Number(108))
        for(x in 9..11){changes[Cell(x,4)]=TileCode.Number(97);changes[Cell(x,12)]=TileCode.Number(107)}
        p=p.replaceLayer(0,0,p.stages[0].layers[0].patch(changes))
        fun range(project: MasaoProject): List<Float> {
            val catalog=SpritePreviews.catalog(project)
            return FxAthleticMotionResolver(project,0,catalog).resolve(108,10,6)!!.motions.single().points.map { it.y }
        }
        assertEquals(listOf(0f,5f),range(p))
        val control=p.copy(parameters=mapOf("coin3_type" to "100")).let {it.replaceLayer(0,0,it.stages[0].layers[0].patch(mapOf(Cell(9,6) to TileCode.Number(98))))}
        val catalog=SpritePreviews.catalog(control)
        assertEquals("scroll trigger inherits adjacent terrain art",21,FxAthleticMotionResolver(control,0,catalog).resolve(108,10,6)!!.drawings!!.single().frame)
        val moved=changes.filterKeys { it.y==12 }.mapValues { EMPTY }+ (9..11).associate { Cell(it,14) to TileCode.Number(97) }
        val edited=p.replaceLayer(0,0,p.stages[0].layers[0].patch(moved))
        assertEquals(listOf(0f,7f),range(edited))
        assertEquals(listOf(0f,5f),range(p))
    }
}
