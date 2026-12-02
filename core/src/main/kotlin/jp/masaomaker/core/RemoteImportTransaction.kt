package jp.masaomaker.core

import kotlinx.serialization.json.*
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** FIFO caller only. A durable journal makes new-project imports recoverable before library enumeration. */
class RemoteImportTransaction(private val root: File, private val assets: File, private val repository: ProjectRepository) {
    init { require(root.isDirectory || root.mkdirs()); require(assets.isDirectory || assets.mkdirs()) }
    private fun write(file: File, bytes: ByteArray) {
        val temp = File(file.path + ".tmp"); FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    fun recover() {
        root.listFiles().orEmpty().filter { it.isDirectory }.forEach { staging ->
            val journal = File(staging, "journal.json")
            if (journal.isFile) {
                val data = MasaoAdapter.json.parseToJsonElement(journal.readText()).jsonObject
                val id = data.getValue("id").jsonPrimitive.content; require(id.matches(Regex("[A-Za-z0-9-]{1,80}")))
                if (data["committed"]?.jsonPrimitive?.boolean != true) {
                    repository.delete(id)
                    data.getValue("files").jsonArray.forEach { entry -> val name = entry.jsonPrimitive.content
                        require(name.matches(Regex("[A-Za-z0-9-]{1,80}\\.(png|gif|jpg|webp|wav|mp3|ogg)")))
                        val target = File(assets, "$id-$name"); if (target.exists()) require(target.delete())
                    }
                }
            }
            removeStaging(staging)
        }
    }
    private fun removeStaging(staging: File) { require(staging.canonicalFile.parentFile == root.canonicalFile); staging.walkBottomUp().forEach { require(it.delete()) } }
    fun commit(prepared: PreparedRemoteImport, cancellation: ImportCancellation = ImportCancellation(), validate: (File, String) -> Unit = { _, _ -> },
        checkpoint: (String) -> Unit = {}): Workspace { return PerformanceSections.span("RemoteImportCommit") {
        val id = prepared.workspace.project.id
        val staging = File(root, id); require(!staging.exists() && staging.mkdirs())
        val journal = File(staging, "journal.json")
        fun journal(committed: Boolean) = buildJsonObject { put("id", id); put("committed", committed); put("files", JsonArray(prepared.files.keys.map(::JsonPrimitive))) }.toString().toByteArray()
        try {
            cancellation.check(); require(prepared.files.size <= 128)
            prepared.files.forEach { (name, bytes) ->
                require(name.matches(Regex("[A-Za-z0-9-]{1,80}\\.(png|gif|jpg|webp|wav|mp3|ogg)")))
                val file = File(staging, name); write(file, bytes); validate(file, name.substringAfterLast('.')); cancellation.check()
            }
            SnapshotCodec.decode(SnapshotCodec.encode(prepared.workspace))
            require(repository.listMetadata().projects.none { it.id == id }) { "取込IDが既存作品と重複しています" }
            require(prepared.files.keys.none { File(assets, "$id-$it").exists() }) { "取込素材のIDが重複しています" }
            write(journal, journal(false)); checkpoint("journal")
            prepared.files.keys.forEach { name -> cancellation.check(); val target = File(assets, "$id-$name"); require(!target.exists()); Files.move(File(staging, name).toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE) }
            checkpoint("assets"); cancellation.check(); repository.save(prepared.workspace); checkpoint("project")
            // Cancellation after save still rolls back until the durable commit marker is written.
            cancellation.check(); write(journal, journal(true)); runCatching { removeStaging(staging) }
            return prepared.workspace
        } catch (e: Exception) {
            if (journal.exists()) {
                runCatching { repository.delete(id) }.getOrThrow()
                prepared.files.keys.forEach { name -> val target = File(assets, "$id-$name"); if (target.exists()) require(target.delete()) }
            }
            if (staging.exists()) removeStaging(staging)
            throw e
        }
        }
}
}

