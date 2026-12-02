package jp.masaomaker.core

import kotlinx.serialization.json.JsonObject
import java.util.UUID

sealed interface TileCode {
    data class Number(val value: Int) : TileCode { init { require(value >= 0) } }
    data class Custom(val id: String) : TileCode { init { require(id.isNotBlank() && id.length <= 256) } }
}
val EMPTY = TileCode.Number(0)
fun TileCode.isEmpty(kind: LayerKind) = this is TileCode.Number && (value == 0 || (kind == LayerKind.MAIN && value == 46))
enum class LayerKind { MAIN, MAPCHIP }
enum class Tool { DRAW, ERASE, PAN, PICK, RECTANGLE, FILL, SELECT, MOVE }
data class Cell(val x: Int, val y: Int)
data class Camera(val x: Float = 0f, val y: Float = 20f, val zoom: Float = 1f) {
    init { require(x.isFinite() && y.isFinite() && zoom.isFinite() && zoom in .25f..4f) }
}
data class MapLayer(
    val kind: LayerKind, val rows: List<List<TileCode>>, val extra: JsonObject = JsonObject(emptyMap()), val editorAsset: String? = null, val useDefaultSprite: Boolean = false
) {
    init { require(editorAsset == null || editorAsset.matches(Regex("[A-Za-z0-9-]{1,80}"))) }
    val height get() = rows.size
    val width get() = rows.firstOrNull()?.size ?: 0
    operator fun get(cell: Cell): TileCode? = rows.getOrNull(cell.y)?.getOrNull(cell.x)
    fun patchChanges(changes: List<CellChange>, undo: Boolean): MapLayer {
        val edited = arrayOfNulls<MutableList<TileCode>>(height)
        for (change in changes) {
            val x = change.cell.x; val y = change.cell.y
            require(y in rows.indices && x in rows[y].indices) { "マップ範囲外の編集です" }
            val tile = if (undo) change.before else change.after
            require(kind != LayerKind.MAPCHIP || tile is TileCode.Number && tile.value <= 255) { "背景コードは0..255の数値です" }
            val row = edited[y] ?: rows[y].toMutableList().also { edited[y] = it }
            row[x] = tile
        }
        return copy(rows = rows.mapIndexed { y, row -> edited[y] ?: row })
    }
    fun patch(values: Map<Cell, TileCode>): MapLayer {
        require(values.keys.all { get(it) != null }) { "マップ範囲外の編集です" }
        if (kind == LayerKind.MAPCHIP) require(values.values.all { it is TileCode.Number && it.value <= 255 }) { "背景コードは0..255の数値です" }
        val byRow = values.entries.groupBy { it.key.y }
        return copy(rows = rows.mapIndexed { y, row ->
            val edits = byRow[y] ?: return@mapIndexed row
            row.toMutableList().apply { edits.forEach { (cell, tile) -> this[cell.x] = tile } }.toList()
        })
    }
}
data class Stage(val width: Int, val height: Int, val layers: List<MapLayer>, val extra: JsonObject = JsonObject(emptyMap())) {
    init {
        require(width in 1..4096 && height in 1..4096)
        require(layers.size in 1..16 && layers.count { it.kind == LayerKind.MAIN } == 1)
        require(layers.all { it.height == height && it.rows.all { row -> row.size == width } })
    }
}
data class MasaoProject(
    val id: String = UUID.randomUUID().toString(), val title: String = "新しいステージ",
    val modifiedAt: Long = System.currentTimeMillis(), val stages: List<Stage>,
    val parameters: Map<String, String> = emptyMap(),
    val runtimeExtra: JsonObject = JsonObject(emptyMap()), val advancedExtra: JsonObject = JsonObject(emptyMap()),
    val localAssets: Map<String, String> = emptyMap(), val assetFormats: Map<String, String> = emptyMap(), val provenance: JsonObject? = null,
    val lineageId: String = id, val runtimeFamily: RuntimeFamily = RuntimeFamily.FX
) {
    init {
        require(id.matches(Regex("[A-Za-z0-9-]{1,80}")))
        require(lineageId.matches(Regex("[A-Za-z0-9-]{1,80}")))
        require(title.isNotBlank() && title.length <= 160)
        require(stages.size in 1..16)
        require(stages.sumOf { it.width.toLong() * it.height * it.layers.size } <= 1_000_000)
        require(assetFormats.size <= 128 && assetFormats.all { (key, value) -> key.matches(Regex("[A-Za-z0-9-]{1,80}")) && value in ImportedAssetFormats.mimeTypes })
        require(provenance == null || provenance.toString().length <= 256 * 1024)
        require(localAssets.size <= 128 && localAssets.all { (name, key) -> name.length <= 256 && key.matches(Regex("[A-Za-z0-9-]{1,80}")) })
    }
    fun assetFilename(key: String) = "$key.${assetFormats[key] ?: "png"}"
    fun replaceLayer(stage: Int, layer: Int, replacement: MapLayer) = copy(stages = stages.mapIndexed { i, s ->
        if (i != stage) s else s.copy(layers = s.layers.mapIndexed { j, l -> if (j == layer) replacement else l })
    })
    companion object {
        fun blank(title: String = "新しいステージ", width: Int = 180, height: Int = 30, runtimeFamily: RuntimeFamily = RuntimeFamily.FX): MasaoProject {
            val profile = RuntimeProfiles.get(runtimeFamily)
            require(profile.fixedSize == null || profile.fixedSize == width to height) { "${runtimeFamily.label}は180×30固定です" }
            require(width.toLong() * height <= 1_000_000)
            return MasaoProject(title = title.trim(), stages = listOf(Stage(width, height, listOf(
                MapLayer(LayerKind.MAIN, List(height) { List(width) { EMPTY } })
            ))), parameters = profile.creationParameters, runtimeFamily = runtimeFamily)
        }
    }
}

