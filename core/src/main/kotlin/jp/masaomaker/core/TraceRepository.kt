package jp.masaomaker.core

import kotlinx.serialization.json.*
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

data class TraceListing(val sessions: List<TraceSession>, val bytes: Long, val errors: List<String>)
object TraceCodec {
    private const val MAGIC = 0x4d545231 // MTR1, editor-only format
    fun write(session: TraceSession, file: File) {
        val metadata = buildJsonObject {
            put("id", session.id); put("projectId", session.projectId); put("sourceModifiedAt", session.sourceModifiedAt)
            put("startedAt", session.startedAt); put("endedAt", session.endedAt?.let(::JsonPrimitive) ?: JsonNull)
            put("launchMode", session.launchMode.name); put("stage", session.stage); put("intervalMs", session.intervalMs)
            put("widths", JsonArray(session.widths.map(::JsonPrimitive))); put("heights", JsonArray(session.heights.map(::JsonPrimitive)))
            put("start", session.start?.let { JsonArray(listOf(JsonPrimitive(it.x), JsonPrimitive(it.y))) } ?: JsonNull)
            put("end", session.end.name); put("telemetryVersion", session.telemetryVersion); put("runtimeInfo", session.runtimeInfo)
            if (session.revisions.isNotEmpty()) put("revisions", JsonArray(session.revisions.map(GeometryRevision::encode)))
            session.physicsContext?.let { put("physicsContext", it.encode()) }
            session.runtimeIdentity?.let { put("runtimeIdentity", it) }
            session.executionContext?.let { put("executionContext", it) }
            session.analysisOrigin?.let { put("analysisOrigin", it) }
            session.counterfactual?.let { put("counterfactual", it) }
            session.replayParent?.let { parent -> put("replayParent", buildJsonObject {
                put("sessionId", parent.sessionId); put("timestamp", parent.timestamp); put("frame", parent.frame)
            }) }
        }.toString().toByteArray(Charsets.UTF_8)
        require(metadata.size <= 16_384)
        FileOutputStream(file).use { stream ->
            val checked = CheckedOutputStream(BufferedOutputStream(stream), CRC32()); val out = DataOutputStream(checked)
            val version = if (session.telemetryVersion >= 2 || session.inputs != null) 2 else 1
            out.writeInt(MAGIC); out.writeInt(version); out.writeInt(metadata.size); out.write(metadata)
            val s = session.samples; out.writeInt(s.size)
            for (i in 0 until s.size) { out.writeLong(s.times[i]); out.writeInt(s.stages[i]); out.writeFloat(s.xs[i]); out.writeFloat(s.ys[i]); out.writeInt(s.modes[i]); out.writeInt(s.conditions[i]); out.writeInt(s.grounds[i]); out.writeInt(s.runs[i]) }
            out.writeInt(session.events.size)
            session.events.forEach { e -> out.writeLong(e.t); out.writeByte(e.type.ordinal); out.writeByte(e.stage); out.writeFloat(e.rawX); out.writeFloat(e.rawY); out.writeInt(e.run); out.writeUTF(e.detail) }
            if (version == 2) {
                for (i in 0 until s.size) {
                    out.writeInt(s.frames[i]); out.writeInt(s.runtimeTimes[i]); out.writeInt(s.lives[i]); out.writeInt(s.abilities[i]); out.writeInt(s.deathCounts[i])
                }
                out.writeBoolean(session.inputs != null)
                session.inputs?.let { timeline ->
                    out.writeBoolean(timeline.complete); out.writeInt(timeline.events.size)
                    var previous = 0L
                    timeline.events.forEach { e ->
                        out.writeInt((e.t - previous).toInt()); previous = e.t
                        out.writeInt(e.frame); out.writeByte(e.keyCode); out.writeByte(e.action.ordinal); out.writeByte(e.source.ordinal)
                    }
                }
            }
            out.flush(); val crc = checked.checksum.value; out.writeLong(crc); out.flush(); stream.fd.sync()
        }
        require(file.length() <= TraceLimits.FILE_BYTES) { "Trace fileの上限を超えました" }
    }
    fun read(file: File): TraceSession {
        require(file.length() in 32..TraceLimits.FILE_BYTES)
        return file.inputStream().buffered().use { stream ->
            val checked = CheckedInputStream(stream, CRC32()); val input = DataInputStream(checked)
            require(input.readInt() == MAGIC) { "未対応のTrace形式です" }
            val version = input.readInt(); require(version in 1..2) { "未対応のTrace形式です" }
            val length = input.readInt(); require(length in 1..16_384)
            val bytes = ByteArray(length); input.readFully(bytes); val m = ImportJson.objectValue(bytes.toString(Charsets.UTF_8))
            fun str(key: String) = m.getValue(key).jsonPrimitive.content
            fun number(key: String) = m.getValue(key).jsonPrimitive.long
            fun dimensions(key: String) = m.getValue(key).jsonArray.map { it.jsonPrimitive.int }.toIntArray()
            val count = input.readInt(); require(count in 0..TraceLimits.SAMPLES)
            val times = LongArray(count); val stages = IntArray(count); val xs = FloatArray(count); val ys = FloatArray(count)
            val modes = IntArray(count); val conditions = IntArray(count); val grounds = IntArray(count); val runs = IntArray(count)
            for (i in 0 until count) { times[i] = input.readLong(); stages[i] = input.readInt(); xs[i] = input.readFloat(); ys[i] = input.readFloat(); modes[i] = input.readInt(); conditions[i] = input.readInt(); grounds[i] = input.readInt(); runs[i] = input.readInt() }
            val eventCount = input.readInt(); require(eventCount in 0..TraceLimits.EVENTS)
            val events = List(eventCount) { TraceEvent(input.readLong(), TraceEventType.entries[input.readUnsignedByte()], input.readUnsignedByte(), input.readFloat(), input.readFloat(), input.readInt(), input.readUTF()) }
            val frames = IntArray(count) { -1 }; val runtimeTimes = IntArray(count) { -1 }; val lives = IntArray(count) { -1 }
            val abilities = IntArray(count) { -1 }; val deathCounts = IntArray(count) { -1 }
            val timeline = if (version == 2) {
                for (i in 0 until count) { frames[i] = input.readInt(); runtimeTimes[i] = input.readInt(); lives[i] = input.readInt(); abilities[i] = input.readInt(); deathCounts[i] = input.readInt() }
                if (input.readBoolean()) {
                    val complete = input.readBoolean(); val size = input.readInt(); require(size in 0..TraceLimits.INPUTS)
                    var t = 0L
                    InputTimeline(List(size) { sequence ->
                        val delta = input.readInt(); require(delta >= 0); t += delta
                        val frame = input.readInt(); val key = input.readUnsignedByte()
                        InputEvent(t, RuntimeControl.fromKey(key), InputAction.entries[input.readUnsignedByte()], InputSource.entries[input.readUnsignedByte()], sequence, frame, key)
                    }, complete)
                } else null
            } else null
            val expected = checked.checksum.value; require(input.readLong() == expected && input.read() == -1) { "Trace checksumが一致しません" }
            val start = m["start"]?.takeUnless { it == JsonNull }?.jsonArray?.let { Cell(it[0].jsonPrimitive.int, it[1].jsonPrimitive.int) }
            TraceSession(str("id"), str("projectId"), number("sourceModifiedAt"), number("startedAt"), m["endedAt"]?.jsonPrimitive?.longOrNull,
                TraceLaunchMode.valueOf(str("launchMode")), number("stage").toInt(), start, dimensions("widths"), dimensions("heights"), number("intervalMs").toInt(),
                TraceSamples(times, stages, xs, ys, modes, conditions, grounds, runs, frames, runtimeTimes, lives, abilities, deathCounts), events, TraceEnd.valueOf(str("end")), number("telemetryVersion").toInt(), str("runtimeInfo"),
                revisions = m["revisions"]?.jsonArray?.also { require(it.size <= 4) }?.map { GeometryRevision.decode(it.jsonObject) }.orEmpty(),
                physicsContext = m["physicsContext"]?.jsonObject?.let(PhysicsContext::decode), inputs = timeline,
                replayParent = m["replayParent"]?.jsonObject?.let { ReplayParent(it.getValue("sessionId").jsonPrimitive.content, it.getValue("timestamp").jsonPrimitive.long, it.getValue("frame").jsonPrimitive.int) },
                runtimeIdentity = m["runtimeIdentity"]?.jsonPrimitive?.content, executionContext = m["executionContext"]?.jsonObject,
                analysisOrigin = m["analysisOrigin"]?.jsonObject,
                counterfactual = m["counterfactual"]?.jsonObject)
        }
    }
}
/** Separate files/analysis tree. Failures never make ProjectRepository loading fail. */
class TraceRepository(private val directory: File) {
    init {
        require(directory.mkdirs() || directory.isDirectory)
        recoverImports()
        // A temporary file was never committed. Only this repository's known temporary files are discarded.
        directory.listFiles().orEmpty().filter { it.isDirectory && it.canonicalFile.parentFile == directory.canonicalFile }.forEach { dir ->
            dir.listFiles().orEmpty().filter { it.isFile && it.extension == "tmp" && it.nameWithoutExtension.matches(Regex("[A-Za-z0-9-]{1,80}")) }.forEach { it.delete() }
        }
    }
    @Synchronized fun usage(projectId: String): AnalysisStorageUsage {
        val files = folder(projectId).listFiles().orEmpty().filter { it.extension in setOf("trace", "partial") }
        val global = directory.listFiles().orEmpty().filter { it.isDirectory && it.name != ".imports" }
            .flatMap { it.listFiles().orEmpty().asList() }.filter { it.extension in setOf("trace", "partial") }.sumOf { it.length() }
        return AnalysisStorageUsage(files.map { it.nameWithoutExtension }.distinct().size, files.sumOf { it.length() }, global)
    }
    /** Import never prunes or replaces. Journal ownership is written before the first move. */
    @Synchronized fun commitImport(sessions: List<TraceSession>, check: () -> Unit = {}, beforeMove: (Int) -> Unit = {}) { return PerformanceSections.span("AnalysisCommit") {
        check()
        AnalysisArchive.validate(sessions)
        val projectId = sessions.first().projectId; require(sessions.all { it.projectId == projectId })
        val target = folder(projectId).apply { require(mkdirs() || isDirectory) }
        require(sessions.all { s -> listOf("trace", "partial", "tmp").none { File(target, "${s.id}.$it").exists() } }) { "既存Traceを上書きできません" }
        val root = File(directory, ".imports").apply { require(mkdirs() || isDirectory) }
        val work = File(root, java.util.UUID.randomUUID().toString()).apply { require(mkdir()) }
        var journal: kotlinx.serialization.json.JsonObject? = null
        try {
            val files = sessions.associate { s -> check(); s.id to File(work, "${s.id}.mtr").also { TraceCodec.write(s, it); TraceCodec.read(it) } }
            val budget = usage(projectId).check(sessions.size, files.values.sumOf { it.length() }); require(budget.allowed) { budget.message }
            journal = buildJsonObject {
                put("projectId", projectId); put("files", buildJsonObject { files.forEach { (id, file) -> put(id, file.inputStream().use(ProjectArchive::sha256)) } })
            }
            java.io.FileOutputStream(File(work, "journal.json")).use { it.write(journal.toString().toByteArray()); it.fd.sync() }
            files.entries.forEachIndexed { index, (id, file) -> check(); beforeMove(index); AnalysisArchive.move(file, File(target, "$id.trace")) }
            check()
            java.io.FileOutputStream(File(work, "committed")).use { it.write(1); it.fd.sync() }
            runCatching { cleanupImport(work) }
        } catch (e: Exception) {
            journal?.let { rollbackImport(it) }; cleanupImport(work); throw e
        }
        // Process termination/Error leaves a durable journal for the next Repository initialization.
        }
}
    private fun cleanupImport(work: File) {
        require(work.canonicalFile.parentFile == File(directory, ".imports").canonicalFile)
        work.listFiles().orEmpty().forEach { require(it.isFile && it.delete()) }; require(work.delete())
    }
    private fun rollbackImport(journal: JsonObject) {
        val projectId = journal.getValue("projectId").jsonPrimitive.content; val files = journal.getValue("files").jsonObject
        require(files.size in 1..TraceLimits.SESSIONS_PER_PROJECT)
        files.forEach { (id, hash) ->
            require(AnalysisArchive.validId(id) && AnalysisArchive.validHash(hash.jsonPrimitive.content))
            val file = File(folder(projectId), "$id.trace")
            if (file.exists()) {
                require(file.inputStream().use(ProjectArchive::sha256) == hash.jsonPrimitive.content) { "取込回復中の所有ファイルが変更されています" }
                require(file.delete())
            }
        }
    }
    private fun recoverImports() {
        val root = File(directory, ".imports")
        require(!root.exists() || root.canonicalFile.parentFile == directory.canonicalFile)
        root.listFiles().orEmpty().forEach { work ->
            require(work.isDirectory && AnalysisArchive.validId(work.name) && work.canonicalFile.parentFile == root.canonicalFile)
            val journal = File(work, "journal.json")
            if (journal.isFile && !File(work, "committed").exists()) {
                require(journal.length() <= 8192); rollbackImport(ImportJson.objectValue(journal.readText()))
            }
            cleanupImport(work)
        }
    }
    private fun folder(id: String): File {
        require(id.matches(Regex("[A-Za-z0-9-]{1,80}")))
        return File(directory, id).also { require(it.canonicalFile.parentFile == directory.canonicalFile) }
    }
    @Synchronized fun list(projectId: String): TraceListing {
        val dir = folder(projectId); val errors = mutableListOf<String>(); val sessions = linkedMapOf<String, TraceSession>()
        val files = dir.listFiles().orEmpty().filter { it.extension in setOf("trace", "partial") }.sortedBy { if (it.extension == "trace") 1 else 0 }
        files.forEach { file -> try {
            val s = TraceCodec.read(file); require(s.projectId == projectId && file.nameWithoutExtension == s.id)
            sessions[s.id] = if (file.extension == "partial") s.copy(end = TraceEnd.Interrupted) else s
        } catch (e: Exception) { errors += "${file.name}: ${e.message?.take(160)}" } }
        return TraceListing(sessions.values.sortedByDescending { it.startedAt }, files.sumOf { it.length() }, errors)
    }
    @Synchronized fun save(session: TraceSession, partial: Boolean = false): TraceListing {
        checkpoint(session, partial)
        return list(session.projectId)
    }
    @Synchronized fun checkpoint(session: TraceSession, partial: Boolean = true) {
        val dir = folder(session.projectId).apply { require(mkdirs() || isDirectory) }
        val target = File(dir, "${session.id}.${if (partial) "partial" else "trace"}"); val temp = File(dir, "${session.id}.tmp")
        try {
            TraceCodec.write(session, temp)
            try { Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            if (!partial) File(dir, "${session.id}.partial").takeIf { it.exists() }?.let { require(it.delete()) }
        } finally { if (temp.exists()) temp.delete() }
        prune(session.projectId, session.id)
    }
    private fun prune(projectId: String, activeId: String) {
        val dir = folder(projectId)
        fun files() = dir.listFiles().orEmpty().filter { it.extension in setOf("trace", "partial") }.sortedBy { it.lastModified() }
        var all = files()
        while (all.map { it.nameWithoutExtension }.distinct().size > TraceLimits.SESSIONS_PER_PROJECT || all.sumOf { it.length() } > TraceLimits.PROJECT_BYTES) {
            val victim = all.firstOrNull { it.nameWithoutExtension != activeId } ?: break
            val id = victim.nameWithoutExtension; all.filter { it.nameWithoutExtension == id }.forEach { require(it.delete()) }; all = files()
        }
        var global = directory.listFiles().orEmpty().filter { it.isDirectory }.flatMap { it.listFiles().orEmpty().asList() }.filter { it.extension in setOf("trace", "partial") }.sortedBy { it.lastModified() }
        while (global.sumOf { it.length() } > TraceLimits.GLOBAL_BYTES) {
            val victim = global.firstOrNull { it.parentFile != dir || it.nameWithoutExtension != activeId } ?: error("Analysis storage budgetに達しました")
            require(victim.delete()); global = global.filter { it != victim }
        }
    }
    @Synchronized fun delete(projectId: String, sessionId: String) {
        require(sessionId.matches(Regex("[A-Za-z0-9-]{1,80}")))
        val dir = folder(projectId)
        listOf("trace", "partial", "tmp").forEach { ext -> File(dir, "$sessionId.$ext").takeIf { it.exists() }?.let { require(it.delete()) } }
    }
    @Synchronized fun deleteProject(projectId: String) {
        val dir = folder(projectId)
        if (dir.exists()) { require(dir.listFiles().orEmpty().all { it.isFile && it.delete() }); require(dir.delete()) }
    }
}
