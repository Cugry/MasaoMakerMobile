package jp.masaomaker.core

import kotlinx.serialization.json.*

object SnapshotCodec {
    private var runtimeProject: MasaoProject? = null
    // One immutable project string avoids traversing hundreds of thousands of JSON cells
    // on every camera-only autosave, and releases the temporary JSON tree after encoding.
    private var runtimeText: String? = null
    private var cachedHistory: History? = null
    private var historyJson: Pair<JsonArray, JsonArray>? = null
    private fun runtimeFor(project: MasaoProject): String = runtimeText?.takeIf { runtimeProject === project }
        ?: MasaoAdapter.exportObject(project).toString().also { runtimeProject = project; runtimeText = it }
    /** FIFO worker may prepare the current immutable document before showing its canvas. */
    @Synchronized fun prepare(project: MasaoProject) { runtimeFor(project) }
    private fun layer(value: MapLayer) = buildJsonObject {
        put("kind", value.kind.name); put("extra", value.extra)
        put("asset", value.editorAsset?.let(::JsonPrimitive) ?: JsonNull); put("standard", value.useDefaultSprite)
        put("rows", JsonArray(value.rows.map { JsonArray(it.map(MasaoAdapter::tileToJson)) }))
    }
    private fun imageReference(value: LayerImageReference) = buildJsonObject {
        put("asset", value.asset?.let(::JsonPrimitive) ?: JsonNull); put("source", value.source ?: JsonNull); put("standard", value.standard)
    }
    private fun decodeImageReference(value: JsonObject) = LayerImageReference(
        value["asset"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content,
        value["source"]?.takeUnless { it == JsonNull }, value["standard"]?.jsonPrimitive?.boolean ?: false)
    private fun command(value: EditCommand): JsonObject = when (value) {
        is EditCommand.Images -> buildJsonObject {
            put("kind", "images")
            put("layers", JsonArray(value.layers.map { change -> buildJsonObject {
                put("stage", change.stage); put("layer", change.layer); put("before", imageReference(change.before)); put("after", imageReference(change.after))
            } }))
            put("parameters", JsonArray(value.parameters.map(::command)))
            put("beforeAssets", value.beforeAssets?.let { JsonObject(it.mapValues { JsonPrimitive(it.value) }) } ?: JsonNull)
            put("afterAssets", value.afterAssets?.let { JsonObject(it.mapValues { JsonPrimitive(it.value) }) } ?: JsonNull)
        }
        is EditCommand.Tiles -> buildJsonObject {
            put("kind", "tiles"); put("stage", value.stage); put("layer", value.layer)
            put("changes", JsonArray(value.changes.map { change -> JsonArray(listOf(
                JsonPrimitive(change.cell.x), JsonPrimitive(change.cell.y), MasaoAdapter.tileToJson(change.before), MasaoAdapter.tileToJson(change.after)
            )) }))
        }
        is EditCommand.Parameter -> buildJsonObject {
            put("kind", "param"); put("key", value.key)
            put("before", value.before?.let(::JsonPrimitive) ?: JsonNull); put("after", value.after?.let(::JsonPrimitive) ?: JsonNull)
        }
        is EditCommand.LayerChange -> buildJsonObject {
            put("kind", "layer"); put("stage", value.stage); put("index", value.index); put("added", value.added); put("layer", layer(value.layer))
            put("beforeMode", value.beforeMode?.let(::JsonPrimitive) ?: JsonNull); put("afterMode", value.afterMode?.let(::JsonPrimitive) ?: JsonNull)
        }
    }
    @Synchronized fun encode(workspace: Workspace): String {
        val p = workspace.project; val s = workspace.session
        val runtime = runtimeFor(p)
        val history = historyJson?.takeIf { cachedHistory === s.history } ?: (JsonArray(s.history.undo.map(::command)) to JsonArray(s.history.redo.map(::command))).also { cachedHistory = s.history; historyJson = it }
        val metadata = buildJsonObject {
            put("schemaVersion", 2); put("id", p.id); put("lineageId", p.lineageId); put("title", p.title); put("modifiedAt", p.modifiedAt)
            put("runtimeFamily", p.runtimeFamily.name)
            put("layerAssets", JsonArray(p.stages.map { stage -> JsonArray(stage.layers.map { it.editorAsset?.let(::JsonPrimitive) ?: JsonNull }) }))
            put("layerDefaults", JsonArray(p.stages.map { stage -> JsonArray(stage.layers.map { JsonPrimitive(it.useDefaultSprite) }) }))
            put("localAssets", JsonObject(p.localAssets.mapValues { JsonPrimitive(it.value) }))
            put("assetFormats", JsonObject(p.assetFormats.mapValues { JsonPrimitive(it.value) })); p.provenance?.let { put("provenance", it) }
            put("session", buildJsonObject {
                put("stage", s.stage); put("layer", s.layer); put("x", s.camera.x); put("y", s.camera.y); put("zoom", s.camera.zoom)
                put("selected", MasaoAdapter.tileToJson(s.selected)); put("tool", s.tool.name); put("minimap", s.showMinimap)
                put("recent", JsonArray(s.recent.map(MasaoAdapter::tileToJson)))
                put("hidden", JsonArray(s.hidden.map(::JsonPrimitive))); put("locked", JsonArray(s.locked.map(::JsonPrimitive)))
                put("undo", history.first); put("redo", history.second)
                s.selection?.let { put("selection", JsonArray(listOf(it.left, it.top, it.width, it.height).map(::JsonPrimitive))) }
                put("opacity", JsonObject(s.opacity.mapValues { JsonPrimitive(it.value) }))
            })
        }.toString()
        return metadata.dropLast(1) + ",\"runtime\":" + runtime + "}"
    }
    fun decode(text: String): Workspace { return PerformanceSections.span("SnapshotDecode") {
        require(text.toByteArray().size <= 64 * 1024 * 1024)
        val root = MasaoAdapter.json.parseToJsonElement(text).jsonObject
        require(root["schemaVersion"]?.jsonPrimitive?.int in 1..2) { "未対応の保存バージョンです" }
        var project = MasaoAdapter.decode(root.getValue("runtime").jsonObject, root.getValue("title").jsonPrimitive.content).copy(
            id = root.getValue("id").jsonPrimitive.content, modifiedAt = root.getValue("modifiedAt").jsonPrimitive.long,
            lineageId = (root["lineageId"] ?: root.getValue("id")).jsonPrimitive.content,
            runtimeFamily = root["runtimeFamily"]?.jsonPrimitive?.content?.let(RuntimeFamily::valueOf) ?: RuntimeFamily.FX)
        val assetLayers = root["layerAssets"]?.jsonArray
        val defaultLayers = root["layerDefaults"]?.jsonArray
        require(defaultLayers == null || defaultLayers.size == project.stages.size)
        if (assetLayers != null) {
            require(assetLayers.size == project.stages.size)
            project = project.copy(stages = project.stages.mapIndexed { si, stage ->
                val keys = assetLayers[si].jsonArray; require(keys.size == stage.layers.size)
                val defaults = defaultLayers?.get(si)?.jsonArray; require(defaults == null || defaults.size == stage.layers.size)
                stage.copy(layers = stage.layers.mapIndexed { li, layer -> layer.copy(editorAsset = keys[li].takeUnless { it == JsonNull }?.jsonPrimitive?.content,
                    useDefaultSprite = defaults?.get(li)?.jsonPrimitive?.boolean ?: false) })
            })
        }
        project = project.copy(localAssets = root["localAssets"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty(),
            assetFormats = root["assetFormats"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty(), provenance = root["provenance"] as? JsonObject)
        val s = root.getValue("session").jsonObject
        val stage = s.getValue("stage").jsonPrimitive.int; val layer = s.getValue("layer").jsonPrimitive.int
        require(stage in project.stages.indices && layer in project.stages[stage].layers.indices)
        var totalChanges = 0
        fun decodeCommands(key: String): List<EditCommand> {
            val commands = s.getValue(key).jsonArray
            require(commands.size <= 100)
            return commands.map { entry ->
                val c = entry.jsonObject
                when (c.getValue("kind").jsonPrimitive.content) {
                    "tiles" -> {
                        val si = c.getValue("stage").jsonPrimitive.int; val li = c.getValue("layer").jsonPrimitive.int
                        require(si in project.stages.indices && li in 0..15)
                        val target = project.stages[si]
                        val changes = c.getValue("changes").jsonArray
                        totalChanges += changes.size; require(totalChanges <= 1_000_000)
                        EditCommand.Tiles(si, li, changes.map { changeEntry ->
                            val change = changeEntry.jsonArray; require(change.size == 4)
                            val cell = Cell(change[0].jsonPrimitive.int, change[1].jsonPrimitive.int); require(cell.x in 0 until target.width && cell.y in 0 until target.height)
                            val before = MasaoAdapter.tileFromJson(change[2]); val after = MasaoAdapter.tileFromJson(change[3])
                            CellChange(cell, before, after)
                        })
                    }
                    "images" -> {
                        val entries = c.getValue("layers").jsonArray; require(entries.size <= 256)
                        val changes = entries.map { entry ->
                            val value = entry.jsonObject; val si = value.getValue("stage").jsonPrimitive.int; val li = value.getValue("layer").jsonPrimitive.int
                            require(si in project.stages.indices && li in 0..15)
                            LayerImageChange(si, li, decodeImageReference(value.getValue("before").jsonObject), decodeImageReference(value.getValue("after").jsonObject))
                        }
                        val params = c.getValue("parameters").jsonArray; require(params.size <= 128)
                        fun string(value: JsonElement?) = value?.takeUnless { it == JsonNull }?.jsonPrimitive?.content
                        fun assets(key: String) = c[key]?.takeUnless { it == JsonNull }?.jsonObject?.mapValues { it.value.jsonPrimitive.content }
                        EditCommand.Images(changes, params.map { entry -> val value = entry.jsonObject; require(value.getValue("kind").jsonPrimitive.content == "param")
                            EditCommand.Parameter(value.getValue("key").jsonPrimitive.content, string(value["before"]), string(value["after"])) }, assets("beforeAssets"), assets("afterAssets"))
                    }
                    "param" -> EditCommand.Parameter(c.getValue("key").jsonPrimitive.content,
                        c["before"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content,
                        c["after"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content)
                    "layer" -> {
                        val si = c.getValue("stage").jsonPrimitive.int; val index = c.getValue("index").jsonPrimitive.int
                        require(si in project.stages.indices && index in 0..15)
                        val value = c.getValue("layer").jsonObject
                        require(value.getValue("kind").jsonPrimitive.content == LayerKind.MAPCHIP.name)
                        val rows = value.getValue("rows").jsonArray; val target = project.stages[si]
                        require(rows.size == target.height && rows.all { it.jsonArray.size == target.width })
                        totalChanges += target.width * target.height; require(totalChanges <= 1_000_000)
                        val restored = MapLayer(LayerKind.MAPCHIP, rows.map { row -> row.jsonArray.map { MasaoAdapter.tileFromJson(it).also { tile -> require(tile is TileCode.Number && tile.value <= 255) } } },
                            value.getValue("extra").jsonObject, value["asset"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content, value["standard"]?.jsonPrimitive?.boolean ?: false)
                        EditCommand.LayerChange(si, index, restored, c.getValue("added").jsonPrimitive.boolean,
                            c["beforeMode"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content, c["afterMode"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content)
                    }
                    else -> error("未対応の履歴です")
                }
            }
        }
        fun validKey(key: String) = key.matches(Regex("[0-9]{1,2}:[0-9]{1,2}")) && key.split(':').all { it.toInt() in 0..15 }
        fun stringSet(key: String) = s.getValue(key).jsonArray.map { it.jsonPrimitive.content.also { value -> require(validKey(value)) } }.toSet()
        val recent = s.getValue("recent").jsonArray; require(recent.size <= 12)
        val undo = decodeCommands("undo"); val redo = decodeCommands("redo")
        // Validate against the historical layer order, including layers currently deleted.
        var undoProject = project; undo.asReversed().forEach { undoProject = it.apply(undoProject, true) }
        var redoProject = project; redo.asReversed().forEach { redoProject = it.apply(redoProject) }
        val selection = s["selection"]?.jsonArray?.let { require(it.size == 4); CellRect(it[0].jsonPrimitive.int, it[1].jsonPrimitive.int, it[2].jsonPrimitive.int, it[3].jsonPrimitive.int).also { rect -> require(rect.fits(project.stages[stage])) } }
        val opacity = s["opacity"]?.jsonObject?.mapValues { it.value.jsonPrimitive.float.also { value -> require(value.isFinite() && value in 0f..1f) } }.orEmpty()
        require(opacity.keys.all(::validKey))
        return Workspace(project, EditorSession(stage, layer,
            Camera(s.getValue("x").jsonPrimitive.float, s.getValue("y").jsonPrimitive.float, s.getValue("zoom").jsonPrimitive.float),
            MasaoAdapter.tileFromJson(s.getValue("selected")), Tool.valueOf(s.getValue("tool").jsonPrimitive.content),
            recent.map(MasaoAdapter::tileFromJson), stringSet("hidden"), stringSet("locked"),
            History(undo, redo), s.getValue("minimap").jsonPrimitive.boolean, selection, opacity))
        }
}
}

