package jp.masaomaker.core

import kotlinx.serialization.json.*

enum class RuntimeFamily(val label: String) { FX("FX"), V28("Version 2.8") }
enum class Capability { Supported, Unsupported, Unknown }
enum class RuntimeFeature { AdvancedMap, BackgroundLayer, CustomParts, Sound, Extensions, UserCallback, Prediction, ExactReplay, PositionTrace, WorldMap }

/** Source-derived catalog is loaded once; imported raw values are never filtered out of storage. */
object RuntimeCatalog {
    val data: JsonObject by lazy {
        val stream = requireNotNull(javaClass.getResourceAsStream("/masao/runtime-families.json"))
        stream.bufferedReader(Charsets.UTF_8).use { MasaoAdapter.json.parseToJsonElement(it.readText()).jsonObject }
    }
    private val parameters by lazy { data.getValue("parameters").jsonArray.associate { it.jsonObject.let { row -> row.getValue("key").jsonPrimitive.content to row } } }
    val v28Codes by lazy { data.getValue("v28PlacementCodes").jsonArray.map { it.jsonPrimitive.int }.toSet() + setOf(0, 46) }
    val fxCodes by lazy { Parts.main.map { (it.tile as TileCode.Number).value }.toSet() + setOf(0,46) }
    val v28Creation by lazy { data.getValue("v28CreationParameters").jsonObject.mapValues { it.value.jsonPrimitive.content } }
    fun parameter(key: String, family: RuntimeFamily) = parameters[key]?.get(family.name)?.jsonPrimitive?.content?.let(Capability::valueOf) ?: Capability.Unknown
}

interface MasaoRuntimeAdapter {
    fun serialize(project: MasaoProject): JsonObject
    fun publicHtml(project: MasaoProject): String
    fun testData(project: MasaoProject, stage: Int): JsonObject
    fun testHtml(data: JsonObject, telemetry: Boolean, intervalMs: Int, replayScript: String): String
    fun validate(project: MasaoProject, assets: Set<String>?): CompatibilityReport
}

data class RuntimeProfile(val family: RuntimeFamily, val runtimeFile: String, val runtimeHash: String,
    val assetDirectory: String, val bundledAssets: Set<String>, val capabilities: Map<RuntimeFeature, Capability>,
    val fixedSize: Pair<Int, Int>?, val adapter: MasaoRuntimeAdapter) {
    val maxStages = 4
    val physicsNamespace get() = "${family.name}/standard-ground"
    fun feature(feature: RuntimeFeature) = capabilities[feature] ?: Capability.Unknown
    fun assetPath(name: String) = "$assetDirectory/$name"
    fun parameter(key: String) = RuntimeCatalog.parameter(key, family)
    fun tile(tile: TileCode, kind: LayerKind = LayerKind.MAIN): Capability = when {
        kind == LayerKind.MAPCHIP -> feature(RuntimeFeature.BackgroundLayer)
        tile is TileCode.Custom -> feature(RuntimeFeature.CustomParts)
        tile is TileCode.Number && tile.value in setOf(0, 46) -> Capability.Supported
        family == RuntimeFamily.V28 && tile is TileCode.Number -> if (tile.value in RuntimeCatalog.v28Codes) Capability.Supported else if (tile.value in RuntimeCatalog.fxCodes) Capability.Unsupported else Capability.Unknown
        else -> if (tile is TileCode.Number && tile.value in RuntimeCatalog.fxCodes) Capability.Supported else Capability.Unknown
    }
    val parameterCatalog by lazy { ConstructionParameters.all.filter { parameter(it.key) == Capability.Supported } }
    val creationParameters get() = when (family) {
        RuntimeFamily.FX -> mapOf("filename_pattern" to "pattern.gif", "layer_mode" to "1", "stage_max" to "1")
        RuntimeFamily.V28 -> RuntimeCatalog.v28Creation
    }
    fun executionIdentity(data: JsonObject) = GeometryRevision.hashText(GeometryRevision.canonical(buildJsonObject {
        put("runtimeFamily", family.name); put("runtimeHash", runtimeHash); put("data", data)
    }))
}

object RuntimeProfiles {
    val fx = RuntimeProfile(RuntimeFamily.FX, "CanvasMasao.js", WebPublish.RUNTIME_HASH, "masao",
        OriginalRuntimeCompatibilityValidator.standardAssets + "NOTICE.txt", RuntimeFeature.entries.associateWith { Capability.Supported }, null, FxRuntimeAdapter)
    val v28 = RuntimeProfile(RuntimeFamily.V28, "CanvasMasao_v28.js", "648221489a47b11f52ea83e6fca6c3a9af8bdd9d26767133698743f454f12feb", "masao-v28",
        setOf("CanvasMasao_v28.js", "pattern.gif", "title.gif", "ending.gif", "gameover.gif", "NOTICE.txt"),
        mapOf(RuntimeFeature.AdvancedMap to Capability.Unsupported, RuntimeFeature.BackgroundLayer to Capability.Unsupported,
            RuntimeFeature.CustomParts to Capability.Unsupported, RuntimeFeature.Sound to Capability.Unsupported,
            RuntimeFeature.Extensions to Capability.Supported, RuntimeFeature.UserCallback to Capability.Unsupported,
            RuntimeFeature.Prediction to Capability.Unknown, RuntimeFeature.ExactReplay to Capability.Unsupported,
            RuntimeFeature.PositionTrace to Capability.Supported, RuntimeFeature.WorldMap to Capability.Unknown), 180 to 30, V28RuntimeAdapter)
    fun get(family: RuntimeFamily) = when (family) { RuntimeFamily.FX -> fx; RuntimeFamily.V28 -> v28 }
    fun byHash(hash: String?) = listOf(fx, v28).firstOrNull { it.runtimeHash == hash }
}
val MasaoProject.runtimeProfile get() = RuntimeProfiles.get(runtimeFamily)

