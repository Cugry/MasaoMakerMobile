package jp.masaomaker.core

import kotlinx.serialization.json.*
import java.io.*
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

private fun InputStream.publishPrefix(maximum: Int): ByteArray {
    val buffer = ByteArray(maximum); var size = 0
    while (size < maximum) { val n = read(buffer, size, maximum - size); if (n < 0) break; require(n > 0); size += n }
    return buffer.copyOf(size)
}

/** A supplier is reopened for hashing and ZIP streaming; the whole package is never buffered. */
data class PublishSource(val name: String, val bytes: Long, val open: () -> InputStream) {
    companion object {
        fun file(name: String, file: File) = PublishSource(name, file.length()) { file.inputStream() }
        fun bytes(name: String, value: ByteArray) = PublishSource(name, value.size.toLong()) { value.inputStream() }
    }
}
data class PublishFile(val path: String, val source: PublishSource, val sha256: String, val origin: String)
data class PublishFinding(val code: String, val message: String, val error: Boolean = false, val reference: String? = null)
data class PublishRename(val original: String, val destination: String, val location: String)
enum class PublishStatus { SelfContained, ExternalDependencies, Blocked }
data class PublishPlan(val projectId: String, val derived: MasaoProject, val compatibility: CompatibilityReport,
    val files: List<PublishFile>, val findings: List<PublishFinding>, val renamed: List<PublishRename>,
    val external: List<String>, val generatedAt: Long, val timingsMs: Map<String, Long>) {
    val dependencyAudit get() = DependencyAudit.inspect(derived, files)
    val canPublish get() = compatibility.canExport && findings.none { it.error }
    val status get() = if (!canPublish) PublishStatus.Blocked else if (external.isEmpty()) PublishStatus.SelfContained else PublishStatus.ExternalDependencies
    val estimatedBytes get() = files.sumOf { it.source.bytes } + 4096L // conservative uncompressed estimate, not a ZIP prediction
    /** Conservative storage planning estimate; compression can make the final ZIP much smaller. */
    val estimatedZipBytes get() = estimatedBytes + 65536L + files.sumOf { 1024L + ((it.source.bytes + 16383L) / 16384L) * 5L }
}
data class PublishResult(val file: File, val bytes: Long, val sha256: String, val timingsMs: Map<String, Long>)

/** Relative input names may be Unicode. Only generated ZIP destinations use the ASCII allowlist. */
object PublishPaths {
    fun input(reference: String): String {
        require(reference.length in 1..4096 && reference.none { it.code < 32 || it.code == 127 } && '\\' !in reference) { "不正な素材パスです" }
        require(!reference.startsWith('/') && !Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(reference)) { "絶対パス・URIはローカル素材名にできません" }
        val normalized = reference.removePrefix("./")
        val decoded = URLDecoder.decode(normalized.replace("+", "%2B"), "UTF-8")
        require(decoded.none { it.code < 32 || it.code == 127 } && '\\' !in decoded && !decoded.startsWith('/'))
        require(decoded.split('/').all { it.isNotBlank() && it !in setOf(".", "..") && !it.endsWith('.') && !it.endsWith(' ') }) { "空要素・traversal・曖昧な素材パスです" }
        require(decoded.none { it in ":*?\"<>|#" }) { "Web公開に不適切な素材名です" }
        require(decoded.split('/').none { Regex("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?$").matches(it) })
        return normalized
    }
    fun output(path: String): Boolean = path.length in 1..240 &&
        Regex("[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*(?:\\.[A-Za-z0-9_-]+)?").matches(path) &&
        path.split('/').none { it in setOf(".", "..") }
}

/** Rewrite only known reference fields, never arbitrary text or JavaScript source. */
object AssetReferences {
    fun rewrite(value: JsonElement, replacements: Map<String, String>, depth: Int = 0): JsonElement {
        require(depth < 128)
        return when (value) {
            is JsonObject -> JsonObject(value.mapValues { (key, child) ->
                if ((key.startsWith("filename_") || key in setOf("src", "image", "imageSrc")) && child is JsonPrimitive && child.isString)
                    JsonPrimitive(replacements[child.content] ?: child.content)
                else if (child is JsonObject || child is JsonArray) rewrite(child, replacements, depth + 1) else child
            })
            is JsonArray -> JsonArray(value.map { if (it is JsonObject || it is JsonArray) rewrite(it, replacements, depth + 1) else it })
            else -> value
        }
    }
    fun project(project: MasaoProject, replacements: Map<String, String>): MasaoProject = project.copy(
        parameters = project.parameters.mapValues { (key, value) -> if (key.startsWith("filename_")) replacements[value] ?: value else value },
        stages = project.stages.map { stage -> stage.copy(extra = rewrite(stage.extra, replacements).jsonObject,
            layers = stage.layers.map { it.copy(extra = rewrite(it.extra, replacements).jsonObject) }) },
        advancedExtra = rewrite(project.advancedExtra, replacements).jsonObject,
        runtimeExtra = rewrite(project.runtimeExtra, replacements).jsonObject)
}

