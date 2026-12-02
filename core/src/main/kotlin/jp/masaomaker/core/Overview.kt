package jp.masaomaker.core

/** Every occupied cell contributes; a single-cell object survives reduction. */
data class Overview(val width: Int, val height: Int, val colors: List<Int>)
object Overviews {
    fun create(stage: Stage, hidden: Set<Int> = emptySet(), maxWidth: Int = 200, maxHeight: Int = 80): Overview {
        val width = minOf(stage.width, maxWidth)
        val height = (width.toLong() * stage.height / stage.width).toInt().coerceIn(1, maxHeight)
        val pixels = IntArray(width * height) { 0xff192f39.toInt() }
        val priority = IntArray(pixels.size)
        stage.layers.forEachIndexed { index, layer ->
            if (index !in hidden) layer.rows.forEachIndexed { y, row -> row.forEachIndexed { x, tile ->
                if (!tile.isEmpty(layer.kind)) {
                    val n = (tile as? TileCode.Number)?.value
                    val rank = if (layer.kind == LayerKind.MAPCHIP) 1 else when (n) { 65, 56 -> 5; in 66..90 -> 4; 57, in 107..121 -> 3; else -> 2 }
                    val position = (y.toLong() * height / stage.height).toInt() * width + (x.toLong() * width / stage.width).toInt()
                    if (rank >= priority[position]) { priority[position] = rank; pixels[position] = color(tile, layer.kind) }
                }
            } }
        }
        return Overview(width, height, pixels.toList())
    }
    fun color(tile: TileCode, kind: LayerKind): Int = if (kind == LayerKind.MAPCHIP) 0xff48597c.toInt() else when ((tile as? TileCode.Number)?.value) {
        65 -> 0xffb64151.toInt(); 56, 57 -> 0xff9e781c.toInt(); in 97..106 -> 0xff366e61.toInt()
        52 -> 0xff226caa.toInt(); in 66..90 -> 0xff854c99.toInt(); 53, 54 -> 0xffa8412b.toInt(); else -> 0xff3d5c77.toInt()
    }
}