object FxRuntimeAdapter : MasaoRuntimeAdapter {
    override fun serialize(project: MasaoProject) = MasaoAdapter.exportObject(project)
    override fun publicHtml(project: MasaoProject) = MasaoAdapter.exportHtml(project)
    override fun testData(project: MasaoProject, stage: Int) = RuntimeDocument.fxData(project, stage)
    override fun testHtml(data: JsonObject, telemetry: Boolean, intervalMs: Int, replayScript: String) = RuntimeDocument.html(data, telemetry, intervalMs, replayScript)
    override fun validate(project: MasaoProject, assets: Set<String>?) = OriginalRuntimeCompatibilityValidator.inspectFx(project, assets)
}

/** Version 2.8 has its own legacy row serializer, constructor and validator. */
object V28RuntimeAdapter : MasaoRuntimeAdapter {
    override fun serialize(project: MasaoProject): JsonObject {
        require(project.stages.size <= 4)
        val params = project.parameters.filterKeys { !MasaoAdapter.isMapParameter(it) }.toMutableMap()
        project.stages.first().layers.firstOrNull { it.kind == LayerKind.MAIN }?.let { layer ->
            if (layer.useDefaultSprite) params["filename_pattern"] = "pattern.gif"
            else layer.extra["src"]?.jsonPrimitive?.content?.let { params["filename_pattern"] = it }
        }
        project.stages.forEachIndexed { si, stage ->
            require(stage.width == 180 && stage.height == 30 && stage.layers.size == 1 && stage.layers.single().kind == LayerKind.MAIN)
            val suffix = listOf("", "-s", "-t", "-f")[si]
            stage.layers.single().rows.forEachIndexed { y, row -> row.chunked(60).forEachIndexed { segment, tiles ->
                params["map$segment-$y$suffix"] = tiles.joinToString("") { tile ->
                    require(tile is TileCode.Number && tile.value in RuntimeCatalog.v28Codes) { "V28で表現できない配置コードです" }
                    if (tile.value == 0) "." else tile.value.toChar().toString()
                }
            } }
        }
        params.putIfAbsent("stage_max", project.stages.size.toString())
        return JsonObject(project.runtimeExtra + ("params" to JsonObject(params.mapValues { JsonPrimitive(it.value) })))
    }
    override fun publicHtml(project: MasaoProject): String {
        val safe = serialize(project).toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        val title = project.title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val scripts = (project.runtimeExtra["scripts"] as? JsonArray).orEmpty().joinToString("") {
            "<script src=\"${it.jsonPrimitive.content.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")}\"></script>"
        }
        return """<!doctype html><html lang="ja"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>$title</title></head><body><div id="game"></div><script id="masao-data" type="application/json">$safe</script><script src="CanvasMasao_v28.js"></script>$scripts<script>const data=JSON.parse(document.getElementById('masao-data').textContent),options={};Object.keys(data).filter(k=>k.startsWith('bc-')).forEach(k=>options[k]=data[k]);if(typeof data.runtimeOptions==='string')Object.assign(options,(0,eval)('('+data.runtimeOptions+')'));if(typeof data.highscoreCallback==='string')options.highscoreCallback=(0,eval)('('+data.highscoreCallback+')');if(Array.isArray(data.extensions))options.extensions=data.extensions.map(e=>typeof e==='string'?(0,eval)(e):e&&typeof e.inject==='string'?Object.assign({},e,{inject:(0,eval)('('+e.inject+')')}):e);new CanvasMasao.Game(data.params,'game',options);</script></body></html>"""
    }
    override fun testData(project: MasaoProject, stage: Int): JsonObject {
        require(stage in project.stages.indices)
        require(project.runtimeExtra.keys.none { it in OriginalRuntimeCompatibilityValidator.extensionKeys }) { "Android Test Playでは未信頼の拡張JSを実行できません。" }
        require(project.provenance?.get("extraction")?.jsonPrimitive?.content != "Partial") { "未解決の取込optionsがあります" }
        val report = validate(project, null); require(report.canExport) { report.findings.filter { it.severity == CompatibilitySeverity.ERROR }.joinToString("\n") { it.message } }
        return serialize(project.copy(parameters = project.parameters + mapOf("stage_max" to project.stages.size.toString(), "stage_kaishi" to (stage + 1).toString(), "stage_select" to "1")))
    }
    override fun testHtml(data: JsonObject, telemetry: Boolean, intervalMs: Int, replayScript: String) = V28TestDocument.html(data, telemetry, intervalMs, replayScript)
    override fun validate(project: MasaoProject, assets: Set<String>?) = V28Compatibility.inspect(project, assets)
}

