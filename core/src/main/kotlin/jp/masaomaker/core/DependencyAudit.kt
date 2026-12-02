package jp.masaomaker.core

import kotlinx.serialization.json.*

enum class DependencyType { RequiredRemoteAsset, OptionalExternalAsset, ExternalScript, RemoteJssHelper, UnknownDependency }
data class DependencyAuditEntry(val url: String, val sourceField: String, val destination: String,
    val type: DependencyType, val required: Boolean?, val included: Boolean, val warning: String)

/** Describes serialized references only. No DNS, HEAD, GET or JavaScript evaluation. */
object DependencyAudit {
    fun inspect(project: MasaoProject, files: List<PublishFile> = emptyList()): List<DependencyAuditEntry> {
        val result = mutableListOf<DependencyAuditEntry>()
        fun remote(value: String) = value.startsWith("http://", true) || value.startsWith("https://", true)
        fun add(url: String, field: String, type: DependencyType, required: Boolean?) {
            result += DependencyAuditEntry(url, field, url, type, required, false,
                "外部参照のままです。可用性・内容・配布条件は未検査です。" + if(type == DependencyType.UnknownDependency) "使用条件も静的に確定できません。" else "")
        }
        fun scan(value: JsonElement, field: String, key: String = "", depth: Int = 0) {
            require(depth < 128)
            when(value) {
                is JsonObject -> value.forEach { (k, child) -> scan(child, "$field/$k", k, depth + 1) }
                is JsonArray -> value.forEachIndexed { i, child -> scan(child, "$field/$i", key, depth + 1) }
                is JsonPrimitive -> if(value.isString) {
                    val text = value.content
                    if(remote(text) && text.none { it.isWhitespace() }) {
                        val script = key == "scripts"
                        val helper = script && Regex("(?i)(masaojss|jss|helper)").containsMatchIn(text.substringBefore('?'))
                        val asset = key.startsWith("filename_") || key in setOf("src", "image", "imageSrc")
                        val sound = key.startsWith("filename_se_") || key.startsWith("filename_fx_")
                        val switch = if(key.startsWith("filename_fx_")) "fx_bgm_switch" else "se_switch"
                        val disabled = project.parameters[switch] ?: ConstructionParameters.all.firstOrNull { it.key == switch }?.defaultValue
                        val optional = sound && disabled == "2"
                        add(text, field, when { helper -> DependencyType.RemoteJssHelper; script -> DependencyType.ExternalScript
                            optional -> DependencyType.OptionalExternalAsset; asset -> DependencyType.RequiredRemoteAsset; else -> DependencyType.UnknownDependency },
                            when { optional -> false; asset || script -> true; else -> null })
                    } else if(key in OriginalRuntimeCompatibilityValidator.extensionKeys) {
                        // Literal URLs in preserved JS are hints, never proof that a call executes.
                        Regex("https?://[^\\s\\\"'`<>]+", RegexOption.IGNORE_CASE).findAll(text).take(64).forEach {
                            add(it.value, field, DependencyType.UnknownDependency, null)
                        }
                    }
                }
                else -> Unit
            }
        }
        scan(JsonObject(project.parameters.mapValues { JsonPrimitive(it.value) }), "params")
        scan(project.runtimeExtra, "options"); scan(project.advancedExtra, "advanced")
        project.stages.forEachIndexed { si, stage -> scan(stage.extra, "stages/$si"); stage.layers.forEachIndexed { li, layer -> scan(layer.extra, "stages/$si/layers/$li") } }
        // Downloaded assets still show their original URL, but packaged content is identified by SHA.
        (project.provenance?.get("assets") as? JsonArray).orEmpty().forEachIndexed { i, raw ->
            val asset = raw as? JsonObject ?: return@forEachIndexed
            val url = (asset["url"] as? JsonPrimitive)?.content.orEmpty()
            val hash = (asset["sha256"] as? JsonPrimitive)?.content.orEmpty()
            val included = files.firstOrNull { it.sha256 == hash && AnalysisArchive.validHash(hash) }
            if(remote(url) && included != null) result += DependencyAuditEntry(url, "provenance/assets/$i (${(asset["reference"] as? JsonPrimitive)?.content.orEmpty()})", included.path,
                DependencyType.RequiredRemoteAsset, true, true, "検査済みの取得素材を同梱します。URLへの追加通信は行いません。第三者素材の配布条件を確認してください。")
        }
        return result.distinct()
    }
}
