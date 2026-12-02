package jp.masaomaker.core

import kotlinx.serialization.json.*
import java.util.UUID

/** Only passive image/audio formats can become private runtime assets. */
object ImportedAssetFormats {
    val mimeTypes = mapOf("png" to "image/png", "gif" to "image/gif", "jpg" to "image/jpeg", "webp" to "image/webp", "wav" to "audio/wav", "mp3" to "audio/mpeg", "ogg" to "audio/ogg")
    fun detect(bytes: ByteArray): String? {
        fun ascii(start: Int, length: Int) = if (bytes.size >= start + length) bytes.copyOfRange(start, start + length).toString(Charsets.ISO_8859_1) else ""
        return when {
            bytes.size >= 8 && bytes.take(8).map { it.toInt() and 255 } == listOf(137,80,78,71,13,10,26,10) -> "png"
            ascii(0,6) in setOf("GIF87a", "GIF89a") -> "gif"
            bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte() -> "jpg"
            ascii(0,4) == "RIFF" && ascii(8,4) == "WEBP" -> "webp"
            ascii(0,4) == "RIFF" && ascii(8,4) == "WAVE" -> "wav"
            ascii(0,4) == "OggS" -> "ogg"
            ascii(0,3) == "ID3" || bytes.size >= 2 && bytes[0] == 0xff.toByte() && (bytes[1].toInt() and 0xe0) == 0xe0 -> "mp3"
            else -> null
        }
    }
}
enum class RemoteAssetStatus { Downloaded, BundledIdentical, Missing, Unsupported }
data class RemoteAsset(val reference: String, val url: String?, val status: RemoteAssetStatus, val bytes: ByteArray? = null,
    val format: String? = null, val sha256: String? = null, val bundledName: String? = null, val error: String? = null)
data class RemoteCandidate(val game: ExtractedGame, val project: MasaoProject?, val assets: List<RemoteAsset>, val warnings: List<String>, val compatibility: CompatibilityReport?, val detection: RuntimeDetection = RuntimeDetector.inspect(game.root)) {
    val importable get() = project != null && game.status != ExtractionStatus.DynamicUnsupported
    val needsWarningApproval get() = game.status != ExtractionStatus.Full || warnings.isNotEmpty() || assets.any { it.status in setOf(RemoteAssetStatus.Missing, RemoteAssetStatus.Unsupported) } || compatibility?.findings?.isNotEmpty() == true
}
data class RemoteImportResult(val sourceUrl: String, val finalUrl: String, val title: String, val charset: String, val baseUrl: String,
    val candidates: List<RemoteCandidate>, val warnings: List<String>, val frames: List<String>, val resources: JsonArray, val engines: JsonArray, val timingsMs: Map<String, Long>, val fetchedBytes: Long)

