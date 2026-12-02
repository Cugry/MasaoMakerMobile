package jp.masaomaker.core

import kotlinx.serialization.json.*
import java.io.*
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry

data class RestoredArchive(val workspace: Workspace, val assets: Map<String, File>)
object ProjectArchive {
    const val VERSION = 1
    private const val MAX_BYTES = 192L * 1024 * 1024
    private const val MAX_ASSET = 16L * 1024 * 1024
    private val assetPath = Regex("assets/[A-Za-z0-9-]{1,90}\\.(png|gif|jpg|webp|wav|mp3|ogg)")
    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256"); val buffer = ByteArray(8192)
        while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    fun write(workspace: Workspace, assets: Map<String, File>, output: OutputStream) {
        require(assets.size <= 128)
        val snapshot = SnapshotCodec.encode(workspace).toByteArray(Charsets.UTF_8)
        require(snapshot.size <= 64 * 1024 * 1024)
        require(assets.all { (name, file) -> assetPath.matches("assets/$name") && file.isFile && file.length() <= MAX_ASSET })
        require(snapshot.size + assets.values.sumOf(File::length) <= MAX_BYTES)
        val entries = buildJsonObject {
            put("project.json", buildJsonObject { put("bytes", snapshot.size); put("sha256", snapshot.inputStream().use(::sha256)) })
            assets.forEach { (name, file) -> put("assets/$name", buildJsonObject { put("bytes", file.length()); put("sha256", file.inputStream().use(::sha256)) }) }
        }
        val manifest = buildJsonObject { put("archiveVersion", VERSION); put("snapshotVersion", 2); put("builtins", JsonArray(workspace.project.runtimeProfile.bundledAssets.sorted().map(::JsonPrimitive))); put("entries", entries) }
        ZipOutputStream(output).use { zip ->
            fun entry(name: String, write: () -> Unit) { zip.putNextEntry(ZipEntry(name)); write(); zip.closeEntry() }
            entry("manifest.json") { zip.write(manifest.toString().toByteArray(Charsets.UTF_8)) }
            entry("project.json") { zip.write(snapshot) }
            assets.forEach { (name, file) -> entry("assets/$name") { file.inputStream().use { it.copyTo(zip) } } }
        }
    }
    /** Only extracts into a caller-created empty temporary directory. The caller commits after validation. */
    fun read(input: InputStream, staging: File): RestoredArchive {
        require(staging.isDirectory && staging.listFiles().orEmpty().isEmpty())
        val extracted = linkedMapOf<String, File>(); val hashes = linkedMapOf<String, String>(); var total = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                require(!entry.isDirectory && (name == "manifest.json" || name == "project.json" || assetPath.matches(name))) { "不正なArchiveパスです: $name" }
                require(name !in extracted && extracted.size < 130) { "Archiveの重複パスまたはエントリー数超過です" }
                val limit = when (name) { "manifest.json" -> 64 * 1024L; "project.json" -> 64 * 1024 * 1024L; else -> MAX_ASSET }
                require(entry.size < 0 || entry.size <= limit) { "Archiveのエントリーが大きすぎます" }
                val target = File(staging, name.replace('/', '_'))
                require(target.canonicalFile.parentFile == staging.canonicalFile)
                val digest = MessageDigest.getInstance("SHA-256"); var size = 0L
                target.outputStream().use { out ->
                    val buffer = ByteArray(8192)
                    while (true) { val n = zip.read(buffer); if (n < 0) break; size += n; total += n
                        require(size <= limit && total <= MAX_BYTES) { "Archiveの展開サイズが上限を超えました" }
                        digest.update(buffer, 0, n); out.write(buffer, 0, n)
                    }
                }
                extracted[name] = target; hashes[name] = digest.digest().joinToString("") { "%02x".format(it) }
                zip.closeEntry()
            }
        }
        val manifest = MasaoAdapter.json.parseToJsonElement(extracted["manifest.json"]?.readText() ?: error("manifestがありません")).jsonObject
        require(manifest["archiveVersion"]?.jsonPrimitive?.intOrNull == VERSION) { "未対応のArchiveバージョンです" }
        require(manifest["snapshotVersion"]?.jsonPrimitive?.intOrNull in 1..2) { "未対応の保存バージョンです" }
        val entries = manifest.getValue("entries").jsonObject
        require(entries.keys == extracted.keys - "manifest.json" && "project.json" in entries) { "Archiveの構成がmanifestと一致しません" }
        entries.forEach { (name, info) ->
            val expected = info.jsonObject
            require(expected["bytes"]?.jsonPrimitive?.longOrNull == extracted.getValue(name).length() && expected["sha256"]?.jsonPrimitive?.content == hashes[name]) { "Archiveのchecksumが一致しません: $name" }
        }
        val workspace = SnapshotCodec.decode(extracted.getValue("project.json").readText())
        val assets = extracted.filterKeys { it.startsWith("assets/") }.mapKeys { it.key.removePrefix("assets/") }
        workspace.project.stages.forEach { stage -> stage.layers.forEach { layer ->
            layer.editorAsset?.let { require(workspace.project.assetFilename(it) in assets) { "レイヤー素材がArchiveにありません" } }
            // v0.1.1 images use their stage/layer key and are also accepted.
        } }
        (workspace.session.history.undo + workspace.session.history.redo).filterIsInstance<EditCommand.LayerChange>().forEach { command ->
            command.layer.editorAsset?.let { require(workspace.project.assetFilename(it) in assets) { "履歴のレイヤー素材がArchiveにありません" } }
        }
        (workspace.session.history.undo + workspace.session.history.redo).filterIsInstance<EditCommand.Images>().forEach { command ->
            val keys = command.layers.flatMap { listOfNotNull(it.before.asset, it.after.asset) } + command.beforeAssets.orEmpty().values + command.afterAssets.orEmpty().values
            require(keys.all { workspace.project.assetFilename(it) in assets }) { "画像リセット履歴の素材がArchiveにありません" }
        }
        require(workspace.project.localAssets.values.all { workspace.project.assetFilename(it) in assets }) { "Project画像がArchiveにありません" }
        return RestoredArchive(workspace, assets)
    }
}

