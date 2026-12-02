package jp.masaomaker

import android.content.Context
import jp.masaomaker.core.MasaoProject
import java.io.File

object SpriteFiles {
    fun layer(context: Context, project: MasaoProject, stage: Int, layer: Int) =
        File(context.filesDir, "sprites/${project.id}-${project.stages[stage].layers[layer].editorAsset?.let(project::assetFilename) ?: "$stage-$layer.png"}")
    fun asset(context: Context, project: MasaoProject, key: String) = File(context.filesDir, "sprites/${project.id}-${project.assetFilename(key)}")
}

