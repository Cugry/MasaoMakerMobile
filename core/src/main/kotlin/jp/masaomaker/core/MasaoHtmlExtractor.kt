package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.jsoup.parser.Parser

/** Shared local/remote HTML extraction. Loading resources is injected; this class has no network or WebView. */
object MasaoHtmlExtractor {
    data class Script(val name: String, val text: String, val engine: Boolean = false, val firstLine: Int = 1, val firstColumn: Int = 1)
    data class Result(val title: String, val baseUrl: String, val games: List<ExtractedGame>, val warnings: List<String>, val frames: List<String>, val timingsMs: Map<String,Long>)
    fun extract(html: String, documentUrl: String = "https://local-import.invalid/index.html", cancellation: ImportCancellation = ImportCancellation(),
        loadScript: ((String) -> Script?)? = null): Result {
        require(html.toByteArray().size <= 2 * 1024 * 1024 && html.count { it == '<' } <= 40_000) { "HTML解析のサイズ上限を超えました" }
        cancellation.check()
        val parser = Parser.htmlParser().setMaxDepth(128).setTrackPosition(true).setTrackErrors(20)
        val parseStart = System.nanoTime(); val document = parser.parseInput(html, documentUrl); val timings = linkedMapOf("htmlParse" to (System.nanoTime()-parseStart)/1_000_000)
        val warnings = mutableListOf<String>(); val games = mutableListOf<ExtractedGame>()
        if (parser.errors.isNotEmpty()) warnings += "HTMLの構文修復を行いました（${parser.errors.size}件）。候補を確認してください"
        val baseReference = document.selectFirst("base[href]")?.attr("href")
        val base = if (baseReference == null) documentUrl else runCatching { RemoteUrlPolicy.resolve(documentUrl, baseReference) }.getOrElse {
            warnings += "base hrefを使用できません。相対参照の取得を中止します: ${it.message}"; baseReference
        }
        val embedded = document.select("script#masao-data[type=application/json]")
        embedded.forEachIndexed { index, element ->
            cancellation.check()
            val root = runCatching { ImportJson.objectValue(element.data()) }.getOrNull()
            games += ExtractedGame("masao-data ${index + 1}", documentUrl, element.sourceRange().start().lineNumber(), "Embedded JSON", root,
                status = if (root != null) ExtractionStatus.Full else ExtractionStatus.DynamicUnsupported,
                confidence = if (root != null) ImportConfidence.High else ImportConfidence.Unsupported,
                warnings = if (root == null) listOf("埋め込みJSONが不正です") else emptyList())
        }
        val analyzer = JavaScriptStaticAnalyzer(cancellation)
        val replacements = mutableListOf<Replacement>(); val helpers = mutableListOf<String>(); val externalScripts = mutableListOf<String>()
        val scripts = document.select("script")
        require(scripts.size <= 64) { "script要素が64件を超えました" }
        scripts.forEachIndexed { index, element ->
            cancellation.check()
            val type = element.attr("type").lowercase()
            if (type.isNotEmpty() && type !in setOf("text/javascript", "application/javascript", "module")) return@forEachIndexed
            if (embedded.isNotEmpty()) return@forEachIndexed // Our exported wrapper is data-driven; its dynamic boot call is not an extra game.
            if (type == "module" || element.hasAttr("async") || element.hasAttr("defer")) warnings += "非同期 / module import: scriptがあります。実行順やモジュール依存は再現しません · $documentUrl:${element.sourceRange().start().lineNumber()}:${element.sourceRange().start().columnNumber()}"
            val src = element.attr("src")
            val script = if (src.isNotEmpty()) {
                val url = runCatching { RemoteUrlPolicy.resolve(base, src) }.getOrElse { warnings += "script URLを取得できません: ${it.message}"; return@forEachIndexed }
                loadScript?.invoke(url) ?: run {
                    if (!RuntimeDetector.knownFilename(src)) { externalScripts += src; warnings += "外部JavaScriptは未取得です: $src" }
                    return@forEachIndexed
                }
            } else Script("$documentUrl#script-${index + 1}", element.data(), firstLine = element.sourceRange().end().lineNumber().coerceAtLeast(1), firstColumn = element.sourceRange().end().columnNumber().coerceAtLeast(1))
            if (script.engine) return@forEachIndexed
            try {
                val parsed = analyzer.analyze(script.text, script.name, script.firstLine, script.firstColumn)
                parsed.timingsMs.forEach { (key,ms) -> timings[key] = timings.getOrDefault(key,0) + ms }; games += parsed.games; replacements += parsed.replacements; helpers += parsed.helpers; warnings += parsed.warnings
            } catch (e: java.util.concurrent.CancellationException) { throw e }
            catch (e: Exception) { warnings += "JavaScriptを静的解析できません: ${script.name}: ${e.message?.take(180)}" }
            catch (_: StackOverflowError) { warnings += "JavaScriptの構文深度が解析上限を超えました" }
        }
        val applets = document.select("applet, object").filter { it.tagName() == "applet" || it.attr("code").contains("masao", true) || it.select("param[name=map0-0]").isNotEmpty() }
        require(applets.size + games.size <= 32) { "Game候補が32件を超えました" }
        applets.forEachIndexed { index, applet ->
            val values = linkedMapOf<String, JsonElement>(); val issues = mutableListOf<String>(); val id = applet.id().ifEmpty { null }
            applet.select("param").filter { it.parents().firstOrNull { parent -> parent.tagName() in setOf("applet", "object") } === applet }.forEach { param ->
                if (!param.hasAttr("name") || !param.hasAttr("value")) issues += "PARAMのname / valueがありません"
                else if (param.attr("name") in values) issues += "重複したPARAM: ${param.attr("name")}" else values[param.attr("name")] = JsonPrimitive(param.attr("value"))
            }
            val calls = replacements.filter { it.id == null || it.id == id }
            val extras = linkedMapOf<String, JsonElement>()
            calls.forEach { call -> extras.putAll(call.options.orEmpty()); issues += call.warnings; if (call.options == null) issues += "replace optionsが未解決です" }
            if (calls.isNotEmpty()) extras.putIfAbsent("bc-use-rounddown", JsonPrimitive(true))
            if (helpers.any { it.isNotBlank() } && calls.any { it.options?.keys?.any { k -> k in OriginalRuntimeCompatibilityValidator.extensionKeys } == true }) extras["userJS"] = JsonPrimitive(helpers.filter { it.isNotBlank() }.joinToString("\n"))
            if (externalScripts.isNotEmpty()) extras["scripts"] = JsonArray(externalScripts.distinct().map(::JsonPrimitive))
            val advanced = extras.remove("advanced-map") ?: extras.remove("advance-map")
            val external = (advanced as? JsonPrimitive)?.takeIf { it.isString }?.content
            val root = JsonObject(extras + mapOf("params" to JsonObject(values)) + if (advanced is JsonObject) mapOf("advanced-map" to advanced) else emptyMap())
            games += ExtractedGame(id ?: "APPLET ${index + 1}", documentUrl, applet.sourceRange().start().lineNumber(), "APPLET/PARAM", root, external,
                if (issues.isEmpty()) ExtractionStatus.Full else ExtractionStatus.Partial,
                if (issues.isEmpty()) ImportConfidence.High else ImportConfidence.Low, issues, id, calls.filter { it.warnings.isNotEmpty() || it.options == null }.joinToString("\n") { it.sourceExcerpt }.takeIf { it.isNotEmpty() })
        }
        val frames = document.select("frame[src], iframe[src]").mapNotNull { runCatching { RemoteUrlPolicy.resolve(base, it.attr("src")) }.getOrNull() }.distinct()
        if (frames.isNotEmpty()) warnings += "frame / iframe内のページがあります。必要なら表示されたURLを別途取り込んでください"
        val mergedGames = games.map { game -> val root = game.root
            if (root != null && root.keys.any { it in OriginalRuntimeCompatibilityValidator.extensionKeys } && helpers.any { it.isNotBlank() })
                game.copy(root = JsonObject(root + ("userJS" to JsonPrimitive(helpers.filter { it.isNotBlank() }.distinct().joinToString("\n"))))) else game
        }
        return Result(document.title().take(160), base, mergedGames.map { if (it.confidence == ImportConfidence.High && warnings.any { w -> w.startsWith("非同期") }) it.copy(confidence = ImportConfidence.Medium) else it }, warnings.distinct(), frames, timings)
    }
    fun importSingle(html: String): JsonObject {
        val result = extract(html)
        val usable = result.games.filter { it.root != null && it.status != ExtractionStatus.DynamicUnsupported }
        require(usable.size == 1 && result.games.size == 1) { "${result.games.size}件の候補があります。複数候補や外部データを含むページはURL取込で確認してください" }
        require(usable.single().advancedUrl == null && usable.single().warnings.none { it.startsWith("重複したPARAM") }) { "外部マップまたは重複PARAMを確認してください" }
        return usable.single().root!!
    }
}




