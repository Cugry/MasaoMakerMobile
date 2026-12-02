package jp.masaomaker

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import jp.masaomaker.core.LayerKind
import jp.masaomaker.core.MapLayer
import jp.masaomaker.core.MasaoProject
import jp.masaomaker.core.runtimeProfile
import kotlinx.serialization.json.JsonPrimitive

/** Called on the FIFO storage worker; each bundled sheet is decoded once and shared by layers. */
class StandardSprites(private val assets: AssetManager) {
    private val images = mutableMapOf<String, Bitmap>()

    fun forLayer(project: MasaoProject, layer: MapLayer): Bitmap? {
        val filename = reference(project, layer)
        val standard = filename.removePrefix("./")
        // A custom or remote reference requires its own import, even if its basename matches.
        if (standard !in if (layer.kind == LayerKind.MAIN) setOf("pattern.gif", "pattern_pc3.gif") else setOf("mapchip.gif")) return null
        if (standard !in project.runtimeProfile.bundledAssets) return null
        val path = project.runtimeProfile.assetPath(standard)
        return images.getOrPut(path) {
            assets.open(path).use { BitmapFactory.decodeStream(it) }
                ?: error("標準素材を読めません: $standard")
        }
    }

    companion object {
        fun reference(project: MasaoProject, layer: MapLayer): String {
            val parameter = if (layer.kind == LayerKind.MAIN) "filename_pattern" else "filename_mapchip"
            val default = if (layer.kind == LayerKind.MAIN) "pattern.gif" else "mapchip.gif"
            return if (layer.useDefaultSprite) default else (layer.extra["src"] as? JsonPrimitive)?.content ?: project.parameters[parameter] ?: default
        }

        fun references(project: MasaoProject) = project.stages.map { stage ->
            stage.layers.map { layer -> listOf(layer.kind, reference(project, layer), layer.editorAsset, layer.useDefaultSprite) }
        }
    }
}
