package jp.masaomaker.core

import kotlinx.serialization.json.*
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs

enum class AnalysisMatch { Exact, Historical, Possible, Incompatible }
enum class AnalysisDuplicatePolicy { SkipIdentical, ImportAsCopy }
data class AnalysisIdentity(val projectId: String, val lineageId: String, val title: String,
    val revisions: List<StageGeometryFingerprint>, val executionHash: String, val assetsHash: String,
    val runtimeHash: String, val provenanceHash: String? = null, val runtimeFamily: RuntimeFamily? = RuntimeProfiles.byHash(runtimeHash)?.family) {
    init {
        require(AnalysisArchive.validId(projectId) && AnalysisArchive.validId(lineageId))
        require(runtimeFamily == null || RuntimeProfiles.byHash(runtimeHash)?.family == runtimeFamily) { "Runtime Familyとhashが一致しません" }
        require(title.length in 1..160 && revisions.size in 1..16)
        require(revisions.map { it.stage } == revisions.indices.toList())
        require(listOfNotNull(executionHash, assetsHash, runtimeHash, provenanceHash).all(AnalysisArchive::validHash))
    }
    fun encode() = buildJsonObject {
        put("projectId", projectId); put("lineageId", lineageId); put("title", title)
        put("revisions", JsonArray(revisions.map(GeometryRevision::encode)))
        put("executionHash", executionHash); put("assetsHash", assetsHash); put("runtimeHash", runtimeHash); runtimeFamily?.let { put("runtimeFamily", it.name) }
        provenanceHash?.let { put("provenanceHash", it) }
    }
    companion object {
        fun capture(project: MasaoProject, assetsHash: String, runtimeHash: String = project.runtimeProfile.runtimeHash) = AnalysisIdentity(
            project.id, project.lineageId, project.title, GeometryRevision.capture(project),
            GeometryRevision.hashText(GeometryRevision.canonical(MasaoAdapter.exportObject(project))), assetsHash, runtimeHash,
            project.provenance?.let { GeometryRevision.hashText(GeometryRevision.canonical(it)) })
        fun decode(value: JsonObject): AnalysisIdentity {
            val revisions = value.getValue("revisions").jsonArray; require(revisions.size in 1..16)
            return AnalysisIdentity(value.getValue("projectId").jsonPrimitive.content, value.getValue("lineageId").jsonPrimitive.content,
                value.getValue("title").jsonPrimitive.content, revisions.map { GeometryRevision.decode(it.jsonObject) },
                value.getValue("executionHash").jsonPrimitive.content, value.getValue("assetsHash").jsonPrimitive.content,
                value.getValue("runtimeHash").jsonPrimitive.content, value["provenanceHash"]?.jsonPrimitive?.content, value["runtimeFamily"]?.jsonPrimitive?.content?.let(RuntimeFamily::valueOf) ?: RuntimeProfiles.byHash(value.getValue("runtimeHash").jsonPrimitive.content)?.family)
        }
    }
}
data class AnalysisBundle(val identity: AnalysisIdentity, val sessions: List<TraceSession>, val files: Map<String, File>,
    val digests: Map<String, String>, val createdAt: Long, val appVersion: String, val warnings: List<String>, val bytes: Long)
data class AnalysisImportPreview(val bundle: AnalysisBundle, val target: AnalysisIdentity, val match: AnalysisMatch, val reasons: List<String>,
    val identical: Map<String, String>, val conflicts: Set<String>, val usage: AnalysisStorageUsage,
    val existingDigests: Map<String, String>) {
    fun budget(selected: Set<String>, policy: AnalysisDuplicatePolicy): AnalysisBudget {
        val wanted = bundle.sessions.filter { it.id in selected && (policy == AnalysisDuplicatePolicy.ImportAsCopy || it.id !in identical) }
        // Reserve metadata/ID expansion; the transaction also checks the actual encoded sizes.
        return usage.check(wanted.size, wanted.sumOf { bundle.files.getValue(it.id).length() + 2048 })
    }
}
data class AnalysisBudget(val allowed: Boolean, val message: String, val sessionsAfter: Int, val projectBytesAfter: Long, val globalBytesAfter: Long)
data class AnalysisStorageUsage(val sessions: Int, val projectBytes: Long, val globalBytes: Long) {
    fun check(count: Int, bytes: Long): AnalysisBudget {
        val n = sessions + count; val p = projectBytes + bytes; val g = globalBytes + bytes
        val reason = when {
            n > TraceLimits.SESSIONS_PER_PROJECT -> "解析は作品ごとに10回までです。選択数を減らすか、不要な記録を明示的に削除してください。"
            p > TraceLimits.PROJECT_BYTES -> "作品の解析容量32MiBを超えます。記録を減らしてください。"
            g > TraceLimits.GLOBAL_BYTES -> "全解析容量128MiBを超えます。不要な記録を明示的に削除してください。"
            else -> "容量内です。既存記録は削除しません。"
        }
        return AnalysisBudget(n <= TraceLimits.SESSIONS_PER_PROJECT && p <= TraceLimits.PROJECT_BYTES && g <= TraceLimits.GLOBAL_BYTES, reason, n, p, g)
    }
}