class WebPublish(private val bundled: Map<String, PublishSource>, private val local: Map<String, PublishSource>,
    private val assetKeys: Map<String, PublishSource> = emptyMap()) {
    companion object {
        const val RUNTIME_HASH = "d6c6f31895a5d888a9722154106e88225267a154f431ffa3aeafe837ec30cdee"
        const val FILE_LIMIT = 256
        const val TOTAL_BYTES = 128L * 1024 * 1024
        const val ASSET_BYTES = 16L * 1024 * 1024
        private fun hash(source: PublishSource, limit: Long, check: () -> Unit): String {
            require(source.bytes in 0..limit)
            val md = MessageDigest.getInstance("SHA-256"); var size = 0L
            source.open().use { input -> val buffer = ByteArray(8192); while (true) {
                check(); val n = input.read(buffer); if (n < 0) break
                size += n; require(size <= limit && size <= source.bytes) { "素材サイズが変わりました" }; md.update(buffer, 0, n)
            } }
            require(size == source.bytes) { "素材サイズが一致しません" }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
    fun preview(project: MasaoProject, generatedAt: Long = System.currentTimeMillis(), check: () -> Unit = {}): PublishPlan { return PerformanceSections.span("PublishValidate") {
        val profile = project.runtimeProfile
        val began = System.nanoTime(); var hashingNs = 0L
        val findings = mutableListOf<PublishFinding>(); val renames = mutableListOf<PublishRename>(); val external = linkedSetOf<String>()
        val files = linkedMapOf<String, PublishFile>(); val sourceHashes = java.util.IdentityHashMap<PublishSource, String>()
        fun digest(source: PublishSource): String = sourceHashes[source] ?: run { val start = System.nanoTime(); val h = hash(source, ASSET_BYTES, check); hashingNs += System.nanoTime() - start; sourceHashes[source] = h; h }
        fun issue(code: String, message: String, ref: String? = null, error: Boolean = true) { findings += PublishFinding(code, message, error, ref) }
        local.keys.groupBy { it.lowercase(Locale.ROOT) }.values.filter { it.size > 1 }.forEach {
            issue("case-rename", "大小文字だけが違う素材名を別の安全な名前へ割り当てます: ${it.joinToString()}", error = false)
        }
        fun add(path: String, source: PublishSource, origin: String, expected: String? = null) {
            try {
                require(PublishPaths.output(path)); val sha = digest(source); require(expected == null || sha == expected) { "Original Runtime hashが一致しません" }
                val previous = files[path]
                if (previous != null && previous.sha256 != sha) { issue("collision", "異なる素材の出力先が衝突しています: $path", path); return }
                if (files.keys.any { it != path && it.equals(path, true) }) { issue("case-collision", "大文字小文字だけが違う出力先です: $path", path); return }
                files[path] = PublishFile(path, source, sha, origin)
            } catch (e: Exception) { if (e is java.util.concurrent.CancellationException) throw e; issue("source", "素材を検証できません: $path · ${e.message}", path) }
        }
        // Keep original default names at the root. Runtime can request all three audio formats.
        bundled.filterKeys { it in profile.bundledAssets }.toSortedMap().forEach { (name, source) -> add(name, source, "Bundled", if (name == profile.runtimeFile) profile.runtimeHash else null) }
        if (profile.runtimeFile !in bundled) issue("runtime", "Original ${profile.runtimeFile}がありません")
        val layerSources = local.toMutableMap()
        var derived = project.copy(stages = project.stages.mapIndexed { si, stage -> stage.copy(layers = stage.layers.mapIndexed { li, layer ->
            if (layer.editorAsset != null) {
                val source = assetKeys[layer.editorAsset]
                if (source == null) { issue("missing-layer", "専用レイヤー画像がありません: $si-$li"); layer }
                else { val name = "editor-layer-$si-$li.${source.name.substringAfterLast('.')}"; layerSources[name] = source; layer.copy(extra = JsonObject(layer.extra + ("src" to JsonPrimitive(name)))) }
            } else if (layer.useDefaultSprite) layer.copy(extra = JsonObject(layer.extra + ("src" to JsonPrimitive(if (layer.kind == LayerKind.MAIN) "pattern.gif" else "mapchip.gif")))) else layer
        }) })
        derived.stages.first().layers.forEach { layer -> if (layer.editorAsset != null || layer.useDefaultSprite) {
            val key = if (layer.kind == LayerKind.MAIN) "filename_pattern" else "filename_mapchip"
            derived = derived.copy(parameters = derived.parameters + (key to layer.extra.getValue("src").jsonPrimitive.content))
        } }
        val replacements = linkedMapOf<String, String>()
        fun resolve(reference: String, location: String, audio: Boolean = false, bgm: Boolean = false): String {
            if (reference.isBlank()) return reference
            try {
                if (reference.startsWith("http://", true) || reference.startsWith("https://", true)) {
                    RemoteUrlPolicy.parse(reference); external += reference; issue("external", "外部URL依存: $reference", reference, false); return reference
                }
                val name = PublishPaths.input(reference)
                if (audio) {
                    val stem = name.substringBeforeLast('.', name)
                    val formats = listOf("wav", "mp3", "ogg").filter { format -> derived.parameters["audio_${if (bgm) "bgm" else "se"}_switch_${if (format == "wav") "wave" else format}"] != "2" }
                    if (formats.isEmpty()) { issue("audio-disabled", "全音声形式が無効です: $reference", reference, false); return reference }
                    val custom = formats.any { "$stem.$it" in layerSources }
                    val destinationStem = if (custom) "assets/audio-${GeometryRevision.hashText(stem).take(24)}" else stem
                    formats.forEach { format ->
                        val sourceName = "$stem.$format"; val source = layerSources[sourceName] ?: bundled[sourceName]
                        if (source == null) issue("missing-audio", "有効な音声形式がありません: $sourceName", sourceName)
                        else if (ImportedAssetFormats.detect(source.open().use { it.publishPrefix(128) }) != format) issue("audio-format", "音声形式が不一致です: $sourceName", sourceName)
                        else add("$destinationStem.$format", source, if (sourceName in layerSources) "Local" else "Bundled")
                    }
                    val destination = "$destinationStem.${name.substringAfterLast('.', "au")}"
                    if (destination != reference) renames += PublishRename(reference, destination, location)
                    replacements[reference] = destination; return destination
                }
                val source = layerSources[name] ?: layerSources[reference] ?: bundled[name]
                if (source == null) {
                    val caseMatch = (layerSources.keys + bundled.keys).firstOrNull { it.equals(name, true) }
                    issue(if (caseMatch == null) "missing" else "case", if (caseMatch == null) "必須素材がありません: $reference" else "素材名の大文字小文字が不一致: $reference / $caseMatch", reference)
                    return reference
                }
                val header = source.open().use { it.publishPrefix(128) }
                val format = ImportedAssetFormats.detect(header) ?: error("未対応の素材形式です")
                require(format in setOf("png", "gif", "jpg", "webp")) { "画像参照の応答形式が音声です" }
                val destination = if (name in bundled && source === bundled[name]) name else "assets/image-${digest(source).take(24)}.$format"
                add(destination, source, if (source === bundled[name]) "Bundled" else "Local")
                if (destination != reference) renames += PublishRename(reference, destination, location)
                replacements[reference] = destination; return destination
            } catch (e: Exception) { if (e is java.util.concurrent.CancellationException) throw e; issue("unsafe-reference", "素材参照を公開できません: $reference · ${e.message}", reference); return reference }
        }
        derived.parameters.forEach { (key, ref) -> if (key.startsWith("filename_")) {
            resolve(ref, "params/$key", key.startsWith("filename_se_") || key.startsWith("filename_fx_"), key.startsWith("filename_fx_"))
        } }
        derived.stages.forEachIndexed { si, stage -> stage.layers.forEachIndexed { li, layer ->
            val ref = layer.extra["src"]?.jsonPrimitive?.content ?: derived.parameters[if (layer.kind == LayerKind.MAIN) "filename_pattern" else "filename_mapchip"] ?: if (layer.kind == LayerKind.MAIN) "pattern.gif" else "mapchip.gif"
            resolve(ref, "stages/$si/layers/$li/src")
        } }
        fun scan(value: JsonElement, location: String, depth: Int = 0) {
            require(depth < 128)
            when (value) {
                is JsonObject -> value.forEach { (key, child) ->
                    if ((key.startsWith("filename_") || key in setOf("src", "image", "imageSrc")) && child is JsonPrimitive && child.isString) resolve(child.content, "$location/$key",key.startsWith("filename_se_")||key.startsWith("filename_fx_"),key.startsWith("filename_fx_"))
                    else if (child is JsonObject || child is JsonArray) scan(child, "$location/$key", depth + 1)
                }
                is JsonArray -> value.forEachIndexed { i, child -> if (child is JsonObject || child is JsonArray) scan(child, "$location/$i", depth + 1) }
                else -> Unit
            }
        }
        scan(derived.advancedExtra, "advanced"); scan(derived.runtimeExtra, "options"); derived.stages.forEachIndexed { i, stage -> scan(stage.extra, "stages/$i");stage.layers.forEachIndexed{li,layer->scan(layer.extra,"stages/$i/layers/$li")} }
        (derived.runtimeExtra["scripts"] as? JsonArray)?.forEach { value ->
            val ref = value.jsonPrimitive.content
            if (ref.startsWith("http://") || ref.startsWith("https://")) { runCatching { RemoteUrlPolicy.parse(ref) }.onFailure { issue("script-uri", "不正な外部scriptです: $ref", ref) }; external += ref; issue("external-script", "公開ページは外部scriptを実行します: $ref", ref, false) }
            else issue("missing-script", "参照scriptを安全に同梱できません: $ref", ref)
        }
        derived = AssetReferences.project(derived, replacements)
        val compatibility = OriginalRuntimeCompatibilityValidator.inspect(project, assetKeys.keys)
        if (project.runtimeExtra.keys.any { it in OriginalRuntimeCompatibilityValidator.extensionKeys }) issue("extension", "公開HTMLは標準JS拡張を実行します。Android Test Playでは実行しません。", error = false)
        if (project.provenance != null && files.values.any { it.origin == "Local" }) issue("rights", "第三者素材の再配布条件を確認してください。", error = false)
        compatibility.findings.filter { it.severity == CompatibilitySeverity.ERROR }.forEach { issue(it.code, it.message, it.asset) }
        if (findings.none { it.error } && compatibility.canExport) {
            val clean = derived.copy(localAssets = emptyMap(), assetFormats = emptyMap(), provenance = null,
                stages = derived.stages.map { stage -> stage.copy(layers = stage.layers.map { it.copy(editorAsset = null, useDefaultSprite = false) }) })
            val json = RuntimeExport.json(clean).toByteArray(); val html = RuntimeExport.html(clean).toByteArray()
            require(json.size <= 32 * 1024 * 1024 && html.size <= 32 * 1024 * 1024)
            add("maps/stage.json", PublishSource.bytes("stage.json", json), "Generated")
            add("index.html", PublishSource.bytes("index.html", html), "Generated")
            val readme = "Canvasまさお Web公開Package\n全ファイルを同じ構成でWebサーバへ配置し、index.htmlへアクセスしてください。HTTPSを推奨します。file直開きはbrowser制限で動かない場合があります。\nCanvasMasao.jsは同梱原本です。manifest.jsonは管理用でゲームは依存しません。\n第三者作品・素材の再配布条件は利用者が確認してください。標準素材の条件はNOTICE.txtを参照してください。\n外部依存: ${external.joinToString()}\n"
            add("README.txt", PublishSource.bytes("README.txt", readme.toByteArray()), "Generated")
        }
        if (files.size + 1 > FILE_LIMIT || files.values.sumOf { it.source.bytes } > TOTAL_BYTES) issue("budget", "Packageの256ファイル／128MiB上限を超えます")
        return PublishPlan(project.id, derived, compatibility, files.values.sortedBy { it.path }, findings.distinct(), renames.distinct(), external.toList(), generatedAt,
            mapOf("assetHashing" to hashingNs / 1_000_000, "validator" to (System.nanoTime() - began) / 1_000_000))
        }
}
    fun generate(plan: PublishPlan, destination: File, check: () -> Unit = {}): PublishResult { return PerformanceSections.span("PublishZip") {
        require(plan.canPublish) { "公開できない素材・Runtimeがあります" }
        val began = System.nanoTime(); val staging = File(destination.parentFile, "${destination.name}.pending")
        require(plan.files.map { it.path }.distinct().size == plan.files.size && plan.files.all { PublishPaths.output(it.path) })
        val manifest = buildJsonObject {
            put("format", "masao-web-publish"); put("version", 1); put("appVersion", "0.10.0"); put("generatedAt", plan.generatedAt)
            put("runtimeSha256", plan.derived.runtimeProfile.runtimeHash); put("runtimeFamily", plan.derived.runtimeFamily.name); put("runtimeFile", plan.derived.runtimeProfile.runtimeFile); put("projectId", plan.projectId); put("status", plan.status.name)
            put("warnings", JsonArray(plan.findings.filter { !it.error }.map { JsonPrimitive(it.message) })); put("externalDependencies", JsonArray(plan.external.map(::JsonPrimitive)))
            put("files", JsonArray(plan.files.map { buildJsonObject { put("path", it.path); put("bytes", it.source.bytes); put("sha256", it.sha256) } }))
        }.toString().toByteArray()
        require(manifest.size <= 256 * 1024)
        try {
            destination.parentFile.mkdirs()
            ZipOutputStream(staging.outputStream().buffered()).use { zip ->
                for (file in plan.files) {
                    check(); zip.putNextEntry(ZipEntry(file.path).apply { time = 0 })
                    file.source.open().use { input -> val buffer = ByteArray(8192); var size = 0L; while (true) {
                        check(); val n = input.read(buffer); if (n < 0) break; size += n; require(size <= file.source.bytes); zip.write(buffer, 0, n)
                    }; require(size == file.source.bytes) }; zip.closeEntry()
                }
                zip.putNextEntry(ZipEntry("manifest.json").apply { time = 0 }); zip.write(manifest); zip.closeEntry()
            }
            val zipped = System.nanoTime(); verify(staging, check); val verified = System.nanoTime()
            java.nio.file.Files.move(staging.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            return PublishResult(destination, destination.length(), destination.inputStream().use(ProjectArchive::sha256), plan.timingsMs + mapOf(
                "zip" to (zipped - began) / 1_000_000, "selfTest" to (verified - zipped) / 1_000_000, "generationTotal" to (verified - began) / 1_000_000))
        } catch (e: Exception) { staging.delete(); throw e }
        }
}
    fun verify(file: File, check: () -> Unit = {}): JsonObject { return PerformanceSections.span("PublishSelfTest") {
        require(file.length() <= TOTAL_BYTES)
        ZipFile(file).use { zip ->
            val entries = zip.entries().toList(); require(entries.size in 2..FILE_LIMIT)
            require(entries.all { !it.isDirectory && PublishPaths.output(it.name) } && entries.map { it.name.lowercase(Locale.ROOT) }.distinct().size == entries.size)
            val manifestEntry = zip.getEntry("manifest.json") ?: error("manifestがありません")
            val bytes = zip.getInputStream(manifestEntry).use { it.publishPrefix(256 * 1024 + 1) }; require(bytes.size <= 256 * 1024)
            val manifest = ImportJson.objectValue(bytes.toString(Charsets.UTF_8))
            require(manifest["format"]?.jsonPrimitive?.content == "masao-web-publish" && manifest["version"]?.jsonPrimitive?.int == 1 && RuntimeProfiles.byHash(manifest["runtimeSha256"]?.jsonPrimitive?.content) != null)
            val profile = requireNotNull(RuntimeProfiles.byHash(manifest["runtimeSha256"]?.jsonPrimitive?.content))
            require(manifest["runtimeFamily"] == null || manifest["runtimeFamily"]?.jsonPrimitive?.content == profile.family.name)
            require(manifest["runtimeFile"] == null || manifest["runtimeFile"]?.jsonPrimitive?.content == profile.runtimeFile)
            val listed = manifest.getValue("files").jsonArray.map { it.jsonObject }; require(listed.size == entries.size - 1)
            require(listed.map { it.getValue("path").jsonPrimitive.content }.toSet() == entries.map { it.name }.filter { it != "manifest.json" }.toSet())
            var total = 0L
            listed.forEach { record ->
                check(); val path = record.getValue("path").jsonPrimitive.content; val entry = zip.getEntry(path) ?: error("必要ファイルがありません")
                val expected = record.getValue("bytes").jsonPrimitive.long; require(expected in 0..32L * 1024 * 1024); total += expected; require(total <= TOTAL_BYTES)
                val source = PublishSource(path, expected) { zip.getInputStream(entry) }
                val digest = hash(source, 32L * 1024 * 1024, check); require(digest == record.getValue("sha256").jsonPrimitive.content) { "Package hash不一致: $path" }
                if (path == profile.runtimeFile) require(digest == profile.runtimeHash)
            }
            require(listed.any { it["path"]?.jsonPrimitive?.content == profile.runtimeFile } && listed.any { it["path"]?.jsonPrimitive?.content == "index.html" })
            return manifest
        }
        }
}
}