object V28Compatibility {
    fun inspect(project: MasaoProject, assets: Set<String>?): CompatibilityReport {
        val p = project.runtimeProfile
        val findings = mutableListOf<CompatibilityFinding>()
        fun error(code: String, message: String, si: Int? = null, li: Int? = null, cell: Cell? = null, param: String? = null) {
            findings += CompatibilityFinding(code, message, CompatibilitySeverity.ERROR, si, li, cell, param)
        }
        if (project.stages.size > p.maxStages) error("stage-limit", "Version 2.8は4ステージまでです")
        if (project.parameters["stage_select"] == "2") error("v28-world-map-unknown", "Version 2.8の地図選択（chizu）は未検証です。設定値を保持しますが、実行・公開を停止します。", param = "stage_select")
        if (project.advancedExtra.isNotEmpty()) error("v28-advanced", "Version 2.8にはadvanced-map / customPartsの読込処理がありません。データは保存で保持します。")
        val imageReferences = project.stages.flatMap { s -> s.layers.filter { it.kind == LayerKind.MAIN }.map { l ->
            l.editorAsset ?: if (l.useDefaultSprite) "pattern.gif" else l.extra["src"]?.jsonPrimitive?.content ?: project.parameters["filename_pattern"] ?: "pattern.gif"
        } }.distinct()
        if (imageReferences.size > 1) error("v28-stage-images", "Version 2.8は全ステージで一つのパターン画像を使用します。異なるレイヤー画像を保持しています。")
        listOf("filename_pattern", "filename_title", "filename_ending", "filename_gameover").forEach { key ->
            if (project.parameters[key].isNullOrBlank()) error("v28-required-image", "Version 2.8原本に必要な画像paramを設定してください: $key", param = key)
        }
        project.stages.forEachIndexed { si, s ->
            if (s.width != 180 || s.height != 30) error("v28-map-size", "Version 2.8のマップは180×30固定です", si)
            if (s.extra.isNotEmpty()) error("v28-stage-extra", "Version 2.8で未確認のstage metadataを保持しています", si)
            s.layers.forEachIndexed { li, layer ->
                if (layer.kind != LayerKind.MAIN) error("v28-background", "Version 2.8に背景マップレイヤーはありません", si, li)
                if ((layer.extra - "src").isNotEmpty()) error("v28-layer-extra", "Version 2.8で未確認のlayer metadataを保持しています", si, li)
                val seen = mutableSetOf<TileCode>()
                layer.rows.forEachIndexed { y, row -> row.forEachIndexed { x, tile ->
                    if (p.tile(tile, layer.kind) != Capability.Supported && seen.add(tile)) error("v28-tile", "${p.tile(tile, layer.kind)}: 配置コード ${Parts.label(tile)} を保持しています", si, li, Cell(x,y))
                } }
            }
        }
        project.parameters.forEach { (key, value) ->
            if (!MasaoAdapter.isMapParameter(key) && p.parameter(key) != Capability.Supported) error("v28-parameter", "${p.parameter(key)}: $key を保持しています。Version 2.8で使用を確認できません", param = key)
            if (key in setOf("stage_max", "stage_kaishi") && value.toIntOrNull() !in 1..4) error("stage-parameter", "$key は1〜4です", param = key)
        }
        val unsupportedOptions = setOf("userJS", "userJSCallback", "runtimeFamily", "editorSession", "androidRuntime", "runtimeGateway", "runtimeTelemetry", "projectArchive")
        project.runtimeExtra.keys.forEach { key ->
            if (key in unsupportedOptions || key !in OriginalRuntimeCompatibilityValidator.extensionKeys && key !in setOf("bc-loop-setinterval", "bc-use-rounddown") )
                error("v28-option", "Version 2.8で対応を確認できないoption $key を保持しています")
        }
        var external = false
        project.parameters.filterKeys { it.startsWith("filename_") }.forEach { (key, name) ->
            val local = project.localAssets[name]
            if (local != null && assets != null && local !in assets) error("missing-local-asset", "素材がありません: $name", param = key)
            else if (local != null || name.removePrefix("./") !in p.bundledAssets) {
                external = true; findings += CompatibilityFinding("asset-delivery", "画像 $name を同じ構成で配置してください", parameter = key, asset = name)
            }
        }
        return CompatibilityReport(when {
            findings.any { it.severity == CompatibilitySeverity.ERROR } -> CompatibilityStatus.Incompatible
            external -> CompatibilityStatus.RequiresExternalAssets
            project.runtimeExtra.keys.any { it in OriginalRuntimeCompatibilityValidator.extensionKeys } -> CompatibilityStatus.CompatibleWithStandardExtension
            else -> CompatibilityStatus.Compatible
        }, findings, RuntimeFamily.V28)
    }
}
