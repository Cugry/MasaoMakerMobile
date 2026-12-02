package jp.masaomaker.core

data class TemporaryRuntimeDocument(val project: MasaoProject, val stage: Int, val start: Cell)
data class PlayFromHereSupport(val reason: String? = null) { val supported get() = reason == null }

/** Move the ordinary placement code A in a temporary immutable document. No API teleport or physics patch. */
object PlayFromHere {
    fun support(project: MasaoProject, stage: Int, cell: Cell): PlayFromHereSupport {
        fun no(message: String) = PlayFromHereSupport(message)
        if (project.runtimeFamily == RuntimeFamily.V28) return no("2.8のPlay from Hereは未検証です。通常開始で確認してください。")
        if (stage !in project.stages.indices || project.stages.size > 4) return no("元Runtimeの1〜4ステージが対象です。")
        if (project.runtimeExtra.keys.any { it in OriginalRuntimeCompatibilityValidator.extensionKeys }) return no("JS拡張のある作品は通常開始で確認してください。")
        if (project.parameters["j_tokugi"]?.let { it != "1" } == true || project.parameters.any { (k, v) -> k.startsWith("j_add_tokugi") && v != "0" }) return no("特殊主人公・追加特技は通常開始で確認してください。")
        if (project.parameters["scroll_area"]?.let { it != "1" } == true || project.parameters["view_move_type"]?.let { it != "1" } == true) return no("特殊スクロールは通常開始で確認してください。")
        if (project.parameters.any { (k, v) -> k.endsWith("_type") && (k.startsWith("dokan") || k.startsWith("ugokuyuka") || k.startsWith("firebar") || k == "dossunsun_type") && v != "1" }) return no("Athletic・チェックポイント設定は通常開始で確認してください。")
        val s = project.stages[stage]; val main = s.layers.first { it.kind == LayerKind.MAIN }
        if (main.rows.any { row -> row.any { it is TileCode.Number && it.value in 1000..4999 } }) return no("直接指定されたAthletic・チェックポイントコードは通常開始で確認してください。")
        if (cell.x !in 1 until s.width - 1 || cell.y !in 1 until s.height - 1) return no("マップ端以外のセルを選んでください。")
        for (y in cell.y - 1..cell.y) for (x in cell.x - 1..cell.x + 1) {
            val tile = main.rows[y][x]
            if (!tile.isEmpty(LayerKind.MAIN) && tile != TileCode.Number(65)) return no("空白で、頭上と左右に余裕のある開始セルが必要です。水・はしご・障害物は対象外です。")
        }
        val below = main.rows[cell.y + 1][cell.x] as? TileCode.Number
        if (below?.value !in 97..106) return no("通常の平らなブロックの直上を選んでください。空中・水・坂・動く床は対象外です。")
        if (main.rows.any { row -> row.any { it is TileCode.Number && it.value in setOf(83, 84, 90) } }) return no("ボスによるスクロール制御のあるステージは通常開始で確認してください。")
        return PlayFromHereSupport()
    }
    fun prepare(project: MasaoProject, stage: Int, cell: Cell): TemporaryRuntimeDocument {
        val support = support(project, stage, cell)
        require(support.supported) { support.reason ?: "ここから開始できません" }
        val li = project.stages[stage].layers.indexOfFirst { it.kind == LayerKind.MAIN }
        val layer = project.stages[stage].layers[li]
        val rows = layer.rows.mapIndexed { y, row ->
            if (y != cell.y && row.none { it == TileCode.Number(65) }) row
            else row.mapIndexed { x, tile -> if (x == cell.x && y == cell.y) TileCode.Number(65) else if (tile == TileCode.Number(65)) EMPTY else tile }
        }
        return TemporaryRuntimeDocument(project.replaceLayer(stage, li, layer.copy(rows = rows)), stage, cell)
    }
}