/** Portable source evidence only. No project snapshot, bitmap, prediction or graph cache is serialized. */
object AnalysisArchive {
    const val VERSION = 1
    const val MANIFEST_BYTES = 256 * 1024
    const val COMPRESSED_BYTES = 40L * 1024 * 1024
    const val EXPANDED_BYTES = TraceLimits.PROJECT_BYTES + MANIFEST_BYTES
    private val path = Regex("traces/[A-Za-z0-9-]{1,80}\\.mtr")
    fun validId(value: String) = value.matches(Regex("[A-Za-z0-9-]{1,80}"))
    fun validHash(value: String) = value.matches(Regex("[0-9a-f]{64}"))
    private fun validateRuntime(session: TraceSession, identity: AnalysisIdentity) {
        session.executionContext?.get("runtimeHash")?.jsonPrimitive?.content?.let {
            require(it == identity.runtimeHash) { "TraceとmanifestのRuntime hashが異なります" }
        }
        if (session.executionContext?.containsKey("runtimeFamily") == true) {
            require(session.runtimeFamily != null) { "TraceのRuntime Familyとhashが矛盾しています" }
        }
        session.runtimeFamily?.let { require(it == identity.runtimeFamily) { "TraceとmanifestのRuntime Familyが異なります" } }
    }
    fun references(session: TraceSession): List<String> = listOfNotNull(session.replayParent?.sessionId,
        session.counterfactual?.get("sourceTrace")?.jsonPrimitive?.content).distinct().also { require(it.all(::validId)) }
    fun validate(sessions: List<TraceSession>) {
        require(sessions.size in 1..TraceLimits.SESSIONS_PER_PROJECT && sessions.map { it.id }.distinct().size == sessions.size)
        val byId = sessions.associateBy { it.id }
        sessions.forEach { s ->
            require(s.sourceModifiedAt in 0..32_503_680_000_000L && s.startedAt in 0..32_503_680_000_000L)
            require(s.endedAt == null || s.endedAt in s.startedAt..32_503_680_000_000L)
            require(s.start == null || s.start.x in 0 until s.widths[s.stage] && s.start.y in 0 until s.heights[s.stage])
            require(s.samples.xs.all { abs(it) <= 1_000_000f } && s.samples.ys.all { abs(it) <= 1_000_000f }) { "座標が解析範囲を超えています" }
            require(s.events.all { abs(it.rawX) <= 1_000_000f && abs(it.rawY) <= 1_000_000f })
            require(s.end != TraceEnd.Recording) { "記録中のTraceは停止してから出力してください" }
            s.counterfactual?.get("result")?.let { raw ->
                val result = CounterfactualComparison.decode(raw.jsonObject)
                require(result.checks in 0..TraceLimits.SAMPLES && result.matchedUntilFrame in -1..1_000_000)
                require(result.comparisonCpuMs.isFinite() && result.comparisonCpuMs in 0.0..600_000.0 && result.maxComparisonMs.isFinite() && result.maxComparisonMs in 0.0..600_000.0)
                require(result.takeoverFrame == null || result.takeoverFrame in 0..1_000_000)
                result.firstDivergence?.let { d ->
                    require(d.frame in 0..1_000_000 && d.timestamp in 0..TraceLimits.DURATION_MS && d.errorCells.isFinite() && d.errorCells in 0f..100_000f)
                    listOf(d.expected, d.actual).forEach { sample ->
                        require(sample.t in 0..TraceLimits.DURATION_MS && sample.stage in s.widths.indices && sample.rawX.isFinite() && sample.rawY.isFinite() && abs(sample.rawX) <= 1_000_000f && abs(sample.rawY) <= 1_000_000f)
                    }
                }
            }
            references(s)
            fun visit(id: String, chain: Set<String>) {
                require(id !in chain && chain.size < TraceLimits.SESSIONS_PER_PROJECT) { "解析の親参照が循環、または深すぎます" }
                byId[id]?.let { references(it).forEach { parent -> visit(parent, chain + id) } }
            }
            visit(s.id, emptySet())
        }
    }
    fun select(sessions: List<TraceSession>, selected: Set<String>, includeDependencies: Boolean): List<TraceSession> {
        require(selected.isNotEmpty() && selected.all { id -> sessions.any { it.id == id } })
        val byId = sessions.associateBy { it.id }; val ids = selected.toMutableSet()
        if (includeDependencies) {
            fun add(id: String) { byId[id]?.let { references(it).forEach { ref -> if (ref in byId && ids.add(ref)) add(ref) } } }
            selected.forEach(::add)
        }
        return sessions.filter { it.id in ids }.also(::validate)
    }
    /** Content identity includes ancestor content, but excludes local IDs/import provenance. */
    fun contentDigests(sessions: List<TraceSession>, staging: File, check: () -> Unit = {}): Map<String, String> {
        val result = linkedMapOf<String, String>(); val byId = sessions.associateBy { it.id }; val visiting = hashSetOf<String>()
        fun digest(id: String): String {
            check()
            result[id]?.let { return it }; require(visiting.add(id))
            val s = byId.getValue(id)
            fun reference(ref: String) = if (ref in byId) digest(ref) else "missing-$ref"
            val parent = s.replayParent?.let { it.copy(sessionId = if (it.sessionId in byId) reference(it.sessionId) else it.sessionId) }
            val cf = s.counterfactual?.let { value -> JsonObject(value + listOfNotNull(value["sourceTrace"]?.jsonPrimitive?.content?.let { "sourceTrace" to JsonPrimitive(reference(it)) }).toMap()) }
            val normalized = s.copy(id = "identity", projectId = "identity", replayParent = parent, counterfactual = cf, analysisOrigin = null)
            val temp = File(staging, "digest-${UUID.randomUUID()}.tmp")
            val hash = try { TraceCodec.write(normalized, temp); temp.inputStream().use(ProjectArchive::sha256) } finally { temp.delete() }
            visiting.remove(id); result[id] = hash; return hash
        }
        sessions.forEach { digest(it.id) }; return result
    }
    fun write(identity: AnalysisIdentity, sessions: List<TraceSession>, destination: File, appVersion: String = "0.10.0", check: () -> Unit = {}): File { return PerformanceSections.span("AnalysisExport") {
        check()
        validate(sessions); sessions.forEach { validateRuntime(it, identity) }; require(sessions.all { it.projectId == identity.projectId }); require(appVersion.length in 1..40)
        require(!destination.exists()) { "出力先が既に存在します" }
        val work = File(destination.parentFile, "analysis-export-${UUID.randomUUID()}").apply { require(mkdirs()) }
        val pending = File(destination.parentFile, destination.name + ".pending")
        require(!pending.exists())
        try {
            val files = sessions.associate { s -> check(); s.id to File(work, "${s.id}.mtr").also { TraceCodec.write(s, it) } }
            require(files.values.sumOf { it.length() } <= TraceLimits.PROJECT_BYTES)
            val digests = contentDigests(sessions, work, check)
            val missing = sessions.flatMap(::references).distinct() - files.keys
            val manifest = buildJsonObject {
                put("format", "masao-analysis"); put("archiveVersion", VERSION); put("createdAt", System.currentTimeMillis()); put("appVersion", appVersion)
                put("sourceProjectId", identity.projectId); put("identity", identity.encode()); put("modelVersion", PhysicsLab.MODEL_VERSION)
                put("evidence", JsonArray(listOf("OBSERVED samples/events/inputs", "INFERRED jump/death classification regenerated", "PREDICTED and DERIVED caches excluded").map(::JsonPrimitive)))
                put("warnings", JsonArray(missing.map { JsonPrimitive("Missing dependency: $it") }))
                put("traces", JsonArray(sessions.map { s -> buildJsonObject {
                    put("id", s.id); put("path", "traces/${s.id}.mtr"); put("bytes", files.getValue(s.id).length())
                    put("sha256", files.getValue(s.id).inputStream().use(ProjectArchive::sha256)); put("contentDigest", digests.getValue(s.id))
                    put("parents", JsonArray(references(s).map(::JsonPrimitive)))
                } }))
            }.toString().toByteArray(Charsets.UTF_8)
            require(manifest.size <= MANIFEST_BYTES)
            FileOutputStream(pending).use { out ->
                ZipOutputStream(out).use { zip ->
                    zip.putNextEntry(ZipEntry("manifest.json")); zip.write(manifest); zip.closeEntry()
                    files.forEach { (id, file) -> check(); zip.putNextEntry(ZipEntry("traces/$id.mtr")); file.inputStream().use { copy(it, zip, check) }; zip.closeEntry() }
                    zip.finish(); out.fd.sync()
                }
            }
            val verify = File(work, "verify").apply { require(mkdir()) }; read(pending, verify, check)
            check(); move(pending, destination); return destination
        } finally { pending.delete(); work.walkBottomUp().forEach { it.delete() } }
        }
}
    fun copy(input: InputStream, output: OutputStream, check: () -> Unit = {}) {
        val buffer = ByteArray(8192)
        while(true) { check(); val n = input.read(buffer); if(n < 0) break; require(n > 0); output.write(buffer, 0, n) }
    }
    fun copyBounded(input: InputStream, target: File, check: () -> Unit = {}) {
        FileOutputStream(target).use { out -> val buffer = ByteArray(8192); var bytes = 0L
            while (true) { check(); val n = input.read(buffer); if (n < 0) break; require(n > 0); bytes += n; require(bytes <= COMPRESSED_BYTES) { "解析Archiveは40MiB以下にしてください" }; out.write(buffer, 0, n) }; out.fd.sync()
        }
    }
    fun read(archive: File, staging: File, check: () -> Unit = {}): AnalysisBundle { return PerformanceSections.span("AnalysisValidate") {
        check()
        require(archive.length() in 22..COMPRESSED_BYTES && staging.isDirectory && staging.listFiles().orEmpty().isEmpty())
        inspectCentralDirectory(archive)
        val files = linkedMapOf<String, File>(); var expanded = 0L
        ZipFile(archive).use { zip ->
            val entries = zip.entries().toList()
            require(entries.size in 2..11 && entries.map { it.name }.distinct().size == entries.size) { "解析Archiveの重複・過剰entryです" }
            require(entries.all { !it.isDirectory && (it.name == "manifest.json" || path.matches(it.name)) && it.method in setOf(ZipEntry.STORED, ZipEntry.DEFLATED) }) { "解析Archiveの不正なパス・entryです" }
            entries.forEach { e ->
                check()
                val limit = if (e.name == "manifest.json") MANIFEST_BYTES else TraceLimits.FILE_BYTES
                require(e.size in 0..limit.toLong() && e.compressedSize >= 0 && (e.size <= 1024 * 1024 || e.size <= maxOf(1, e.compressedSize) * 2000)) { "entryのサイズ・圧縮率が上限を超えました" }
                val file = File(staging, e.name.replace('/', '_')); require(file.canonicalFile.parentFile == staging.canonicalFile)
                var size = 0L; val crc = CRC32()
                file.outputStream().use { out -> zip.getInputStream(e).use { input -> val buffer = ByteArray(8192)
                    while (true) { check(); val n = input.read(buffer); if (n < 0) break; require(n > 0); size += n; expanded += n
                        require(size <= limit && expanded <= EXPANDED_BYTES); crc.update(buffer, 0, n); out.write(buffer, 0, n) }
                } }
                require(size == e.size && crc.value == e.crc) { "ZIP CRC・サイズが一致しません" }; files[e.name] = file
            }
        }
        val manifest = ImportJson.objectValue(files["manifest.json"]?.readText(Charsets.UTF_8) ?: error("manifestがありません"))
        require(manifest["format"]?.jsonPrimitive?.content == "masao-analysis")
        require(manifest["archiveVersion"]?.jsonPrimitive?.intOrNull == VERSION) { "未対応の解析Archiveです。新しいアプリが必要です。" }
        val createdAt = manifest.getValue("createdAt").jsonPrimitive.long; require(createdAt in 0..32_503_680_000_000L)
        val appVersion = manifest.getValue("appVersion").jsonPrimitive.content; require(appVersion.length in 1..40)
        val identity = AnalysisIdentity.decode(manifest.getValue("identity").jsonObject)
        require(manifest["sourceProjectId"]?.jsonPrimitive?.content == identity.projectId)
        val entries = manifest.getValue("traces").jsonArray; require(entries.size in 1..10)
        val sessions = arrayListOf<TraceSession>(); val traceFiles = linkedMapOf<String, File>(); val expectedDigests = linkedMapOf<String, String>()
        entries.forEach { raw ->
            check()
            val entry = raw.jsonObject; val id = entry.getValue("id").jsonPrimitive.content; require(validId(id) && id !in traceFiles)
            val name = entry.getValue("path").jsonPrimitive.content; require(name == "traces/$id.mtr")
            val file = files[name] ?: error("Traceがありません: $id")
            require(entry.getValue("bytes").jsonPrimitive.long == file.length() && entry.getValue("sha256").jsonPrimitive.content == file.inputStream().use(ProjectArchive::sha256)) { "解析ArchiveのSHA-256が一致しません" }
            val session = TraceCodec.read(file); require(session.id == id && session.projectId == identity.projectId)
            validateRuntime(session, identity)
            require(entry.getValue("parents").jsonArray.map { it.jsonPrimitive.content } == references(session)) { "親参照がmanifestと一致しません" }
            val digest = entry.getValue("contentDigest").jsonPrimitive.content; require(validHash(digest))
            sessions += session; traceFiles[id] = file; expectedDigests[id] = digest
        }
        require(files.keys == traceFiles.keys.map { "traces/$it.mtr" }.toSet() + "manifest.json")
        validate(sessions)
        val digests = contentDigests(sessions, staging, check); require(digests == expectedDigests) { "解析内容のdigestが一致しません" }
        val warnings = (manifest["warnings"]?.jsonArray ?: JsonArray(emptyList())).also { require(it.size <= 20) }.map { it.jsonPrimitive.content.also { text -> require(text.length <= 300) } }.toMutableList()
        (sessions.flatMap(::references).distinct() - traceFiles.keys).forEach { warnings += "親・比較元が含まれません: $it（必要なExact Replayは不可）" }
        if (manifest["modelVersion"]?.jsonPrimitive?.content != PhysicsLab.MODEL_VERSION) warnings += "モデル版が異なります。予測・Validated evidenceは現在のモデルで再生成します。"
        return AnalysisBundle(identity, sessions, traceFiles, digests, createdAt, appVersion, warnings.distinct(), expanded)
        }
}
    fun preview(bundle: AnalysisBundle, target: AnalysisIdentity, existing: List<TraceSession>, usage: AnalysisStorageUsage, staging: File): AnalysisImportPreview {
        val sameRuntime = bundle.identity.runtimeHash == target.runtimeHash && bundle.identity.runtimeFamily != null && bundle.identity.runtimeFamily == target.runtimeFamily && RuntimeProfiles.byHash(target.runtimeHash) != null
        val geometry = bundle.identity.revisions.map { it.hash } == target.revisions.map { it.hash }
        val execution = bundle.identity.executionHash == target.executionHash && bundle.identity.assetsHash == target.assetsHash
        val lineage = bundle.identity.lineageId == target.lineageId
        val match = when { !sameRuntime -> AnalysisMatch.Incompatible; lineage && geometry && execution -> AnalysisMatch.Exact
            lineage -> AnalysisMatch.Historical; geometry && execution -> AnalysisMatch.Possible; else -> AnalysisMatch.Incompatible }
        val reasons = buildList {
            add(if (lineage) "作品の系統が一致します" else "作品の系統が異なります")
            add(if (geometry) "現在地形が一致します" else "記録元と現在の地形・設定が異なります")
            add(if (execution) "実行設定・素材hashが一致します" else "実行設定または素材hashが異なります")
            if (!sameRuntime) add("Runtime hashが非対応です")
            if (match == AnalysisMatch.Possible) add("内容は一致しますが、同じ作品であることを明示確認してください")
            if (match == AnalysisMatch.Historical) add("旧Revisionの記録として取り込みます。現在地形でのExact Replayを保証しません")
        }
        val oldDigests = if (existing.isEmpty()) emptyMap() else contentDigests(existing, staging)
        val identical = bundle.digests.mapNotNull { (id, digest) -> existing.firstOrNull { old ->
            oldDigests[old.id] == digest || old.analysisOrigin?.let { it["sourceLineage"]?.jsonPrimitive?.content == bundle.identity.lineageId && it["sourceDigest"]?.jsonPrimitive?.content == digest && it["localDigest"]?.jsonPrimitive?.content == oldDigests[old.id] } == true
        }?.let { id to it.id } }.toMap()
        return AnalysisImportPreview(bundle, target, match, reasons, identical, bundle.sessions.map { it.id }.toSet().intersect(existing.map { it.id }.toSet()), usage, oldDigests)
    }
    fun import(preview: AnalysisImportPreview, target: AnalysisIdentity, repository: TraceRepository, selected: Set<String>,
        policy: AnalysisDuplicatePolicy = AnalysisDuplicatePolicy.SkipIdentical, confirmPossible: Boolean = false, check: () -> Unit = {}): Map<String, String> { return PerformanceSections.span("AnalysisImport") { synchronized(repository) {
        check()
        require(target == preview.target) { "作品が変更されました。プレビューを開き直してください" }
        require(preview.match != AnalysisMatch.Incompatible) { "別作品・非対応Runtimeの解析は取り込めません" }
        require(preview.match != AnalysisMatch.Possible || confirmPossible) { "同じ作品か確認が必要です" }
        val current = repository.list(target.projectId).sessions
        val digestWork = preview.bundle.files.values.first().parentFile
        require(contentDigests(current, digestWork, check) == preview.existingDigests) { "解析記録が変わりました。プレビューを開き直してください" }
        // The caller must present a new preview if the project or storage changed while it was open.
        require(preview.usage == repository.usage(target.projectId)) { "解析容量が変わりました。プレビューを開き直してください" }
        require(preview.identical.values.all { id -> current.any { it.id == id } })
        require(selected.isNotEmpty() && selected.all { id -> preview.bundle.sessions.any { it.id == id } })
        val budget = preview.budget(selected, policy); require(budget.allowed) { budget.message }
        val remap = linkedMapOf<String, String>()
        preview.bundle.sessions.filter { it.id in selected }.forEach { s -> remap[s.id] = if (policy == AnalysisDuplicatePolicy.SkipIdentical && s.id in preview.identical) preview.identical.getValue(s.id) else UUID.randomUUID().toString() }
        // An omitted parent must never accidentally bind to an unrelated local ID.
        preview.bundle.sessions.filter { it.id in selected }.flatMap(::references).distinct().forEach { ref -> remap.putIfAbsent(ref,
            if (policy == AnalysisDuplicatePolicy.SkipIdentical) preview.identical[ref] ?: UUID.randomUUID().toString() else UUID.randomUUID().toString()) }
        val imported = preview.bundle.sessions.filter { it.id in selected && (policy == AnalysisDuplicatePolicy.ImportAsCopy || it.id !in preview.identical) }.map { s ->
            val cf = s.counterfactual?.let { JsonObject(it + listOfNotNull(it["sourceTrace"]?.jsonPrimitive?.content?.let { ref -> "sourceTrace" to JsonPrimitive(remap.getValue(ref)) }).toMap()) }
            s.copy(id = remap.getValue(s.id), projectId = target.projectId, replayParent = s.replayParent?.let { it.copy(sessionId = remap.getValue(it.sessionId)) }, counterfactual = cf,
                analysisOrigin = buildJsonObject { put("sourceLineage", preview.bundle.identity.lineageId); put("sourceTrace", s.id); put("sourceDigest", preview.bundle.digests.getValue(s.id)); put("match", preview.match.name) })
        }
        if (imported.isNotEmpty()) {
            val digests = contentDigests(current + imported, digestWork, check)
            repository.commitImport(imported.map { it.copy(analysisOrigin = JsonObject(it.analysisOrigin!! + ("localDigest" to JsonPrimitive(digests.getValue(it.id))))) }, check = check)
        }
        return remap.filterKeys { it in selected }
    }
        }
}
    internal fun move(from: File, to: File) {
        try { Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE) }
        catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(from.toPath(), to.toPath()) }
    }
    /** Central Unix mode is checked explicitly; extraction always creates regular private files. ZIP64/encryption are outside v1. */
    private fun inspectCentralDirectory(file: File) = RandomAccessFile(file, "r").use { input ->
        val tailSize = minOf(file.length(), 65_557).toInt(); val tail = ByteArray(tailSize)
        input.seek(file.length() - tailSize); input.readFully(tail)
        fun u16(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 255) or ((bytes[at + 1].toInt() and 255) shl 8)
        fun u32(bytes: ByteArray, at: Int) = (0..3).fold(0L) { value, i -> value or ((bytes[at + i].toLong() and 255) shl (8 * i)) }
        val end = (tail.size - 22 downTo 0).firstOrNull { u32(tail, it) == 0x06054b50L && it + 22 + u16(tail, it + 20) == tail.size } ?: error("ZIP終端がありません")
        require(u16(tail, end + 4) == 0 && u16(tail, end + 6) == 0 && u16(tail, end + 8) == u16(tail, end + 10))
        val count = u16(tail, end + 10); require(count in 2..11)
        val offset = u32(tail, end + 16); val length = u32(tail, end + 12)
        require(offset + length == file.length() - tailSize + end)
        input.seek(offset)
        data class Header(val offset: Long, val crc: Long, val compressed: Long, val expanded: Long, val flags: Int, val method: Int, val name: ByteArray)
        val locals = arrayListOf<Header>()
        repeat(count) {
            val header = ByteArray(46); input.readFully(header); require(u32(header, 0) == 0x02014b50L)
            require(u16(header, 8) and 1 == 0 && u16(header, 34) == 0) { "暗号化・分割ZIPは対応しません" }
            val mode = ((u32(header, 38) ushr 16).toInt() and 0xf000)
            require(mode == 0 || mode == 0x8000) { "symlink・特殊ファイルは取込できません" }
            require(u32(header, 20) != 0xffffffffL && u32(header, 24) != 0xffffffffL && u32(header, 42) != 0xffffffffL)
            val nameSize = u16(header, 28); val skip = nameSize + u16(header, 30) + u16(header, 32); require(input.filePointer + skip <= offset + length)
            val name = ByteArray(nameSize); input.readFully(name)
            locals += Header(u32(header, 42), u32(header, 16), u32(header, 20), u32(header, 24), u16(header, 8), u16(header, 10), name)
            input.seek(input.filePointer + skip - nameSize)
        }
        require(input.filePointer == offset + length)
        val ordered = locals.sortedBy { it.offset }; require(ordered.first().offset == 0L && ordered.map { it.offset }.distinct().size == count)
        ordered.forEachIndexed { index, entry ->
            input.seek(entry.offset); val header = ByteArray(30); input.readFully(header)
            require(u32(header, 0) == 0x04034b50L && u16(header, 6) == entry.flags && u16(header, 8) == entry.method)
            val name = ByteArray(u16(header, 26)); input.readFully(name); require(name.contentEquals(entry.name)) { "ZIP local/centralのパスが一致しません" }
            val dataEnd = input.filePointer + u16(header, 28) + entry.compressed
            val next = ordered.getOrNull(index + 1)?.offset ?: offset; require(dataEnd <= next)
            if (entry.flags and 8 == 0) require(dataEnd == next && u32(header, 14) == entry.crc && u32(header, 18) == entry.compressed && u32(header, 22) == entry.expanded)
            else {
                val descriptorSize = (next - dataEnd).toInt(); require(descriptorSize in setOf(12, 16)); input.seek(dataEnd)
                val descriptor = ByteArray(descriptorSize); input.readFully(descriptor); val begin = if(descriptorSize == 16) 4 else 0
                require(begin == 0 || u32(descriptor, 0) == 0x08074b50L)
                require(u32(descriptor, begin) == entry.crc && u32(descriptor, begin + 4) == entry.compressed && u32(descriptor, begin + 8) == entry.expanded)
            }
        }
    }
}
