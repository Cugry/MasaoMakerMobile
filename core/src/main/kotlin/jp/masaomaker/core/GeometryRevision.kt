package jp.masaomaker.core

import kotlinx.serialization.json.*
import java.security.MessageDigest

enum class RevisionStatus { Current, Historical, Unknown }
enum class RevisionFilter { Included, CurrentOnly }

/** A digest and 16 coarse region digests, never a second copy of the map. */
data class StageGeometryFingerprint(val stage: Int, val width: Int, val height: Int, val hash: String,
    val geometryHash: String, val parameterHash: String, val regions: List<String>, val occupied: Int, val solids: Int,
    val version: Int = 1) {
    init {
        require(stage in 0..15 && width in 1..4096 && height in 1..4096 && version == 1)
        require(listOf(hash, geometryHash, parameterHash).all { it.matches(Regex("[0-9a-f]{64}")) })
        require(regions.size == 16 && regions.all { it.matches(Regex("[0-9a-f]{16}")) })
        require(occupied in 0..width * height && solids in 0..occupied)
    }
}
data class RevisionDifference(val changedRegions: Int, val occupiedDelta: Int, val solidDelta: Int,
    val parametersChanged: Boolean, val dimensionsChanged: Boolean, val changedBounds: List<CellRect> = emptyList())

