package jp.masaomaker.core

data class CellChange(val cell: Cell, val before: TileCode, val after: TileCode)
sealed interface EditCommand {
    fun apply(project: MasaoProject, undo: Boolean = false): MasaoProject
    data class Tiles(val stage: Int, val layer: Int, val changes: List<CellChange>) : EditCommand {
        override fun apply(project: MasaoProject, undo: Boolean): MasaoProject {
            val target = project.stages[stage].layers[layer]
            return project.replaceLayer(stage, layer, target.patchChanges(changes, undo))
        }
    }
    data class Parameter(val key: String, val before: String?, val after: String?) : EditCommand {
        override fun apply(project: MasaoProject, undo: Boolean): MasaoProject {
            val value = if (undo) before else after
            return project.copy(parameters = project.parameters.toMutableMap().apply { if (value == null) remove(key) else put(key, value) })
        }
    }
    data class Images(val layers: List<LayerImageChange> = emptyList(), val parameters: List<Parameter> = emptyList(),
        val beforeAssets: Map<String, String>? = null, val afterAssets: Map<String, String>? = null) : EditCommand {
        init { require((beforeAssets == null) == (afterAssets == null)); require(layers.size <= 256 && parameters.size <= 128) }
        override fun apply(project: MasaoProject, undo: Boolean): MasaoProject {
            var updated = project
            layers.forEach { change ->
                val reference = if (undo) change.before else change.after
                updated = updated.replaceLayer(change.stage, change.layer, reference.apply(updated.stages[change.stage].layers[change.layer]))
            }
            parameters.forEach { updated = it.apply(updated, undo) }
            return (if (undo) beforeAssets else afterAssets)?.let { updated.copy(localAssets = it) } ?: updated
        }
    }
    data class LayerChange(val stage: Int, val index: Int, val layer: MapLayer, val added: Boolean, val beforeMode: String? = null, val afterMode: String? = null) : EditCommand {
        override fun apply(project: MasaoProject, undo: Boolean): MasaoProject {
            require(layer.kind == LayerKind.MAPCHIP) { "メインレイヤーは削除できません" }
            val target = project.stages[stage]
            val layers = target.layers.toMutableList()
            if (added != undo) { require(index in 0..layers.size); layers.add(index, layer) }
            else { require(index in layers.indices && layers[index].kind == LayerKind.MAPCHIP); layers.removeAt(index) }
            val parameters = if (afterMode == null) project.parameters else project.parameters.toMutableMap().apply {
                val mode = if (undo) beforeMode else afterMode
                if (mode == null) remove("layer_mode") else put("layer_mode", mode)
            }
            return project.copy(stages = project.stages.mapIndexed { i, old -> if (i == stage) old.copy(layers = layers) else old }, parameters = parameters)
        }
    }
}
data class History(val undo: List<EditCommand> = emptyList(), val redo: List<EditCommand> = emptyList()) {
    fun push(command: EditCommand): History {
        val kept = (undo + command).takeLast(100).toMutableList()
        fun weight() = kept.sumOf { when (it) { is EditCommand.Tiles -> it.changes.size; is EditCommand.LayerChange -> it.layer.width * it.layer.height; else -> 1 } }
        while (kept.size > 1 && weight() > 80_000) kept.removeAt(0)
        return History(kept)
    }
}
data class EditorSession(
    val stage: Int = 0, val layer: Int = 0, val camera: Camera = Camera(),
    val selected: TileCode = TileCode.Number(97), val tool: Tool = Tool.DRAW,
    val recent: List<TileCode> = listOf(TileCode.Number(97), TileCode.Number(65), TileCode.Number(56)),
    val hidden: Set<String> = emptySet(), val locked: Set<String> = emptySet(),
    val history: History = History(), val showMinimap: Boolean = true,
    val selection: CellRect? = null, val opacity: Map<String, Float> = emptyMap()
) {
    val layerKey get() = "$stage:$layer"
}
data class Workspace(val project: MasaoProject, val session: EditorSession = EditorSession()) {
    private fun adjust(command: EditCommand, undo: Boolean = false): EditorSession {
        if (command !is EditCommand.LayerChange) return session
        val adding = command.added != undo
        fun shift(key: String): String? {
            val (si, li) = key.split(':').map(String::toInt)
            if (si != command.stage || li < command.index) return key
            if (!adding && li == command.index) return null
            return "$si:${li + if (adding) 1 else -1}"
        }
        val selectedLayer = if (session.stage != command.stage || session.layer < command.index) session.layer
            else if (adding) session.layer + 1 else (session.layer - 1).coerceAtLeast(0)
        val beforeKind = project.stages[session.stage].layers[session.layer].kind
        val kinds = project.stages[command.stage].layers.map { it.kind }.toMutableList()
        if (adding) kinds.add(command.index, LayerKind.MAPCHIP) else kinds.removeAt(command.index)
        val afterKind = if (session.stage == command.stage) kinds[selectedLayer] else beforeKind
        val selected = if (beforeKind == afterKind) session.selected else TileCode.Number(if (afterKind == LayerKind.MAIN) 97 else 1)
        return session.copy(layer = selectedLayer, selected = selected, selection = null, hidden = session.hidden.mapNotNull(::shift).toSet(),
            locked = session.locked.mapNotNull(::shift).toSet(), opacity = session.opacity.mapNotNull { (key, value) -> shift(key)?.let { it to value } }.toMap())
    }
    fun execute(command: EditCommand) = copy(project = command.apply(project).copy(modifiedAt = System.currentTimeMillis()),
        session = adjust(command).copy(history = session.history.push(command)))
    fun undo(): Workspace {
        val command = session.history.undo.lastOrNull() ?: return this
        return copy(project = command.apply(project, true).copy(modifiedAt = System.currentTimeMillis()), session = adjust(command, true).copy(
            history = History(session.history.undo.dropLast(1), session.history.redo + command)))
    }
    fun redo(): Workspace {
        val command = session.history.redo.lastOrNull() ?: return this
        return copy(project = command.apply(project).copy(modifiedAt = System.currentTimeMillis()), session = adjust(command).copy(
            history = History(session.history.undo + command, session.history.redo.dropLast(1))))
    }
}
fun interface PlacementStrategy { fun tileAt(cell: Cell, selected: TileCode, layer: MapLayer): TileCode }
val DirectPlacement = PlacementStrategy { _, selected, _ -> selected }
class Stroke(private val stage: Int, private val layerIndex: Int, private val layer: MapLayer,
             private val selected: TileCode, private val strategy: PlacementStrategy = DirectPlacement) {
    private val changes = linkedMapOf<Cell, CellChange>()
    val preview: Map<Cell, TileCode> get() = changes.mapValues { it.value.after }
    fun previewTile(cell: Cell): TileCode? = changes[cell]?.after
    fun add(cell: Cell) {
        val before = layer[cell] ?: return
        val after = strategy.tileAt(cell, selected, layer)
        if (before == after) changes.remove(cell) else changes[cell] = CellChange(cell, before, after)
    }
    fun line(from: Cell, to: Cell) {
        var x = from.x; var y = from.y
        val dx = kotlin.math.abs(to.x - x); val dy = -kotlin.math.abs(to.y - y)
        val sx = if (x < to.x) 1 else -1; val sy = if (y < to.y) 1 else -1
        var error = dx + dy
        // View input is bounded; also cap work if an invalid caller supplies remote coordinates.
        require(dx <= 8192 && -dy <= 8192)
        while (true) {
            add(Cell(x, y)); if (x == to.x && y == to.y) break
            val twice = error * 2
            if (twice >= dy) { error += dy; x += sx }
            if (twice <= dx) { error += dx; y += sy }
        }
    }
    fun command(): EditCommand.Tiles? = if (changes.isEmpty()) null else EditCommand.Tiles(stage, layerIndex, changes.values.toList())
}

