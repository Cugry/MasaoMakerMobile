package jp.masaomaker.core

import kotlinx.serialization.json.*

/** Editor image references only. Map cells and standard gameplay settings are preserved. */
data class LayerImageReference(val asset: String?, val source: JsonElement?, val standard: Boolean = false) {
    init { require(asset == null || asset.matches(Regex("[A-Za-z0-9-]{1,80}"))) }
    fun apply(layer: MapLayer) = layer.copy(editorAsset = asset, useDefaultSprite = standard,
        extra = JsonObject(layer.extra.toMutableMap().apply { if (source == null) remove("src") else put("src", source) }))
    companion object { fun from(layer: MapLayer) = LayerImageReference(layer.editorAsset, layer.extra["src"], layer.useDefaultSprite) }
}
data class LayerImageChange(val stage: Int, val layer: Int, val before: LayerImageReference, val after: LayerImageReference)
object ImageResets {
    fun layer(project: MasaoProject, stage: Int, index: Int): EditCommand.Images? {
        val layer = project.stages[stage].layers[index]
        if (layer.kind == LayerKind.MAPCHIP && project.runtimeProfile.feature(RuntimeFeature.BackgroundLayer) != Capability.Supported) return null
        val before = LayerImageReference.from(layer)
        val after = LayerImageReference(null, JsonPrimitive(if (layer.kind == LayerKind.MAIN) "pattern.gif" else "mapchip.gif"), true)
        return if (before == after) null else EditCommand.Images(listOf(LayerImageChange(stage, index, before, after)))
    }
    fun background(project: MasaoProject): EditCommand.Images? {
        val fields = project.runtimeProfile.parameterCatalog.filter { it.key.startsWith("filename_") && it.key !in setOf("filename_pattern", "filename_mapchip") &&
            it.defaultValue.endsWith(".gif", true) }
        val params = fields.mapNotNull { field -> project.parameters[field.key]?.takeIf { it != field.defaultValue }?.let { EditCommand.Parameter(field.key, it, field.defaultValue) } }
        // Keep imports still used by layer sheets or image parameters outside this reset.
        val resetKeys = fields.map { it.key }.toSet()
        val retained = project.stages.flatMap { it.layers }.filter { !it.useDefaultSprite }.mapNotNull { it.extra["src"]?.jsonPrimitive?.content }.toSet() +
            project.parameters.filterKeys { it.startsWith("filename_") && it !in resetKeys }.values
        val afterAssets = project.localAssets.filterKeys { it in retained }
        return if (params.isEmpty() && afterAssets == project.localAssets) null
            else EditCommand.Images(parameters = params, beforeAssets = project.localAssets, afterAssets = afterAssets)
    }
}
