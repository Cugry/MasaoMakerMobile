package jp.masaomaker.core

import kotlinx.serialization.json.*
import java.util.UUID

data class RepairedAsset(val project: MasaoProject, val key: String?, val format: String?, val bytes: ByteArray?)
object AssetRepair {
    fun replace(project: MasaoProject, reference: String, bytes: ByteArray, sourceUrl: String? = null): RepairedAsset {
        require(bytes.size <= 8 * 1024 * 1024)
        val format = ImportedAssetFormats.detect(bytes) ?: error("画像またはWAV / MP3 / Oggを選択してください")
        sourceUrl?.let(RemoteUrlPolicy::parse)
        val audio = format in StandardSounds.mimeTypes
        val audioReference = reference.substringAfterLast('.').lowercase() in setOf("au", "wav", "mp3", "ogg") || project.parameters.any { (k,v) -> (k.startsWith("filename_se_") || k.startsWith("filename_fx_")) && v.substringBeforeLast('.') == reference.substringBeforeLast('.') }
        require(audio == audioReference) { "画像参照には画像、音声参照には音声を選択してください" }
        val key = UUID.randomUUID().toString(); val name = "repaired-$key.$format"
        val mappings = linkedMapOf(reference to name); val aliases = project.localAssets.toMutableMap()
        if (audio) {
            val stem = reference.substringBeforeLast('.', reference); val newStem = name.substringBeforeLast('.')
            project.parameters.filterKeys { it.startsWith("filename_se_") || it.startsWith("filename_fx_") }.values
                .filter { it.substringBeforeLast('.', it) == stem }.forEach { mappings[it] = "$newStem.${it.substringAfterLast('.', "au")}" }
            listOf("wav", "mp3", "ogg").forEach { ext -> project.localAssets["$stem.$ext"]?.let { aliases["$newStem.$ext"] = it } }
        }
        aliases[name] = key
        val updated = AssetReferences.project(project, mappings).copy(localAssets = aliases, assetFormats = project.assetFormats + (key to format), modifiedAt = System.currentTimeMillis())
        val layers = updated.stages.mapIndexed { si, stage -> stage.copy(layers = stage.layers.mapIndexed { li, layer ->
            if (layerReference(project, si, li) == reference && !audio) layer.copy(editorAsset = key, useDefaultSprite = false) else layer
        }) }
        return RepairedAsset(record(updated.copy(stages = layers), reference, name, ProjectArchive.sha256(bytes.inputStream()), sourceUrl, "Replacement"), key, format, bytes)
    }
    fun standard(project: MasaoProject, reference: String, standardName: String, sha256: String): RepairedAsset {
        require(standardName in OriginalRuntimeCompatibilityValidator.standardAssets && standardName != "CanvasMasao.js" && !standardName.endsWith(".au"))
        require(sha256.matches(Regex("[0-9a-fA-F]{64}")))
        val mappings = linkedMapOf(reference to standardName)
        if (standardName.substringAfterLast('.') in StandardSounds.mimeTypes) {
            val stem = reference.substringBeforeLast('.'); val target = standardName.substringBeforeLast('.')
            project.parameters.filterKeys { it.startsWith("filename_se_") || it.startsWith("filename_fx_") }.values.filter { it.substringBeforeLast('.') == stem }.forEach { mappings[it] = "$target.au" }
        }
        val updated = AssetReferences.project(project, mappings).copy(modifiedAt = System.currentTimeMillis(),
            localAssets = project.localAssets - mappings.keys)
        val layers = updated.stages.mapIndexed { si, stage -> stage.copy(layers = stage.layers.mapIndexed { li, layer ->
            if (layerReference(project, si, li) == reference) layer.copy(editorAsset = null, useDefaultSprite = false) else layer
        }) }
        return RepairedAsset(record(updated.copy(stages = layers), reference, standardName, sha256.lowercase(), null, "Standard replacement; original appearance/audio differs"), null, null, null)
    }
    private fun layerReference(project: MasaoProject, si: Int, li: Int): String {
        val layer = project.stages[si].layers[li]
        return layer.extra["src"]?.jsonPrimitive?.content ?: project.parameters[if (layer.kind == LayerKind.MAIN) "filename_pattern" else "filename_mapchip"] ?: if (layer.kind == LayerKind.MAIN) "pattern.gif" else "mapchip.gif"
    }
    private fun record(project: MasaoProject, original: String, replacement: String, hash: String, url: String?, action: String): MasaoProject {
        val old = project.provenance ?: JsonObject(emptyMap())
        val repairs = (old["repairs"] as? JsonArray).orEmpty().takeLast(31) + buildJsonObject {
            put("originalReference", original); put("replacementReference", replacement); put("sha256", hash)
            put("action", action); put("at", System.currentTimeMillis()); url?.let { put("replacementUrl", it) }
        }
        val assets = (old["assets"] as? JsonArray)?.map { value ->
            val entry = value.jsonObject
            if (entry["reference"]?.jsonPrimitive?.content == original || entry["localReference"]?.jsonPrimitive?.content == original || entry["replacementReference"]?.jsonPrimitive?.content == original) JsonObject(entry + mapOf("status" to JsonPrimitive("Repaired"), "replacementReference" to JsonPrimitive(replacement), "replacementSha256" to JsonPrimitive(hash))) else entry
        }
        return project.copy(provenance = JsonObject(old + ("repairs" to JsonArray(repairs)) + (assets?.let { mapOf("assets" to JsonArray(it)) } ?: emptyMap())))
    }
}
