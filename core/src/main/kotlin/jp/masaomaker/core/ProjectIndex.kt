package jp.masaomaker.core

import kotlinx.serialization.json.*
data class ProjectSummary(val id: String, val title: String, val modifiedAt: Long, val width: Int, val height: Int,
    val stages: Int, val formatVersion: Int, val overview: Overview, val fileTime: Long, val fileSize: Long)
data class IndexListing(val projects: List<ProjectSummary>, val errors: List<String>)
internal object ProjectIndexCodec {
    // Thumbnails are already primitive integers in immutable summaries. Stream their
    // JSON array instead of allocating a JsonPrimitive/tree for every library pixel
    // during a camera-only autosave (hundreds of thousands on a populated device).
    fun encode(entries: List<ProjectSummary>) = buildString {
        append("{\"indexVersion\":1,\"projects\":[")
        entries.forEachIndexed { index, p ->
            if (index > 0) append(',')
            val metadata = buildJsonObject {
            put("id", p.id); put("title", p.title); put("modifiedAt", p.modifiedAt); put("width", p.width); put("height", p.height)
            put("stages", p.stages); put("formatVersion", p.formatVersion); put("fileTime", p.fileTime); put("fileSize", p.fileSize)
            put("thumbWidth", p.overview.width); put("thumbHeight", p.overview.height)
            }.toString()
            append(metadata, 0, metadata.length - 1); append(",\"colors\":[")
            p.overview.colors.forEachIndexed { pixel, color -> if (pixel > 0) append(','); append(color) }
            append("]}")
        }
        append("]}")
    }
    fun decode(text: String): List<ProjectSummary> {
        val root = Json.parseToJsonElement(text).jsonObject; require(root["indexVersion"]?.jsonPrimitive?.int == 1)
        return root.getValue("projects").jsonArray.map { item ->
            val p = item.jsonObject
            fun int(k: String) = p.getValue(k).jsonPrimitive.int
            fun long(k: String) = p.getValue(k).jsonPrimitive.long
            fun str(k: String) = p.getValue(k).jsonPrimitive.content
            val overview = Overview(int("thumbWidth"), int("thumbHeight"), p.getValue("colors").jsonArray.map { it.jsonPrimitive.int })
            require(overview.width in 1..200 && overview.height in 1..80 && overview.colors.size == overview.width * overview.height)
            require(str("id").matches(Regex("[A-Za-z0-9-]{1,80}")) && str("title").length in 1..160 && int("width") in 1..4096 && int("height") in 1..4096)
            ProjectSummary(str("id"), str("title"), long("modifiedAt"), int("width"), int("height"), int("stages"), int("formatVersion"), overview, long("fileTime"), long("fileSize"))
        }.also { require(it.size <= 100_000 && it.map { p -> p.id }.distinct().size == it.size) }
    }
}
