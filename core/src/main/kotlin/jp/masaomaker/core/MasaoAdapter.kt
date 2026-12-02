package jp.masaomaker.core

import kotlinx.serialization.json.*

object MasaoAdapter {
    val json = Json { prettyPrint = false; isLenient = false }
    private val mapKey = Regex("^(map|layer)[012]-\\d+(-[stf])?$")
    fun tileToJson(tile: TileCode): JsonPrimitive = when (tile) {
        is TileCode.Number -> JsonPrimitive(tile.value)
        is TileCode.Custom -> JsonPrimitive(tile.id)
    }
    fun tileFromJson(value: JsonElement): TileCode {
        val primitive = value as? JsonPrimitive ?: error("タイルは数値またはカスタムIDである必要があります")
        return if (primitive.isString) TileCode.Custom(primitive.content)
        else TileCode.Number(primitive.intOrNull ?: error("タイル数値が不正です"))
    }
    fun import(text: String, title: String = "読み込んだステージ"): MasaoProject {
        require(text.toByteArray(Charsets.UTF_8).size <= 16 * 1024 * 1024) { "入力は16MiB以下にしてください" }
        val clean = text.trim().removePrefix("\uFEFF")
        val root = if (clean.startsWith("<")) importHtml(clean) else json.parseToJsonElement(clean).jsonObject
        return decode(root, title)
    }
    fun decode(root: JsonObject, title: String = "読み込んだステージ"): MasaoProject {
        require("schemaVersion" !in root) { "アプリ専用保存形式は公開インポート形式ではありません" }
        val paramsObject = root["params"] as? JsonObject ?: error("paramsオブジェクトがありません")
        require(paramsObject.size <= 4096 && paramsObject.all { (key, value) -> key.length <= 256 && (value as? JsonPrimitive)?.content?.length?.let { it <= 1_048_576 } == true }) { "paramの項目数または文字数が上限を超えました" }
        val params = paramsObject.mapValues { (_, value) ->
            val p = value as? JsonPrimitive ?: error("paramは文字列である必要があります")
            require(p.isString) { "paramは文字列である必要があります" }; p.content
        }
        val advanced = root["advanced-map"] as? JsonObject
        require(root["advanced-map"] == null || advanced != null) { "advanced-mapが不正です" }
        val stages = if (advanced == null) legacy(params) else {
            val entries = advanced["stages"]?.jsonArray ?: error("stagesがありません")
            require(entries.size in 1..16)
            var cellCount = 0L
            entries.map { entry ->
                val stage = entry.jsonObject
                val size = stage["size"]?.jsonObject ?: error("sizeがありません")
                val w = size["x"]?.jsonPrimitive?.intOrNull ?: error("widthが不正です")
                val h = size["y"]?.jsonPrimitive?.intOrNull ?: error("heightが不正です")
                require(w in 1..4096 && h in 1..4096)
                val layers = stage["layers"]?.jsonArray ?: error("layersがありません")
                require(layers.size in 1..16)
                cellCount += w.toLong() * h * layers.size
                require(cellCount <= 1_000_000) { "合計1,000,000セルを超えています" }
                Stage(w, h, layers.map { layerEntry ->
                    val layer = layerEntry.jsonObject
                    val kind = when (layer["type"]?.jsonPrimitive?.content) {
                        "main" -> LayerKind.MAIN; "mapchip" -> LayerKind.MAPCHIP
                        else -> error("未対応のレイヤー型です。データを削除せず読み込みを中止しました")
                    }
                    val rows = layer["map"]?.jsonArray ?: error("mapがありません")
                    require(rows.size <= h) { "マップ行数がsizeを超えています" }
                    val parsed = rows.map { rowEntry ->
                        val row = rowEntry.jsonArray
                        require(row.size <= w) { "マップ幅がsizeを超えています" }
                        row.map { tileEntry -> tileFromJson(tileEntry).also { tile ->
                            if (kind == LayerKind.MAPCHIP) require(tile is TileCode.Number && tile.value in 0..255)
                        } }
                    }
                    MapLayer(kind, List(h) { y -> List(w) { x -> parsed.getOrNull(y)?.getOrNull(x) ?: EMPTY } },
                        JsonObject(layer - "type" - "map"))
                }, JsonObject((stage - "size" - "layers") +
                    if ((size - "x" - "y").isNotEmpty()) mapOf("size" to JsonObject(size - "x" - "y")) else emptyMap()))
            }
        }
        return MasaoProject(title = title.take(160).ifBlank { "読み込んだステージ" }, stages = stages, parameters = params,
            runtimeExtra = JsonObject(root - "params" - "advanced-map"),
            advancedExtra = JsonObject(advanced?.minus("stages") ?: emptyMap()))
    }
    private fun legacy(params: Map<String, String>): List<Stage> {
        require(params.keys.any { it.startsWith("map0-") }) { "マップデータがありません" }
        val suffixes = listOf("", "-s", "-t", "-f")
        val found = suffixes.indexOfLast { suffix -> params.keys.any { Regex("^map[012]-\\d+${Regex.escape(suffix)}$").matches(it) } } + 1
        val requested = params["stage_max"]?.toIntOrNull() ?: found.coerceAtLeast(1)
        require(requested in 1..4)
        return suffixes.take(maxOf(requested, found)).map { suffix ->
            val main = List(30) { y -> (0..2).flatMap { section ->
                val line = params["map$section-$y$suffix"] ?: ""
                require(line.length <= 60) { "map$section-$y$suffix は60文字を超えています" }
                line.padEnd(60, '.').map { TileCode.Number(it.code) }
            } }
            val layers = mutableListOf(MapLayer(LayerKind.MAIN, main))
            if (params["layer_mode"] == "2" || params.keys.any { it.startsWith("layer") && it.endsWith(suffix) }) {
                val bg = List(30) { y -> (0..2).flatMap { section ->
                    val line = params["layer$section-$y$suffix"] ?: ""
                    require(line.length <= 120 && line.length % 2 == 0)
                    line.padEnd(120, '0').chunked(2).map { token ->
                        TileCode.Number(if (token == "..") 0 else token.toIntOrNull(16) ?: error("背景16進コードが不正です"))
                    }
                } }
                layers.add(0, MapLayer(LayerKind.MAPCHIP, bg))
            }
            Stage(180, 30, layers)
        }
    }
    fun exportObject(project: MasaoProject): JsonObject = JsonObject(project.runtimeExtra + mapOf(
        "params" to JsonObject(project.parameters.mapValues { JsonPrimitive(it.value) }),
        "advanced-map" to JsonObject(project.advancedExtra + ("stages" to JsonArray(project.stages.map { stage ->
            JsonObject(stage.extra + mapOf(
                "size" to JsonObject((stage.extra["size"] as? JsonObject).orEmpty() + mapOf("x" to JsonPrimitive(stage.width), "y" to JsonPrimitive(stage.height))),
                "layers" to JsonArray(stage.layers.map { layer -> JsonObject(layer.extra + mapOf(
                    "type" to JsonPrimitive(if (layer.kind == LayerKind.MAIN) "main" else "mapchip"),
                    "map" to JsonArray(layer.rows.map { row -> JsonArray(row.map(::tileToJson)) })
                )) })
            ))
        })))
    ))
    fun export(project: MasaoProject) = json.encodeToString(JsonObject.serializer(), exportObject(project))
    fun exportHtml(project: MasaoProject): String {
        val data = export(project).replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        val title = project.title.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        // JSON cannot contain functions. User supplied source is only evaluated by the exported page,
        // where the unmodified constructor receives ordinary JavaScript functions/extension objects.
        val scripts = (project.runtimeExtra["scripts"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { v -> v.isString }?.content }
            .joinToString("\n") { name -> "<script src=\"${name.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")}\"></script>" }
        return """<!doctype html><html lang="ja"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>$title</title></head><body><div id="game"></div>
<script id="masao-data" type="application/json">$data</script>
<script src="CanvasMasao.js"></script>$scripts<script>const data=JSON.parse(document.getElementById('masao-data').textContent),options={'advanced-map':data['advanced-map']};Object.keys(data).filter(k=>k.startsWith('bc-')).forEach(k=>options[k]=data[k]);if(typeof data.userJS==='string')(0,eval)(data.userJS);if(typeof data.runtimeOptions==='string')Object.assign(options,(0,eval)('('+data.runtimeOptions+')'),{'advanced-map':data['advanced-map']});['userJSCallback','highscoreCallback'].forEach(k=>{if(typeof data[k]==='string')options[k]=(0,eval)('('+data[k]+')')});if(Array.isArray(data.extensions))options.extensions=data.extensions.map(e=>typeof e==='string'?(0,eval)(e):e&&typeof e.inject==='string'?Object.assign({},e,{inject:(0,eval)('('+e.inject+')')}):e);new CanvasMasao.Game(data.params,'game',options);</script></body></html>"""
    }
    private fun importHtml(html: String): JsonObject = MasaoHtmlExtractor.importSingle(html)
    fun isMapParameter(key: String) = mapKey.matches(key)
}