data class Part(val tile: TileCode, val name: String, val category: String, val sprite: Int? = null,
    val description: String = "", val aliases: List<String> = emptyList(), val parameters: List<String> = emptyList()) {
    fun matches(query: String) = (listOf(name, category, description, Parts.label(tile), (tile as? TileCode.Number)?.value?.toString().orEmpty()) + aliases + parameters).any { it.contains(query, true) }
}
object Parts {
    // Names from Samples/game01.html; terrain frame mapping from MainProgram.setChipValue.
    private val basic = listOf(
        Part(TileCode.Number(65), "主人公", "開始・ゴール", 100), Part(TileCode.Number(56), "星（ゴール）", "開始・ゴール", 94),
        Part(TileCode.Number(97), "レンガ", "地形", 20), Part(TileCode.Number(98), "岩", "地形", 21),
        Part(TileCode.Number(99), "水色レンガ", "地形", 22), Part(TileCode.Number(100), "鉄", "地形", 23),
        Part(TileCode.Number(101), "鉄の柱1", "地形", 24), Part(TileCode.Number(102), "鉄の柱2", "地形", 25),
        Part(TileCode.Number(103), "土", "地形", 26), Part(TileCode.Number(104), "城の壁", "地形", 27),
        Part(TileCode.Number(105), "黄ブロック", "地形", 28), Part(TileCode.Number(106), "緑ブロック", "地形", 29),
        Part(TileCode.Number(49), "雲（左）", "背景", 1), Part(TileCode.Number(50), "雲（右）", "背景", 2),
        Part(TileCode.Number(51), "草", "背景", 3), Part(TileCode.Number(52), "水中", "地形", 4),
        Part(TileCode.Number(53), "上向きトゲ", "仕掛け", 5), Part(TileCode.Number(54), "下向きトゲ", "仕掛け", 6),
        Part(TileCode.Number(55), "ろうそく", "背景", 96), Part(TileCode.Number(57), "コイン", "アイテム", 90),
        Part(TileCode.Number(107), "？コイン", "アイテム"), Part(TileCode.Number(108), "？コイン3枚", "アイテム"),
        Part(TileCode.Number(109), "？ファイヤー", "アイテム"), Part(TileCode.Number(110), "？バリア", "アイテム"),
        Part(TileCode.Number(66), "亀（折り返す）", "敵"), Part(TileCode.Number(67), "亀（落ちる）", "敵"),
        Part(TileCode.Number(68), "亀3匹", "敵"), Part(TileCode.Number(69), "ピカチー", "敵"),
        Part(TileCode.Number(70), "チコリン", "敵"), Part(TileCode.Number(71), "ヒノララシ", "敵"),
        Part(TileCode.Number(72), "ポッピー上下", "敵"), Part(TileCode.Number(73), "ポッピー直進", "敵"),
        Part(TileCode.Number(75), "動く床上下", "仕掛け"), Part(TileCode.Number(76), "動く床左右", "仕掛け")
    )
    private val representative = mapOf(66 to 140, 67 to 140, 68 to 140, 69 to 143, 70 to 150, 71 to 152, 72 to 147, 73 to 147,
        74 to 147, 79 to 154, 80 to 158, 81 to 160, 82 to 164, 87 to 166, 88 to 167, 123 to 140, 125 to 143)
    val main = (basic + listOf(
        Part(TileCode.Number(74), "ポッピー3匹", "敵"), Part(TileCode.Number(77), "動く床左右2つ", "仕掛け"),
        Part(TileCode.Number(78), "ドッスンスン", "仕掛け"), Part(TileCode.Number(79), "マリリ", "敵"),
        Part(TileCode.Number(80), "ヤチャモ", "敵"), Part(TileCode.Number(81), "ミズタロウ", "敵"), Part(TileCode.Number(82), "エアームズ", "敵"),
        Part(TileCode.Number(83), "グラーダ", "敵"), Part(TileCode.Number(84), "カイオール", "敵"),
        Part(TileCode.Number(85), "ファイヤーバー左", "仕掛け"), Part(TileCode.Number(86), "ファイヤーバー右", "仕掛け"),
        Part(TileCode.Number(87), "タイキング", "敵"), Part(TileCode.Number(88), "クラゲッソ", "敵"),
        Part(TileCode.Number(89), "水草", "背景"), Part(TileCode.Number(90), "センクウザ", "敵"),
        Part(TileCode.Number(91), "下から通れる床", "地形", 35), Part(TileCode.Number(93), "はしご", "地形", 30),
        Part(TileCode.Number(60), "坂（左）", "地形", 18), Part(TileCode.Number(62), "坂（右）", "地形", 19),
        Part(TileCode.Number(111), "？時間", "アイテム", 40), Part(TileCode.Number(112), "？ジェット", "アイテム", 40),
        Part(TileCode.Number(113), "？ヘルメット", "アイテム", 40), Part(TileCode.Number(114), "？しっぽ", "アイテム", 40),
        Part(TileCode.Number(115), "？ドリル", "アイテム", 40), Part(TileCode.Number(116), "？グレネード", "アイテム", 40),
        Part(TileCode.Number(117), "土管1", "仕掛け"), Part(TileCode.Number(118), "土管2", "仕掛け"),
        Part(TileCode.Number(119), "土管3", "仕掛け"), Part(TileCode.Number(120), "土管4", "仕掛け"),
        Part(TileCode.Number(121), "？1UP", "アイテム", 40), Part(TileCode.Number(122), "滑る床", "地形", 69),
        Part(TileCode.Number(43), "メッセージ1", "仕掛け"), Part(TileCode.Number(45), "メッセージ2", "仕掛け"),
        Part(TileCode.Number(42), "メッセージ3", "仕掛け"), Part(TileCode.Number(47), "メッセージ4", "仕掛け"),
        Part(TileCode.Number(123), "追跡亀", "敵"), Part(TileCode.Number(125), "重力無視の追跡ピカチー", "敵"),
        Part(TileCode.Number(1002), "落ちる床（乗ると落下）", "仕掛け", 180),
        Part(TileCode.Number(1003), "落ちる床（しばらく乗ると落下）", "仕掛け", 180)
    )).map { p ->
        val code = (p.tile as TileCode.Number).value
        p.copy(sprite = representative[code] ?: p.sprite ?: if (code in 107..110) 40 else null,
            description = when (code) { 91 -> "下から通過して上に乗れる床。配置コード91（[）。"; 93 -> "上下に登れるはしご。配置コード93（]）。"; 1002 -> "乗ると落下する3マス幅の床。独立した配置コード1002で、動く床の共通paramを変更しません。"; 1003 -> "しばらく乗り続けると落下する3マス幅の床。独立した配置コード1003。"; 65 -> "ステージの開始位置。"; 56 -> "星を取得するとゴール判定。"; in 66..90 -> "動作はRuntimeと関連paramに従います。表示は代表静止画です。"; in 107..121 -> "paramによって内容や動作が変化します。"; else -> "Canvasまさお配置コード $code (${label(p.tile)})" },
            aliases = when (code) { 91 -> listOf("乗れる床", "下から通れるブロック", "一方通行", "one-way", "platform"); 93 -> listOf("梯子", "ハシゴ", "ladder"); 1002, 1003 -> listOf("落ちる床", "落下", "falling platform"); 65 -> listOf("start", "player", "まさお"); 56 -> listOf("goal", "star"); 57 -> listOf("coin"); 66, 67, 68, 123 -> listOf("turtle", "カメ"); else -> listOf(p.category) },
            parameters = when (code) { 69, 125 -> listOf("dengeki_mkf"); 70 -> listOf("chikorin_attack"); 52 -> listOf("water_clear_switch", "water_clear_level"); 65, 109 -> listOf("j_fire_mkf"); else -> emptyList() })
    }
    fun key(tile: TileCode) = when (tile) { is TileCode.Number -> "n:${tile.value}"; is TileCode.Custom -> "c:${tile.id}" }
    private val frames by lazy { IntArray(maxOf(256, main.maxOf { (it.tile as TileCode.Number).value } + 1)) { -1 }.apply { main.forEach { p -> p.sprite?.let { this[(p.tile as TileCode.Number).value] = it } } } }
    fun sprite(project: MasaoProject, tile: TileCode): Int? {
        if (project.runtimeProfile.tile(tile) != Capability.Supported) return null
        if (project.runtimeFamily == RuntimeFamily.V28) return V28Parts.previews[(tile as? TileCode.Number)?.value]?.frame
        if (tile is TileCode.Number) return frames.getOrNull(tile.value)?.takeIf { it >= 0 }
        val definition = (project.advancedExtra["customParts"] as? JsonObject)?.get((tile as TileCode.Custom).id) as? JsonObject ?: return null
        val code = (definition["extends"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: return null
        // Runtime custom parts extend native enemy codes (5100..), not placement characters.
        return when (code) { 5100, 5110, 6200 -> 140; 5200, 6400 -> 143; in 5300..5335 -> 150; 5400, 5450 -> 152; in 5500..5550 -> 147; in 5600..5670 -> 154; in 5700..5725 -> 158; in 5800..5804 -> 160; in 5900..5950 -> 164; in 6000..6080 -> 166; in 6100..6180 -> 167; else -> null }
    }
    fun label(tile: TileCode): String = when (tile) {
        is TileCode.Custom -> tile.id
        is TileCode.Number -> if (tile.value in 33..126) tile.value.toChar().toString() else tile.value.toString()
    }
    fun forLayer(project: MasaoProject, kind: LayerKind): List<Part> = when {
        project.runtimeFamily == RuntimeFamily.V28 -> if (kind == LayerKind.MAIN) V28Parts.parts else emptyList()
        kind == LayerKind.MAPCHIP ->
        (1..255).map { Part(TileCode.Number(it), "背景 %02X".format(it), "背景", it) }
        else -> main + project.advancedExtra["customParts"]?.let { definitions ->
        (definitions as? JsonObject)?.keys?.map { Part(TileCode.Custom(it), it, "カスタム") }
    }.orEmpty()
    }
}

enum class EditorLayout { COMPACT, TWO_PANE, THREE_PANE }
object LayoutPolicy {
    fun choose(widthDp: Float, heightDp: Float, fontScale: Float = 1f) =
        if (widthDp >= 1000 && heightDp >= 400 && fontScale < 1.4f) EditorLayout.THREE_PANE
        else if (widthDp >= 600 && heightDp >= 300 && fontScale < 1.6f) EditorLayout.TWO_PANE else EditorLayout.COMPACT
}