object GeometryRevision {
    // Avoid millions of one-byte JNI digest calls on Android. Every writer retains
    // only 4 KiB; the byte stream (and fingerprint version) stays exactly the same.
    private class DigestBuffer {
        private val md = MessageDigest.getInstance("SHA-256")
        private val buffer = ByteArray(4096); private var size = 0
        private fun flush() { if (size > 0) md.update(buffer, 0, size); size = 0 }
        fun int(value: Int) {
            if (size + 4 > buffer.size) flush()
            repeat(4) { buffer[size++] = (value ushr (it * 8)).toByte() }
        }
        fun string(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8); int(bytes.size); var offset = 0
            while (offset < bytes.size) {
                val count = minOf(buffer.size - size, bytes.size - offset)
                bytes.copyInto(buffer, size, offset, offset + count); size += count; offset += count
                if (size == buffer.size) flush()
            }
        }
        fun hex(): String { flush(); return md.digest().joinToString("") { "%02x".format(it) } }
    }
    private fun digest() = DigestBuffer()
    fun canonical(value: JsonElement): String = when (value) {
        is JsonObject -> value.keys.sorted().joinToString(",", "{", "}") { JsonPrimitive(it).toString() + ":" + canonical(value.getValue(it)) }
        is JsonArray -> value.joinToString(",", "[", "]", transform = ::canonical)
        else -> value.toString()
    }
    fun hashText(value: String): String = digest().apply { string(value) }.hex()
    // Pure display/audio parameters have no bearing on this movement model. Unknown parameters
    // are included conservatively; only source-confirmed parameters enter PhysicsContext.
    private fun visual(key: String) = key.startsWith("filename_") || key.startsWith("se_") || key.startsWith("bgm_") ||
        key.startsWith("message") || key.startsWith("serifu") || key.startsWith("score") || key.startsWith("text_") ||
        key.startsWith("color_") || key.startsWith("font_") || key in setOf("title", "author", "url", "haikei_visible")
    fun capture(project: MasaoProject, check: () -> Unit = {}): List<StageGeometryFingerprint> { return PerformanceSections.span("GeometryFingerprint") {
        val defaults = if (project.runtimeFamily == RuntimeFamily.FX) ConstructionParameters.all.associate { it.key to it.defaultValue } else emptyMap()
        val params = project.parameters.filter { (key, value) -> !visual(key) && !MasaoAdapter.isMapParameter(key) && defaults[key] != value }
        val relevant = buildJsonObject {
            if (project.runtimeFamily != RuntimeFamily.FX) put("runtimeFamily", project.runtimeFamily.name)
            put("parameters", JsonObject(params.mapValues { JsonPrimitive(it.value) }))
            put("customParts", project.advancedExtra["customParts"] ?: JsonNull)
            put("runtime", project.runtimeExtra)
            put("advanced", JsonObject(project.advancedExtra.filterKeys { it != "customParts" }))
        }
        val ph = hashText(canonical(relevant))
        return project.stages.mapIndexed { si, stage ->
            check()
            val md = digest(); md.int(stage.width); md.int(stage.height); md.int(stage.layers.size)
            md.string(canonical(stage.extra))
            val chunks = List(16) { digest() }; var occupied = 0; var solids = 0
            stage.layers.forEach { layer ->
                md.string(layer.kind.name)
                md.string(canonical(JsonObject(layer.extra.filterKeys { it != "src" })))
                layer.rows.forEachIndexed { y, row ->
                    check()
                    row.forEachIndexed { x, tile ->
                        val region = chunks[(y * 4 / stage.height).coerceAtMost(3) * 4 + (x * 4 / stage.width).coerceAtMost(3)]
                        when (tile) {
                            is TileCode.Number -> { md.int(0); md.int(tile.value); region.int(0); region.int(tile.value) }
                            is TileCode.Custom -> { md.int(1); md.string(tile.id); region.int(1); region.string(tile.id) }
                        }
                        if (layer.kind == LayerKind.MAIN && !StandardCollision.empty(tile)) occupied++
                        if (layer.kind == LayerKind.MAIN && StandardCollision.solid(tile)) solids++
                    }
                }
            }
            val gh = md.hex()
            StageGeometryFingerprint(si, stage.width, stage.height, hashText("1:$si:$gh:$ph"), gh, ph,
                chunks.map { it.hex().take(16) }, occupied, solids)
        }
        }
}
    fun status(session: TraceSession, current: List<StageGeometryFingerprint>): RevisionStatus {
        if (session.revisions.isEmpty()) return RevisionStatus.Unknown
        val stages = (session.samples.stages.asList() + session.events.map { it.stage } + session.stage).toSet()
        if (stages.any { si -> session.revisions.none { it.stage == si } || current.none { it.stage == si } }) return RevisionStatus.Unknown
        return if (stages.all { si -> session.revisions.first { it.stage == si }.hash == current.first { it.stage == si }.hash })
            RevisionStatus.Current else RevisionStatus.Historical
    }
    fun difference(old: StageGeometryFingerprint, current: StageGeometryFingerprint) = RevisionDifference(
        old.regions.zip(current.regions).count { it.first != it.second }, current.occupied - old.occupied,
        current.solids - old.solids, old.parameterHash != current.parameterHash, old.width != current.width || old.height != current.height,
        if (old.width != current.width || old.height != current.height) emptyList() else old.regions.indices.mapNotNull { i ->
            if (old.regions[i] == current.regions[i]) null else {
                val left = ((i % 4) * current.width + 3) / 4; val top = ((i / 4) * current.height + 3) / 4
                val right = ((i % 4 + 1) * current.width + 3) / 4; val bottom = ((i / 4 + 1) * current.height + 3) / 4
                if (left == right || top == bottom) null else CellRect(left, top, right - left, bottom - top)
            }
        })
    internal fun encode(value: StageGeometryFingerprint) = buildJsonObject {
        put("stage", value.stage); put("width", value.width); put("height", value.height); put("hash", value.hash)
        put("geometry", value.geometryHash); put("parameters", value.parameterHash)
        put("regions", JsonArray(value.regions.map(::JsonPrimitive))); put("occupied", value.occupied); put("solids", value.solids)
    }
    internal fun decode(value: JsonObject) = StageGeometryFingerprint(value.getValue("stage").jsonPrimitive.int,
        value.getValue("width").jsonPrimitive.int, value.getValue("height").jsonPrimitive.int,
        value.getValue("hash").jsonPrimitive.content, value.getValue("geometry").jsonPrimitive.content,
        value.getValue("parameters").jsonPrimitive.content, value.getValue("regions").jsonArray.map { it.jsonPrimitive.content },
        value.getValue("occupied").jsonPrimitive.int, value.getValue("solids").jsonPrimitive.int)
}