class RemoteImportCoordinator(private val transport: ImportTransport = PublicImportTransport(),
    private val bundledHashes: Map<String, String> = emptyMap(), private val bundledRuntimeHash: String = "d6c6f31895a5d888a9722154106e88225267a154f431ffa3aeafe837ec30cdee",
    private val familyBundledHashes: Map<RuntimeFamily, Map<String, String>> = emptyMap()) {
    fun analyze(inputUrl: String, cancellation: ImportCancellation = ImportCancellation(), progress: (String) -> Unit = {}): RemoteImportResult { return PerformanceSections.span("RemoteImportAnalyze") {
        val start = System.nanoTime(); val timings = linkedMapOf<String, Long>(); val cache = linkedMapOf<String, RemoteResource>(); val failures = mutableMapOf<String, Exception>()
        val resources = mutableListOf<JsonElement>(); val engines = mutableListOf<JsonElement>(); var bytes = 0L; var requests = 0
        fun <T> timed(key: String, block: () -> T): T { val began = System.nanoTime(); return block().also { timings[key] = timings.getOrDefault(key, 0) + (System.nanoTime() - began) / 1_000_000 } }
        fun fetch(url: String, limit: Int): RemoteResource {
            cancellation.check(); val normalized = RemoteUrlPolicy.parse(url).toString(); cache[normalized]?.let { require(it.bytes.size <= limit); return it }; failures[normalized]?.let { throw it }
            require(++requests <= 96) { "取得リソースが96件を超えました" }; require(bytes < 48L * 1024 * 1024) { "取得総量が48MiBを超えました" }
            try {
                val value = timed("fetch") { transport.fetch(normalized, minOf(limit.toLong(), 48L * 1024 * 1024 - bytes).toInt(), cancellation) }
                require(value.bytes.size <= limit); bytes += value.bytes.size; require(bytes <= 48L * 1024 * 1024)
                cache[normalized] = value
                resources += buildJsonObject { put("url", normalized); put("finalUrl", value.finalUrl); put("bytes", value.bytes.size); put("sha256", value.sha256); put("contentType", value.contentType ?: "") }
                return value
            } catch (e: java.util.concurrent.CancellationException) { throw e } catch (e: Exception) { failures[normalized] = e; throw e }
        }
        val source = RemoteUrlPolicy.parse(inputUrl).toString(); progress("ページを取得しています")
        val page = timed("pageFetch") { fetch(source, 8 * 1024 * 1024) }
        val decoded = timed("decode") { ImportCharset.decode(page.bytes, page.contentType, html = page.bytes.take(1024).toByteArray().toString(Charsets.UTF_8).trimStart().removePrefix("\uFEFF").startsWith("<")) }
        val warnings = decoded.warnings.toMutableList(); var base = page.finalUrl; var title = "URLから読み込んだステージ"; var frames = emptyList<String>()
        val games: List<ExtractedGame>
        if (decoded.text.trimStart().startsWith("{") || page.contentType?.contains("application/json", true) == true) {
            val root = timed("json") { ImportJson.objectValue(decoded.text) }
            val normalized = if ("params" in root) root else if ("stages" in root) buildJsonObject { put("params", JsonObject(emptyMap())); put("advanced-map", root) } else root
            games = listOf(ExtractedGame("JSON", page.finalUrl, 1, "Direct JSON", normalized))
        } else {
            progress("HTMLとJavaScriptを静的解析しています")
            val html = timed("htmlAndJavaScript") { MasaoHtmlExtractor.extract(decoded.text, page.finalUrl, cancellation) { url ->
                try {
                    val script = timed("scriptFetch") { fetch(url, 2 * 1024 * 1024) }; val text = timed("decode") { ImportCharset.decode(script.bytes, script.contentType, false) }; warnings += text.warnings
                    val engine = RuntimeProfiles.byHash(script.sha256) != null || script.sha256.equals(bundledRuntimeHash, true) || text.text.length > 128_000 && text.text.contains("CanvasMasao") && text.text.contains("MasaoConstruction")
                    if (engine) {
                        val exact = RuntimeProfiles.byHash(script.sha256) != null || script.sha256.equals(bundledRuntimeHash, true)
                        engines += buildJsonObject { put("url", url); put("sha256", script.sha256); put("bundledMatch", exact); put("version", Regex("v[3-9]\\.[0-9]+\\.[0-9]+").findAll(text.text).lastOrNull()?.value ?: "unknown") }
                        if (!exact) warnings += "取得先のRuntimeは同梱原本と異なります。Androidでは同梱原本を使用します"
                    }
                    MasaoHtmlExtractor.Script(script.finalUrl, text.text, engine)
                } catch (e: java.util.concurrent.CancellationException) { throw e } catch (e: Exception) { warnings += "外部JavaScriptを取得できません: $url: ${e.message}"; null }
            } }
            html.timingsMs.forEach { (key,ms) -> timings[key] = timings.getOrDefault(key,0) + ms }; base = html.baseUrl; title = html.title.ifBlank { title }; games = html.games; warnings += html.warnings; frames = html.frames
        }
        if (decoded.text.trimStart().startsWith("<")) RuntimeDetector.references(decoded.text).filter(RuntimeDetector::knownFilename).forEach { reference ->
            runCatching {
                val url = RemoteUrlPolicy.resolve(base, reference)
                if (engines.none { it.jsonObject["url"]?.jsonPrimitive?.content == url }) {
                    val script = fetch(url, 2 * 1024 * 1024)
                    engines += buildJsonObject { put("url", url); put("sha256", script.sha256); put("bundledMatch", RuntimeProfiles.byHash(script.sha256) != null) }
                }
            }.onFailure { if (it is java.util.concurrent.CancellationException) throw it; warnings += "Runtime hashを確認できません: ${it.message}" }
        }
        require(games.size <= 32)
        if (games.isEmpty()) warnings += "静的に抽出できるGame候補がありません。動的生成や別フレームのページを確認してください"
        var candidateCells = 0L
        val candidates = games.mapIndexed { index, initial ->
            cancellation.check(); progress("候補 ${index + 1}/${games.size} · マップと素材を確認しています")
            val issues = mutableListOf<String>(); var game = initial; var root = game.root
            if (game.advancedUrl != null && root != null) try {
                val resource = timed("advancedMapFetch") { fetch(RemoteUrlPolicy.resolve(base, game.advancedUrl!!), 8 * 1024 * 1024) }
                val mapText = timed("decode") { ImportCharset.decode(resource.bytes, resource.contentType, false) }; issues += mapText.warnings
                val advanced = timed("mapJson") { ImportJson.objectValue(mapText.text) }
                root = JsonObject(root + ("advanced-map" to advanced)); game = game.copy(root = root)
            } catch (e: java.util.concurrent.CancellationException) { throw e } catch (e: Exception) { issues += "外部advanced-mapを取得できません: ${e.message}"; root = null; game = game.copy(status = ExtractionStatus.DynamicUnsupported, confidence = ImportConfidence.Unsupported) }
            val detection = RuntimeDetector.inspect(root, decoded.text.takeIf { it.trimStart().startsWith("<") }.orEmpty(), JsonArray(engines))
            val project = if (root == null) null else timed("validate") { runCatching { val advanced = root["advanced-map"] as? JsonObject; val estimated = advanced?.get("stages")?.jsonArray?.sumOf { entry -> val s = entry.jsonObject; val size = s.getValue("size").jsonObject; size.getValue("x").jsonPrimitive.long * size.getValue("y").jsonPrimitive.long * s.getValue("layers").jsonArray.size } ?: (4L * 180 * 30 * 2); require(estimated in 1..1_000_000 && candidateCells + estimated <= 1_000_000) { "全候補合計の100万セル上限を超えました" }; candidateCells += estimated; MasaoAdapter.decode(root, if (games.size == 1) title else "$title · ${game.label}").let { p -> if (detection.family == null) p else p.copy(runtimeFamily = detection.family) } }.getOrElse { issues += "マップの検証に失敗しました: ${it.message}"; null } }
            val assets = mutableListOf<RemoteAsset>()
            if (project != null) timed("assets") {
                val references = linkedSetOf<String>()
                project.parameters.filterKeys { it.startsWith("filename_") }.values.filter { it.isNotBlank() }.forEach(references::add)
                project.stages.forEach { stage -> stage.layers.forEach { layer -> references += (layer.extra["src"] as? JsonPrimitive)?.content ?: project.parameters[if (layer.kind == LayerKind.MAIN) "filename_pattern" else "filename_mapchip"] ?: if (layer.kind == LayerKind.MAIN) "pattern.gif" else "mapchip.gif" } }
                // Runtime uses these implicit screen images even when omitted by params.
                listOf("filename_title" to "title.gif", "filename_ending" to "ending.gif", "filename_gameover" to "gameover.gif").forEach { (key, default) -> references += project.parameters[key] ?: default }
                fun collect(value: JsonElement, depth: Int = 0) {
                    require(depth < 64)
                    when (value) {
                        is JsonObject -> value.forEach { (key, entry) ->
                            if ((key.startsWith("filename_") || key in setOf("src", "image", "imageSrc")) && entry is JsonPrimitive && entry.isString && entry.content.isNotBlank()) references += entry.content
                            else if (entry is JsonObject || entry is JsonArray) collect(entry, depth + 1)
                        }
                        is JsonArray -> value.forEach { if (it is JsonObject || it is JsonArray) collect(it, depth + 1) }
                        else -> Unit
                    }
                }
                collect(project.advancedExtra); collect(project.runtimeExtra)
                require(references.size <= 64) { "素材参照が64件を超えました" }
                for (ref in references) {
                    cancellation.check()
                    val audio = project.parameters.any { (key, value) -> value == ref && (key.startsWith("filename_se_") || key.startsWith("filename_fx_")) }
                    val variants = if (audio && !ref.contains('?') && !ref.contains('#')) listOf("wav", "mp3", "ogg").map { ref.substringBeforeLast('.', ref) + ".$it" } else listOf(ref)
                    for (reference in variants) {
                        var url: String? = null
                        try {
                            url = RemoteUrlPolicy.resolve(base, reference); val resource = timed("assetFetch") { fetch(url, 8 * 1024 * 1024) }
                            val format = ImportedAssetFormats.detect(resource.bytes) ?: error("画像 / WAV / MP3 / Ogg以外の素材は保存できません")
                            require(!audio || format in setOf("wav", "mp3", "ogg")) { "音声参照の応答形式が違います" }
                            require(audio || format !in setOf("wav", "mp3", "ogg")) { "画像参照の応答形式が違います" }
                            val hashes = familyBundledHashes[project.runtimeFamily] ?: if (project.runtimeFamily == RuntimeFamily.FX) bundledHashes else emptyMap()
                            val bundled = hashes.entries.firstOrNull { it.value.equals(resource.sha256, true) }?.key
                            assets += RemoteAsset(reference, url, if (bundled == null) RemoteAssetStatus.Downloaded else RemoteAssetStatus.BundledIdentical,
                                if (bundled == null) resource.bytes else null, format, resource.sha256, bundled)
                        } catch (e: java.util.concurrent.CancellationException) { throw e } catch (e: Exception) {
                            assets += RemoteAsset(reference, url, if (url == null || e.message?.contains("以外") == true) RemoteAssetStatus.Unsupported else RemoteAssetStatus.Missing, error = e.message)
                        }
                    }
                }
            }
            RemoteCandidate(game, project, assets, (game.warnings + issues).distinct(), project?.let { OriginalRuntimeCompatibilityValidator.inspect(it) }, detection)
        }
        timings["total"] = (System.nanoTime() - start) / 1_000_000
        return RemoteImportResult(source, page.finalUrl, title, decoded.charset, base, candidates, warnings.distinct(), frames, JsonArray(resources), JsonArray(engines), timings, bytes)
        }
}

    /** Builds a fresh UUID and passive files; never writes a repository or executes remote source. */
    fun prepare(result: RemoteImportResult, index: Int, allowWarnings: Boolean, selectedFamily: RuntimeFamily? = result.candidates[index].detection.family): PreparedRemoteImport { return PerformanceSections.span("RemoteImportPrepare") {
        val candidate = result.candidates[index]; require(candidate.importable) { "この候補は静的に取り込めません" }
        require(allowWarnings || !candidate.needsWarningApproval && result.warnings.isEmpty()) { "警告を確認して「警告を承知して取り込む」を選んでください" }
        requireNotNull(selectedFamily) { "Runtime FamilyがAmbiguous / Unknownです。作品形式を選択してください" }
        var project = candidate.project!!.copy(id = UUID.randomUUID().toString(), modifiedAt = System.currentTimeMillis(), runtimeFamily = selectedFamily)
        val files = linkedMapOf<String, ByteArray>(); val local = linkedMapOf<String, String>(); val formats = linkedMapOf<String, String>(); val replacements = linkedMapOf<String, String>()
        candidate.assets.forEach { asset ->
            val format = asset.format ?: return@forEach
            if (asset.status == RemoteAssetStatus.BundledIdentical) { replacements[asset.reference] = asset.bundledName!!; return@forEach }
            if (asset.status != RemoteAssetStatus.Downloaded) return@forEach
            val audio = format in setOf("wav", "mp3", "ogg")
            val hash = if (audio) GeometryRevision.hashText(asset.reference.substringBeforeLast('.')).take(16) else asset.sha256!!.take(16)
            val name = "remote-$hash.$format"; val key = asset.sha256!!.take(40)
            local[name] = key; formats[key] = format; files["$key.$format"] = asset.bytes!!; replacements[asset.reference] = name
        }
        val parameters = project.parameters.mapValues { (key, value) ->
            if (key.startsWith("filename_se_") || key.startsWith("filename_fx_")) {
                val base = value.substringBeforeLast('.', value)
                val replacement = listOf("wav", "mp3", "ogg").firstNotNullOfOrNull { replacements["$base.$it"] }
                replacement?.substringBeforeLast('.')?.plus(".au") ?: value
            } else replacements[value] ?: value
        }.toMutableMap()
        listOf("filename_title" to "title.gif", "filename_ending" to "ending.gif", "filename_gameover" to "gameover.gif", "filename_pattern" to "pattern.gif").forEach { (key, default) ->
            if (key !in parameters && default in replacements) parameters[key] = replacements.getValue(default)
        }
        val stages = project.stages.map { stage -> stage.copy(layers = stage.layers.map { layer ->
            val reference = (layer.extra["src"] as? JsonPrimitive)?.content ?: project.parameters[if (layer.kind == LayerKind.MAIN) "filename_pattern" else "filename_mapchip"] ?: if (layer.kind == LayerKind.MAIN) "pattern.gif" else "mapchip.gif"
            val target = replacements[reference]
            if (target == null) layer else layer.copy(extra = JsonObject(layer.extra + ("src" to JsonPrimitive(target))), editorAsset = local[target])
        }) }
        val provenance = buildJsonObject {
            put("version", 1); put("sourceUrl", result.sourceUrl); put("finalUrl", result.finalUrl); put("baseUrl", result.baseUrl); put("importedAt", project.modifiedAt)
            put("runtimeDetection", candidate.detection.encode()); put("selectedFamily", selectedFamily.name)
            put("charset", result.charset); put("candidate", index); put("type", candidate.game.type); put("source", candidate.game.source); put("line", candidate.game.line); put("column", candidate.game.column)
            candidate.game.sourceExcerpt?.let { put("unresolvedSource", it) }; put("confidence", candidate.game.confidence.name); put("extraction", candidate.game.status.name); put("resources", result.resources); put("engines", result.engines)
            put("warnings", JsonArray((result.warnings + candidate.warnings).map(::JsonPrimitive)))
            put("assets", JsonArray(candidate.assets.map { asset -> buildJsonObject { put("reference", asset.reference); put("url", asset.url ?: ""); put("status", asset.status.name); put("sha256", asset.sha256 ?: ""); put("localReference", replacements[asset.reference] ?: ""); put("error", asset.error ?: "") } }))
            put("rightsNotice", "取得元作品・第三者素材の利用条件を確認してください。同梱標準素材の再頒布条件は第三者作品へ自動的に適用されません。")
        }
        fun rewrite(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(value.mapValues { (key, entry) ->
                if ((key.startsWith("filename_") || key in setOf("src", "image", "imageSrc")) && entry is JsonPrimitive && entry.isString && entry.content in replacements) JsonPrimitive(replacements.getValue(entry.content)) else rewrite(entry)
            })
            is JsonArray -> JsonArray(value.map(::rewrite))
            else -> value
        }
        project = project.copy(stages = stages, parameters = parameters, advancedExtra = rewrite(project.advancedExtra).jsonObject,
            runtimeExtra = rewrite(project.runtimeExtra).jsonObject, localAssets = local, assetFormats = formats, provenance = provenance)
        val session = EditorSession(layer = stages[0].layers.indexOfFirst { it.kind == LayerKind.MAIN }, camera = Camera(y = (stages[0].height - 10).coerceAtLeast(0).toFloat()))
        return PreparedRemoteImport(Workspace(project, session), files)
        }
}
}
data class PreparedRemoteImport(val workspace: Workspace, val files: Map<String, ByteArray>)



