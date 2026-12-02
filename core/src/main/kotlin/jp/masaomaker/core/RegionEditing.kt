package jp.masaomaker.core

import kotlin.math.*

data class CellRect(val left: Int, val top: Int, val width: Int, val height: Int) {
    init { require(left >= 0 && top >= 0 && width > 0 && height > 0 && left.toLong() + width <= 4096 && top.toLong() + height <= 4096) }
    val right get() = left + width
    val bottom get() = top + height
    fun contains(cell: Cell) = cell.x in left until right && cell.y in top until bottom
    fun fits(stage: Stage) = right <= stage.width && bottom <= stage.height
    companion object {
        fun between(a: Cell, b: Cell, stage: Stage): CellRect {
            val x1 = min(a.x, b.x).coerceIn(0, stage.width - 1); val x2 = max(a.x, b.x).coerceIn(0, stage.width - 1)
            val y1 = min(a.y, b.y).coerceIn(0, stage.height - 1); val y2 = max(a.y, b.y).coerceIn(0, stage.height - 1)
            return CellRect(x1, y1, x2 - x1 + 1, y2 - y1 + 1)
        }
    }
}
data class EditorClipboard(val kind: LayerKind, val rows: List<List<TileCode>>) {
    val width get() = rows[0].size
    val height get() = rows.size
    init { require(rows.isNotEmpty() && rows[0].isNotEmpty() && rows.all { it.size == rows[0].size } && rows.size.toLong() * rows[0].size <= RegionEditing.CELL_LIMIT) }
}
object RegionEditing {
    const val CELL_LIMIT = 200_000
    private fun target(w: Workspace) = w.project.stages[w.session.stage].layers[w.session.layer]
    private fun command(w: Workspace, edits: List<CellChange>): EditCommand.Tiles? {
        return edits.takeIf { it.isNotEmpty() }?.let { EditCommand.Tiles(w.session.stage, w.session.layer, it) }
    }
    private fun validate(w: Workspace, rect: CellRect) { require(rect.fits(w.project.stages[w.session.stage])); require(rect.width.toLong() * rect.height <= CELL_LIMIT) { "1操作は20万セルまでです。選択範囲を分けてください" } }
    fun rectangle(w: Workspace, rect: CellRect, tile: TileCode = w.session.selected): EditCommand.Tiles? {
        validate(w, rect)
        val layer = target(w); val edits = ArrayList<CellChange>()
        for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
            val before = layer.rows[y][x]
            if (before != tile) edits += CellChange(Cell(x, y), before, tile)
        }
        return command(w, edits)
    }
    fun copy(w: Workspace, rect: CellRect): EditorClipboard {
        validate(w, rect); val layer = target(w)
        return EditorClipboard(layer.kind, List(rect.height) { y -> layer.rows[rect.top + y].subList(rect.left, rect.right).toList() })
    }
    private fun destination(w: Workspace, clip: EditorClipboard, at: Cell) {
        require(clip.kind == target(w).kind) { "メインと背景の間では貼り付けできません" }
        require(at.x >= 0 && at.y >= 0 && at.x.toLong() + clip.width <= w.project.stages[w.session.stage].width && at.y.toLong() + clip.height <= w.project.stages[w.session.stage].height) { "貼り付けがステージ境界を超えます。全体が収まる位置を選んでください" }
    }
    fun paste(w: Workspace, clip: EditorClipboard, at: Cell): EditCommand.Tiles? {
        destination(w, clip, at)
        val layer = target(w); val edits = ArrayList<CellChange>()
        clip.rows.forEachIndexed { y, row -> row.forEachIndexed { x, tile ->
            val before = layer.rows[at.y + y][at.x + x]
            if (before != tile) edits += CellChange(Cell(at.x + x, at.y + y), before, tile)
        } }
        return command(w, edits)
    }
    fun move(w: Workspace, rect: CellRect, at: Cell, duplicate: Boolean = false): EditCommand.Tiles? {
        val clip = copy(w, rect)
        destination(w, clip, at) // Validate without allocating a discarded command.
        val layer = target(w); val edits = ArrayList<CellChange>()
        // Destination wins in an overlap, using a snapshot of the original source.
        clip.rows.forEachIndexed { y, row -> row.forEachIndexed { x, tile ->
            val before = layer.rows[at.y + y][at.x + x]
            if (before != tile) edits += CellChange(Cell(at.x + x, at.y + y), before, tile)
        } }
        if (!duplicate) for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
            if (x >= at.x && x < at.x + clip.width && y >= at.y && y < at.y + clip.height) continue
            val before = layer.rows[y][x]
            if (before != EMPTY) edits += CellChange(Cell(x, y), before, EMPTY)
        }
        return command(w, edits)
    }
    fun flip(w: Workspace, rect: CellRect, horizontal: Boolean): EditCommand.Tiles? {
        val clip = copy(w, rect)
        val flipped = EditorClipboard(clip.kind, if (horizontal) clip.rows.map { it.reversed() } else clip.rows.reversed())
        return paste(w, flipped, Cell(rect.left, rect.top))
    }
    fun fill(w: Workspace, origin: Cell, tile: TileCode = w.session.selected, cancelled: () -> Boolean = { false }): EditCommand.Tiles? {
        val layer = target(w); val before = layer[origin] ?: return null
        if (before == tile) return null
        val queue = IntArray(layer.width * layer.height); val visited = BooleanArray(queue.size)
        var head = 0; var tail = 0
        fun enqueue(x: Int, y: Int) {
            if (x !in 0 until layer.width || y !in 0 until layer.height) return
            val index = y * layer.width + x
            if (!visited[index] && layer.rows[y][x] == before) { visited[index] = true; queue[tail++] = index }
        }
        enqueue(origin.x, origin.y)
        val edits = ArrayList<CellChange>()
        while (head < tail) {
            if (head % 1024 == 0) check(!cancelled()) { "塗りつぶしを中止しました" }
            require(head < CELL_LIMIT) { "塗りつぶしは20万セルまでです。範囲を区切ってください" }
            val index = queue[head++]; val x = index % layer.width; val y = index / layer.width
            edits.add(CellChange(Cell(x, y), before, tile))
            enqueue(x - 1, y); enqueue(x + 1, y); enqueue(x, y - 1); enqueue(x, y + 1)
        }
        return EditCommand.Tiles(w.session.stage, w.session.layer, edits)
    }
}