enum class Severity { ERROR, WARNING, INFO }
data class ValidationIssue(val severity: Severity, val message: String, val layer: Int? = null, val cell: Cell? = null)
object Validator {
    fun inspect(project: MasaoProject, stage: Int): List<ValidationIssue> {
        val layerIndex = project.stages[stage].layers.indexOfFirst { it.kind == LayerKind.MAIN }
        var starts = 0; var goal = false; var extraStart: Cell? = null; var undefined: Cell? = null
        val customParts = (project.advancedExtra["customParts"] as? kotlinx.serialization.json.JsonObject)?.keys.orEmpty()
        project.stages[stage].layers[layerIndex].rows.forEachIndexed { y, row -> row.forEachIndexed { x, tile ->
            if (tile == TileCode.Number(65)) { starts++; if (starts == 2) extraStart = Cell(x, y) }
            if (tile == TileCode.Number(56)) goal = true
            if (tile is TileCode.Custom && tile.id !in customParts && undefined == null) undefined = Cell(x, y)
        } }
        return buildList {
            if (starts == 0) add(ValidationIssue(Severity.WARNING, "主人公 A が見つかりません", layerIndex))
            if (!goal) add(ValidationIssue(Severity.INFO, "星 8 がありません（param・拡張によるゴールは未解析）", layerIndex))
            if (starts > 1) add(ValidationIssue(Severity.WARNING, "主人公 A が複数あります", layerIndex, extraStart))
            undefined?.let { add(ValidationIssue(Severity.WARNING, "定義のないカスタムパーツがあります", layerIndex, it)) }
        }
    }
}
