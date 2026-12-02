package jp.masaomaker.core

import kotlinx.serialization.json.*

enum class CompatibilityStatus { Compatible, CompatibleWithStandardExtension, RequiresExternalAssets, Incompatible }
enum class CompatibilitySeverity { WARNING, ERROR }
data class CompatibilityFinding(val code: String, val message: String, val severity: CompatibilitySeverity = CompatibilitySeverity.WARNING,
    val stage: Int? = null, val layer: Int? = null, val cell: Cell? = null, val parameter: String? = null, val asset: String? = null)
data class CompatibilityReport(val status: CompatibilityStatus, val findings: List<CompatibilityFinding>, val runtimeFamily: RuntimeFamily = RuntimeFamily.FX) {
    val canExport get() = findings.none { it.severity == CompatibilitySeverity.ERROR }
}

/** Static evidence only. A warning is not a prediction that arbitrary user JavaScript is correct. */
object OriginalRuntimeCompatibilityValidator {
    val standardAssets = setOf("pattern.gif", "mapchip.gif", "title.gif", "ending.gif", "gameover.gif", "haikei.gif", "chizu.gif", "pattern_pc3.gif",
        "haikei_front.gif", "haikei_front_h960.gif", "haikei_second.gif", "haikei_w1024.gif", "CanvasMasao.js") + StandardSounds.references
    val extensionKeys = setOf("extensions", "userJS", "userJSCallback", "scripts", "highscoreCallback", "runtimeOptions")
    private val ownedKeys = setOf("editorSession", "editorState", "androidRuntime", "runtimeGateway", "playFromHere", "runtimeTelemetry", "projectArchive", "runtimeFamily", "capabilityMatrix", "conversionReport", "runtimeDetection")
    fun inspect(project: MasaoProject, availableAssetKeys: Set<String>? = null): CompatibilityReport {
        return project.runtimeProfile.adapter.validate(project, availableAssetKeys)
    }
    internal fun inspectFx(project: MasaoProject, availableAssetKeys: Set<String>? = null): CompatibilityReport {
        val findings = mutableListOf<CompatibilityFinding>()
        if (project.provenance?.get("extraction")?.jsonPrimitive?.content == "Partial") findings += CompatibilityFinding("partial-import", "URL取込の一部optionsは未解決です。公開出力では抽出できた値のみを使用します。取込元に残るコードと利用条件を確認してください。")
        fun error(code: String, message: String, stage: Int? = null, layer: Int? = null, cell: Cell? = null, parameter: String? = null, asset: String? = null) {
            findings += CompatibilityFinding(code, message, CompatibilitySeverity.ERROR, stage, layer, cell, parameter, asset)
        }
        if (project.stages.size > 4) error("stage-limit", "Original Runtimeは4ステージまでです。${project.stages.size}ステージは保存・Archiveで保持できます。", stage = 4)
        listOf("stage_max", "stage_kaishi").forEach { key -> project.parameters[key]?.let { value ->
            if (value.toIntOrNull() !in 1..4) error("stage-parameter", "$key は1〜4の元Runtime表現が必要です。", parameter = key)
        } }
        ownedKeys.intersect(project.runtimeExtra.keys).forEach { error("editor-leak", "Editor専用フィールド $it を公開Runtimeデータに含められません。") }
        val custom = project.advancedExtra["customParts"] as? JsonObject
        if (project.advancedExtra["customParts"] != null && custom == null) error("custom-shape", "customPartsはObjectである必要があります。")
        val resolved = mutableSetOf<String>()
        custom?.let { definitions ->
            repeat(definitions.size) {
                definitions.forEach { (id, value) ->
                    val parent = (value as? JsonObject)?.get("extends") as? JsonPrimitive
                    if (parent != null && ((parent.intOrNull in OriginalRuntimeNativeCodes.extensibleEnemies && !parent.isString) || parent.content in resolved)) resolved += id
                }
            }
            definitions.forEach { (id, value) ->
                if (id !in resolved) error("custom-inheritance", "Custom part $id のextendsが欠落・未定義・循環、または原本で拡張できないnative codeです。")
                else if ((value as? JsonObject)?.get("extends")?.jsonPrimitive?.intOrNull != null)
                    findings += CompatibilityFinding("custom-native", "Custom part $id は元Runtimeのnative codeを参照します。プロパティと拡張可否を原本で確認してください。")
            }
        }
        val external = linkedSetOf<String>()
        fun asset(name: String, si: Int? = null, li: Int? = null, key: String? = null, parameter: String? = null) {
            if (name.isBlank()) return
            val localKey = key ?: project.localAssets[name]
            if (localKey != null) {
                if (availableAssetKeys != null && localKey !in availableAssetKeys) error("missing-local-asset", "必須のローカル素材がありません: $name", si, li, parameter = parameter, asset = name)
                else findings += CompatibilityFinding("asset-delivery", "参照画像 $name を公開ファイルと一緒に配置してください。", stage = si, layer = li, parameter = parameter, asset = name)
            } else if (name.removePrefix("./") !in standardAssets && external.add(name)) {
                findings += CompatibilityFinding("external-asset", "外部素材の存在は静的に確認できません: $name", stage = si, layer = li, parameter = parameter, asset = name)
            }
        }
        project.parameters.filterKeys { it.startsWith("filename_") }.forEach { (key, name) -> asset(name, parameter = key) }
        project.stages.forEachIndexed { si, stage -> stage.layers.forEachIndexed { li, layer ->
            val reference = (layer.extra["src"] as? JsonPrimitive)?.content ?: project.parameters[if (layer.kind == LayerKind.MAIN) "filename_pattern" else "filename_mapchip"] ?: if (layer.kind == LayerKind.MAIN) "pattern.gif" else "mapchip.gif"
            asset(reference, si, li, layer.editorAsset)
            val unknown = linkedSetOf<TileCode>()
            layer.rows.forEachIndexed { y, row -> row.forEachIndexed { x, tile ->
                if (tile is TileCode.Custom && tile.id !in custom.orEmpty() && unknown.add(tile)) error("undefined-custom", "配置したCustom part ${tile.id} が未定義です。", si, li, Cell(x, y))
                if (tile is TileCode.Number && layer.kind == LayerKind.MAIN && tile.value !in knownPlacementCodes && unknown.add(tile))
                    findings += CompatibilityFinding("unknown-tile", "配置コード ${tile.value} は保持します。原本または標準拡張での意味を確認してください。", stage = si, layer = li, cell = Cell(x, y))
            } }
        } }
        ConstructionParameters.issues(project).forEach { issue ->
            findings += CompatibilityFinding("parameter-value", issue.message, parameter = issue.key)
        }
        val unknownParams = project.parameters.keys.filter { it !in knownParameterKeys && !it.startsWith("filename_") && !MasaoAdapter.isMapParameter(it) }
        if (unknownParams.isNotEmpty()) findings += CompatibilityFinding("unknown-parameters", "未確認paramをそのまま保持します: ${unknownParams.joinToString()}", parameter = unknownParams.first())
        val extension = project.runtimeExtra.keys.any { it in extensionKeys } || custom?.isNotEmpty() == true
        if (project.runtimeExtra.keys.any { it in extensionKeys }) findings += CompatibilityFinding("standard-extension", "元Runtimeの標準JS拡張です。HTMLはユーザー指定のJSソース・callback・extensionを通常のJavaScriptとして実行します。外部scriptも一緒に配置してください。コードの正しさは静的に保証できません。Android Test Playでは未信頼JSを実行できません。")
        val unknownRoot = project.runtimeExtra.keys - extensionKeys - project.runtimeExtra.keys.filter { it.startsWith("bc-") }.toSet()
        if (unknownRoot.isNotEmpty()) findings += CompatibilityFinding("unknown-fields", "未知フィールドを保持します: ${unknownRoot.joinToString()}。元Runtimeでの利用は静的に判定できません。")
        return CompatibilityReport(when {
            findings.any { it.severity == CompatibilitySeverity.ERROR } -> CompatibilityStatus.Incompatible
            external.isNotEmpty() || findings.any { it.code == "asset-delivery" } -> CompatibilityStatus.RequiresExternalAssets
            extension -> CompatibilityStatus.CompatibleWithStandardExtension
            else -> CompatibilityStatus.Compatible
        }, findings)
    }
    private val knownPlacementCodes by lazy { Parts.main.map { (it.tile as TileCode.Number).value }.toSet() + setOf(0, 46) }
    private val knownParameterKeys by lazy { ConstructionParameters.all.map { it.key }.toSet() + setOf("stage_max", "stage_kaishi", "stage_select", "layer_mode", "se_switch", "fx_bgm_switch", "j_tokugi", "scroll_area", "view_move_type", "j_muki", "mcs_screen_size") }
}

/** Public boundary; SnapshotCodec and archives deliberately use the lossless adapter directly. */
object RuntimeExport {
    fun json(project: MasaoProject, availableAssetKeys: Set<String>? = null): String {
        requireCompatible(project, availableAssetKeys)
        return project.runtimeProfile.adapter.serialize(project).toString()
    }
    fun html(project: MasaoProject, availableAssetKeys: Set<String>? = null): String {
        requireCompatible(project, availableAssetKeys)
        return project.runtimeProfile.adapter.publicHtml(project)
    }
    private fun requireCompatible(project: MasaoProject, keys: Set<String>?) {
        val report = OriginalRuntimeCompatibilityValidator.inspect(project, keys)
        require(report.canExport) { report.findings.filter { it.severity == CompatibilitySeverity.ERROR }.joinToString("\n") { it.message } }
    }
}

