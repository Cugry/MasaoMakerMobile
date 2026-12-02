package jp.masaomaker.core

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException

data class LoadedProject(val workspace: Workspace, val recovered: Boolean = false)
data class ProjectListing(val projects: List<Workspace>, val errors: List<String>)
class ProjectRepository(private val directory: File, private val onTiming: ((String, Long) -> Unit)? = null) {
    private val indexFile get() = File(directory, "_index.json")
    private var summaries: MutableMap<String, ProjectSummary>? = null
    private var overviewStage: Stage? = null
    private var overviewCache: Overview? = null
    private var lastSavedId: String? = null
    private var lastSavedText: String? = null
    private inline fun <T> timed(name: String, block: () -> T): T {
        val start = if (onTiming != null) System.nanoTime() else 0L
        return block().also { onTiming?.invoke(name, System.nanoTime() - start) }
    }
    private fun index(): MutableMap<String, ProjectSummary> {
        summaries?.let { return it }
        val values = if (indexFile.isFile && indexFile.length() <= 32L * 1024 * 1024) runCatching { ProjectIndexCodec.decode(indexFile.readText()) }.getOrElse { emptyList() } else emptyList()
        return values.associateBy { it.id }.toMutableMap().also { summaries = it }
    }
    private fun register(workspace: Workspace) {
        val p = workspace.project; val s = p.stages.first(); val f = file(p.id)
        val overview = overviewCache?.takeIf { overviewStage === s } ?: Overviews.create(s).also { overviewStage = s; overviewCache = it }
        index()[p.id] = ProjectSummary(p.id, p.title, p.modifiedAt, s.width, s.height, p.stages.size, 2, overview, f.lastModified(), f.length())
        val text = timed("indexEncode") { ProjectIndexCodec.encode(index().values.toList()) }
        timed("indexWrite") { atomicWrite(indexFile, text) }
    }
    /** Only missing/changed snapshots are decoded. Existing v1 snapshots register once. */
    @Synchronized fun listMetadata(): IndexListing { return PerformanceSections.span("ProjectIndex") {
        val errors = mutableListOf<String>(); var changed = false
        val files = directory.listFiles()?.filter { it.extension == "json" && it.name != "_index.json" } ?: error("保存フォルダを読めません")
        val ids = files.map { it.nameWithoutExtension }.toSet()
        if (index().keys.any { it !in ids }) { index().keys.retainAll(ids); changed = true }
        files.forEach { f ->
            val entry = index()[f.nameWithoutExtension]
            if (entry == null || entry.fileTime != f.lastModified() || entry.fileSize != f.length()) try {
                val loaded = load(f.nameWithoutExtension); register(loaded.workspace); changed = true
                if (loaded.recovered) errors += "${loaded.workspace.project.title}: バックアップから復元可能です"
            } catch (e: Exception) { errors += "${f.name}: ${e.message}"; index().remove(f.nameWithoutExtension); changed = true }
        }
        if (changed) atomicWrite(indexFile, ProjectIndexCodec.encode(index().values.toList()))
        return IndexListing(index().values.sortedByDescending { it.modifiedAt }, errors)
        }
}
    init { require(directory.isDirectory || directory.mkdirs()) { "保存フォルダを作成できません" } }
    private fun file(id: String): File {
        require(id.matches(Regex("[A-Za-z0-9-]{1,80}")))
        return File(directory, "$id.json")
    }
    @Synchronized fun exists(id: String): Boolean = file(id).let { it.isFile || File(it.path + ".bak").isFile }
    @Synchronized fun save(workspace: Workspace) {
        val target = file(workspace.project.id)
        if (target.exists()) {
            // Never replace a valid backup with a corrupt current snapshot.
            val current = timed("backupRead") { target.readText() }
            if (lastSavedId != workspace.project.id || lastSavedText != current) timed("backupValidation") { SnapshotCodec.decode(current) }
            timed("backupWrite") { atomicWrite(File(target.path + ".bak"), current) }
        }
        val encoded = timed("snapshotEncode") { SnapshotCodec.encode(workspace) }
        timed("snapshotWrite") { atomicWrite(target, encoded) }; lastSavedId = workspace.project.id; lastSavedText = encoded
        register(workspace)
    }
    @Synchronized fun load(id: String): LoadedProject { return PerformanceSections.span("ProjectLoad") {
        val target = file(id)
        fun readChecked(file: File): Workspace {
            val text = file.readText(); val started = if (onTiming != null) System.nanoTime() else 0L
            val decoded = SnapshotCodec.decode(text)
            onTiming?.invoke("snapshotDecode", System.nanoTime() - started)
            require(decoded.project.id == id) { "保存ファイルのIDが一致しません" }
            // A successful load already validated this exact file. An external change still
            // fails the content comparison in save(), so backup integrity remains guarded.
            if (file == target) { lastSavedId = id; lastSavedText = text }
            return decoded
        }
        try { return LoadedProject(readChecked(target)) }
        catch (failure: Exception) {
            val backup = File(target.path + ".bak")
            if (!backup.exists()) throw IllegalStateException("読み込みに失敗しました: $id", failure)
            try { return LoadedProject(readChecked(backup), true) }
            catch (backupFailure: Exception) { failure.addSuppressed(backupFailure); throw IllegalStateException("保存とバックアップの両方を読み込めません: $id", failure) }
        }
        }
}
    @Synchronized fun list(): ProjectListing {
        val errors = mutableListOf<String>()
        val files = directory.listFiles() ?: error("保存フォルダを読めません")
        val projects = files.filter { it.extension == "json" && it.name != "_index.json" }.mapNotNull { file ->
            try { val loaded = load(file.nameWithoutExtension)
                if (loaded.recovered) errors.add("${loaded.workspace.project.title}: バックアップから復元可能です")
                loaded.workspace
            } catch (e: Exception) { errors.add("${file.name}: ${e.message}"); null }
        }.sortedByDescending { it.project.modifiedAt }
        return ProjectListing(projects, errors)
    }
    @Synchronized fun delete(id: String) {
        val target = file(id)
        (listOf(target, File(target.path + ".bak"), File(target.path + ".tmp")) +
            directory.listFiles().orEmpty().filter { it.name.startsWith("$id.json.corrupt-") }).forEach {
            if (it.exists()) require(it.delete()) { "削除できません: ${it.name}" }
        }
        index().remove(id); overviewStage = null; overviewCache = null; atomicWrite(indexFile, ProjectIndexCodec.encode(index().values.toList()))
    }
    // Called explicitly after informing the user that the backup was recovered.
    @Synchronized fun repairRecovered(workspace: Workspace) {
        val target = file(workspace.project.id)
        if (target.exists()) Files.move(target.toPath(), File(target.path + ".corrupt-${System.currentTimeMillis()}").toPath())
        atomicWrite(target, SnapshotCodec.encode(workspace))
    }
    private fun atomicWrite(target: File, text: String) {
        val temp = File(target.path + ".tmp")
        FileOutputStream(temp).use { stream ->
            val writer = java.io.OutputStreamWriter(stream, Charsets.UTF_8)
            writer.write(text); writer.flush(); stream.fd.sync()
        }
        try { Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        catch (_: AtomicMoveNotSupportedException) { Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
    }
}
