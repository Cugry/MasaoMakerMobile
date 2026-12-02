package jp.masaomaker.core

import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Only reanalysis metadata; no HTML, executable source or untrusted cached response. */
data class ImportRecovery(val originalUrl: String, val finalUrl: String?, val selectedIdentity: String?,
    val resources: JsonArray, val stage: String, val warnings: List<String>, val savedAt: Long,
    val frameParent: String? = null, val frameDepth: Int = 0, val candidates: JsonArray = JsonArray(emptyList())) {
    init {
        RemoteUrlPolicy.parse(originalUrl); finalUrl?.let(RemoteUrlPolicy::parse); frameParent?.let(RemoteUrlPolicy::parse)
        require(frameDepth in 0..1 && resources.size <= 96 && warnings.size <= 128 && warnings.all { it.length <= 4096 })
        require(stage in setOf("Fetching", "Preview", "Failed") && selectedIdentity.orEmpty().length <= 4096)
        require(candidates.size <= 32)
        candidates.forEach { value -> val entry=value.jsonObject; require(entry.keys.all { it in setOf("identity", "stages", "status") }); require(entry["identity"]?.jsonPrimitive?.content.orEmpty().length<=4096); require(entry["stages"]?.jsonPrimitive?.int in 0..16) }
        resources.forEach { value ->
            val entry = value.jsonObject
            require(entry.keys.all { it in setOf("url", "finalUrl", "bytes", "sha256", "contentType") })
            listOf("url", "finalUrl").forEach { key -> entry[key]?.jsonPrimitive?.content?.let(RemoteUrlPolicy::parse) }
            entry["sha256"]?.jsonPrimitive?.content?.let { require(it.matches(Regex("[0-9a-fA-F]{64}"))) }
        }
    }
    fun encode() = buildJsonObject {
        put("version", 1); put("originalUrl", originalUrl); finalUrl?.let { put("finalUrl", it) }
        selectedIdentity?.let { put("selectedIdentity", it) }; put("resources", resources); put("stage", stage)
        put("warnings", JsonArray(warnings.map(::JsonPrimitive))); put("savedAt", savedAt)
        frameParent?.let { put("frameParent", it) }; put("frameDepth", frameDepth)
        put("candidates", candidates)
    }
    companion object {
        fun identity(game: ExtractedGame) = "${game.type}|${game.source}|${game.line}|${game.label}"
        fun decode(value: JsonObject): ImportRecovery {
            require(value.getValue("version").jsonPrimitive.int == 1)
            return ImportRecovery(value.getValue("originalUrl").jsonPrimitive.content, value["finalUrl"]?.jsonPrimitive?.content,
                value["selectedIdentity"]?.jsonPrimitive?.content, value.getValue("resources").jsonArray,
                value.getValue("stage").jsonPrimitive.content, value.getValue("warnings").jsonArray.map { it.jsonPrimitive.content },
                value.getValue("savedAt").jsonPrimitive.long, value["frameParent"]?.jsonPrimitive?.content, value["frameDepth"]?.jsonPrimitive?.int ?: 0, value["candidates"]?.jsonArray ?: JsonArray(emptyList()))
        }
    }
}
class ImportRecoveryStore(private val file: File) {
    companion object { const val EXPIRY_MS = 24 * 60 * 60 * 1000L }
    @Synchronized fun save(value: ImportRecovery) {
        val bytes = value.encode().toString().toByteArray(); require(bytes.size <= 128 * 1024)
        file.parentFile.mkdirs(); val pending = File(file.parentFile, "${file.name}.pending")
        java.io.FileOutputStream(pending).use { it.write(bytes); it.fd.sync() }
        Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    @Synchronized fun load(now: Long = System.currentTimeMillis()): ImportRecovery? {
        if (!file.isFile) return null
        return runCatching {
            require(file.length() <= 128 * 1024); val value = ImportRecovery.decode(ImportJson.objectValue(file.readText()))
            require(value.savedAt <= now + 60_000 && now - value.savedAt <= EXPIRY_MS); value
        }.getOrElse { clear(); null }
    }
    @Synchronized fun clear() { file.delete(); File(file.parentFile, "${file.name}.pending").delete() }
}
