package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class Phase9AnalysisArchiveTest {
    private fun work() = Files.createTempDirectory("phase9").toFile().apply { deleteOnExit() }
    private fun identity(p: MasaoProject) = AnalysisIdentity.capture(p, GeometryRevision.hashText("assets"))
    private fun trace(p: MasaoProject, id: String = "root", parent: ReplayParent? = null, cf: String? = null, full: Boolean = true): TraceSession {
        val base = TraceSession(id, p.id, 1, 1, null, TraceLaunchMode.NormalPlay, 0, null,
            intArrayOf(20), intArrayOf(15), 33, telemetryVersion = if (full) 2 else 1,
            inputs = if (full) InputTimeline() else null, replayParent = parent, revisions = GeometryRevision.capture(p),
            physicsContext = PhysicsContext.from(p), runtimeIdentity = GeometryRevision.hashText("execution"),
            counterfactual = cf?.let { buildJsonObject { put("sourceTrace", it); put("policy", "Stop") } })
        val builder = TraceBuilder(base)
        builder.add(TraceSample(0, 0, 96f, 448f, 101, 0, 1, 1, if (full) 0 else -1, 300, 3, 0, 0))
        builder.add(TraceSample(33, 0, 96f, 448f, 101, 0, 1, 1, if (full) 1 else -1, 300, 3, 0, 0))
        builder.event(TraceEvent(33, TraceEventType.PlayStop, 0, 96f, 448f))
        return builder.snapshot(TraceEnd.Stopped, 34)
    }
    private fun bundle(root: File, p: MasaoProject, sessions: List<TraceSession>): AnalysisBundle {
        val archive = AnalysisArchive.write(identity(p), sessions, File(root, "${System.nanoTime()}.masao-analysis"))
        return AnalysisArchive.read(archive, File(root, "read-${System.nanoTime()}").apply { mkdir() })
    }
    private fun preview(root: File, b: AnalysisBundle, target: MasaoProject, repo: TraceRepository) =
        AnalysisArchive.preview(b, identity(target), repo.list(target.id).sessions, repo.usage(target.id), root)
    private fun rejected(block: () -> Unit) { try { block(); fail("must reject") } catch (_: IllegalArgumentException) {} catch (_: IllegalStateException) {} catch (_: java.util.zip.ZipException) {} }

    @Test fun portableImportRemapsParentAndCounterfactualAndSkipsReimport() {
        val root = work(); val p = MasaoProject.blank(width = 20, height = 15); val target = p.copy(id = "other-device")
        val sessions = listOf(trace(p), trace(p, "child", ReplayParent("root", 0, 0)), trace(p, "comparison", cf = "child", full = false))
        val b = bundle(root, p, sessions); val repo = TraceRepository(File(root, "repository"))
        val initial = preview(root, b, target, repo); assertEquals(AnalysisMatch.Exact, initial.match)
        val ids = AnalysisArchive.import(initial, identity(target), repo, sessions.map { it.id }.toSet())
        assertEquals(ids["root"], repo.list(target.id).sessions.single { it.id == ids["child"] }.replayParent!!.sessionId)
        assertEquals(ids["child"], repo.list(target.id).sessions.single { it.id == ids["comparison"] }.counterfactual!!["sourceTrace"]!!.jsonPrimitive.content)
        assertEquals(ReplayCapability.PositionOnly, repo.list(target.id).sessions.single { it.id == ids["comparison"] }.replayCapability)
        val again = preview(root, b, target, repo); assertEquals(3, again.identical.size)
        AnalysisArchive.import(again, identity(target), repo, sessions.map { it.id }.toSet()); assertEquals(3, repo.list(target.id).sessions.size)
        val exported = bundle(root, target, repo.list(target.id).sessions); val third = TraceRepository(File(root, "third"))
        val thirdProject = target.copy(id = "third-device")
        AnalysisArchive.import(preview(root, exported, thirdProject, third), identity(thirdProject), third, exported.sessions.map { it.id }.toSet())
        assertEquals(3, third.list(thirdProject.id).sessions.size)
    }
    @Test fun wrongProjectAndStalePreviewRejectWhileHistoricalAndPossibleAreExplicit() {
        val root = work(); val p = MasaoProject.blank(width = 20, height = 15); val b = bundle(root, p, listOf(trace(p)))
        val repo = TraceRepository(File(root, "repo")); val other = MasaoProject.blank(width = 21, height = 15).copy(id = p.id)
        val wrong = preview(root, b, other, repo); assertEquals(AnalysisMatch.Incompatible, wrong.match)
        rejected { AnalysisArchive.import(wrong, identity(other), repo, setOf("root")) }
        val possible = MasaoProject.blank(width = 20, height = 15); val check = preview(root, b, possible, repo)
        assertEquals(AnalysisMatch.Possible, check.match); rejected { AnalysisArchive.import(check, identity(possible), repo, setOf("root")) }
        val changed = p.copy(id = "old-version", parameters = p.parameters + ("game_speed" to "70"))
        val historical = preview(root, b, changed, repo); assertEquals(AnalysisMatch.Historical, historical.match)
        rejected { AnalysisArchive.import(historical, identity(changed.copy(parameters = p.parameters)), repo, setOf("root")) }
        AnalysisArchive.import(historical, identity(changed), repo, setOf("root")); assertEquals(1, repo.list(changed.id).sessions.size)
        AnalysisArchive.import(preview(root, b, possible, repo), identity(possible), repo, setOf("root"), confirmPossible = true)
    }
    @Test fun collisionNeverOverwritesAndOmittedParentCannotBindToLocalTrace() {
        val root = work(); val p = MasaoProject.blank(width = 20, height = 15); val repo = TraceRepository(File(root, "repo"))
        repo.save(trace(p).copy(runtimeIdentity = GeometryRevision.hashText("other execution")))
        val original = File(root, "repo/${p.id}/root.trace").readBytes()
        val b = bundle(root, p, listOf(trace(p, "child", ReplayParent("root", 0, 0))))
        val ids = AnalysisArchive.import(preview(root, b, p, repo), identity(p), repo, setOf("child"))
        val child = repo.list(p.id).sessions.single { it.id == ids["child"] }
        assertNotEquals("root", child.replayParent!!.sessionId)
        rejected { ReplayLineage.resolve(child, repo.list(p.id).sessions) }
        assertArrayEquals(original, File(root, "repo/${p.id}/root.trace").readBytes())
        val again = preview(root, b, p, repo); assertEquals(1, again.identical.size)
        val collision = bundle(root, p, listOf(trace(p))); val review = preview(root, collision, p, repo)
        assertTrue("root" in review.conflicts)
        AnalysisArchive.import(review, identity(p), repo, setOf("root"), AnalysisDuplicatePolicy.ImportAsCopy)
        assertArrayEquals(original, File(root, "repo/${p.id}/root.trace").readBytes())
    }
    @Test fun journalRollsBackFailuresAndRecoversTerminationWithoutPruning() {
        val root = work(); val p = MasaoProject.blank(width = 20, height = 15); val storage = File(root, "repo"); val repo = TraceRepository(storage)
        repo.save(trace(p, "existing")); val before = File(storage, "${p.id}/existing.trace").readBytes()
        try { repo.commitImport(listOf(trace(p, "new1"), trace(p, "new2"))) { if (it == 1) throw IOException("disk full") }; fail() } catch (_: IOException) {}
        assertEquals(listOf("existing"), repo.list(p.id).sessions.map { it.id })
        try { repo.commitImport(listOf(trace(p, "new1"), trace(p, "new2"))) { if (it == 1) throw AssertionError("process death") }; fail() } catch (_: AssertionError) {}
        val recovered = TraceRepository(storage); assertEquals(listOf("existing"), recovered.list(p.id).sessions.map { it.id })
        assertArrayEquals(before, File(storage, "${p.id}/existing.trace").readBytes())
        assertTrue(File(storage, ".imports").listFiles().orEmpty().isEmpty())
    }
    @Test fun budgetsRejectBatchAndPreviewWithoutDeletingExistingFiles() {
        val root = work(); val p = MasaoProject.blank(width = 20, height = 15); val storage = File(root, "repo"); val repo = TraceRepository(storage)
        repeat(10) { repo.save(trace(p, "old$it")) }
        rejected { repo.commitImport(listOf(trace(p, "new"))) }; assertEquals(10, repo.list(p.id).sessions.size)
        val b = bundle(root, p, listOf(trace(p, "new"))); assertFalse(preview(root, b, p, repo).budget(setOf("new"), AnalysisDuplicatePolicy.ImportAsCopy).allowed)
        val second = p.copy(id = "second"); val dir = File(storage, "second").apply { mkdir() }
        RandomAccessFile(File(dir, "large.trace"), "rw").use { it.setLength(TraceLimits.GLOBAL_BYTES) }
        rejected { repo.commitImport(listOf(trace(second, "new"))) }; assertTrue(File(dir, "large.trace").exists())
    }
    private fun rewrite(source: File, target: File, edit: (String, ByteArray) -> Pair<String, ByteArray>?): File {
        ZipOutputStream(target.outputStream()).use { out -> ZipFile(source).use { zip -> zip.entries().toList().forEach { entry ->
            edit(entry.name, zip.getInputStream(entry).use { it.readBytes() })?.let { (name, data) -> out.putNextEntry(ZipEntry(name)); out.write(data); out.closeEntry() }
        } } }; return target
    }
    @Test fun rejectsChecksumFutureVersionUnknownPathsDuplicatesSymlinksAndOversize() {
        val root = work(); val p = MasaoProject.blank(width = 20, height = 15)
        val good = AnalysisArchive.write(identity(p), listOf(trace(p)), File(root, "good.masao-analysis"))
        fun read(file: File) { AnalysisArchive.read(file, File(root, "check-${System.nanoTime()}").apply { mkdir() }) }
        val badHash = rewrite(good, File(root, "hash.zip")) { name, data -> name to if (name == "manifest.json") data.toString(Charsets.UTF_8).replace("\"sha256\":\"", "\"sha256\":\"0").toByteArray() else data }
        rejected { read(badHash) }
        val future = rewrite(good, File(root, "future.zip")) { name, data -> name to if (name == "manifest.json") data.toString(Charsets.UTF_8).replace("\"archiveVersion\":1", "\"archiveVersion\":99").toByteArray() else data }; rejected { read(future) }
        listOf("../root.mtr", "/absolute.mtr", "traces/unknown.txt").forEachIndexed { i, path -> rejected { read(rewrite(good, File(root, "path$i.zip")) { name, data -> (if (name.startsWith("traces/")) path else name) to data }) } }
        val duplicate = rewrite(good, File(root, "duplicate.zip")) { name, data -> (if (name.startsWith("traces/")) "manifest.jsom" else name) to data }
        val duplicateBytes = duplicate.readBytes(); val needle = "manifest.jsom".toByteArray(); val replacement = "manifest.json".toByteArray()
        for (i in 0..duplicateBytes.size - needle.size) if (needle.indices.all { duplicateBytes[i + it] == needle[it] }) replacement.copyInto(duplicateBytes, i)
        duplicate.writeBytes(duplicateBytes); rejected { read(duplicate) }
        val symlink = File(root, "symlink.zip"); good.copyTo(symlink); val bytes = symlink.readBytes()
        val central = (0..bytes.size - 46).first { bytes[it] == 0x50.toByte() && bytes[it+1] == 0x4b.toByte() && bytes[it+2] == 1.toByte() && bytes[it+3] == 2.toByte() }
        bytes[central + 41] = 0xa1.toByte(); symlink.writeBytes(bytes); rejected { read(symlink) }
        val huge = File(root, "huge.zip"); RandomAccessFile(huge, "rw").use { it.setLength(AnalysisArchive.COMPRESSED_BYTES + 1) }; rejected { read(huge) }
        val crc = File(root, "crc.mtr"); TraceCodec.write(trace(p), crc); val raw = crc.readBytes(); raw[raw.lastIndex] = (raw.last().toInt() xor 1).toByte(); crc.writeBytes(raw); rejected { TraceCodec.read(crc) }
    }
    @Test fun cyclesAndExtremeCoordinatesAreRejectedAndSourceFilesAreNotConverted() {
        val root = work(); val p = MasaoProject.blank(width = 20, height = 15)
        rejected { bundle(root, p, listOf(trace(p, "a", cf = "b"), trace(p, "b", cf = "a"))) }
        val s = trace(p); s.samples.xs[0] = Float.MAX_VALUE; rejected { bundle(root, p, listOf(s)) }
        val old = trace(p, full = false); val file = File(root, "old.trace"); TraceCodec.write(old, file); val before = file.readBytes()
        val b = bundle(root, p, listOf(TraceCodec.read(file))); assertEquals(1, b.sessions.single().telemetryVersion)
        assertArrayEquals(before, file.readBytes())
    }
    @Test fun staleSameSizeTraceAndHistoricalExactPrefixCannotBeSilentlyReused() {
        val root = work(); val p = MasaoProject.blank(width = 20, height = 15); val repo = TraceRepository(File(root, "repo"))
        repo.save(trace(p)); val b = bundle(root, p, listOf(trace(p))); val review = preview(root, b, p, repo)
        assertEquals(1, review.identical.size)
        repo.save(trace(p).copy(runtimeIdentity = GeometryRevision.hashText("changed")))
        rejected { AnalysisArchive.import(review, identity(p), repo, setOf("root")) }
        val old = trace(p); val child = trace(p, "child", ReplayParent("root", 0, 0)).copy(runtimeIdentity = GeometryRevision.hashText("current"))
        rejected { ReplayLineage.resolve(child, listOf(old, child)) }
    }
    @Test fun lineageSurvivesOldSnapshotAndArchiveCopyAndPublicOutputStaysPure() {
        val p = MasaoProject.blank(width = 20, height = 15); val w = Workspace(p)
        val saved = SnapshotCodec.encode(w); val legacy = JsonObject(ImportJson.objectValue(saved) - "lineageId").toString()
        val restored = SnapshotCodec.decode(legacy); assertEquals(p.id, restored.project.lineageId)
        val copied = restored.copy(project = restored.project.copy(id = "new-device"))
        assertEquals(p.id, SnapshotCodec.decode(SnapshotCodec.encode(copied)).project.lineageId)
        val exported = RuntimeExport.json(copied.project); assertFalse(exported.contains("lineageId")); assertFalse(exported.contains("analysisOrigin"))
        assertEquals(RuntimeExport.json(p), exported)
        val root = File(System.getProperty("masao.projectRoot"))
        val assets = File(root, "app/src/main/assets/masao").listFiles()!!.associate { it.name to PublishSource.file(it.name, it) }
        val output = File(System.getProperty("masao.evidence"), "phase9-public-purity").apply { mkdirs() }
        val tool = WebPublish(assets, emptyMap()); val target = copied.project
        val json = RuntimeExport.json(target); val html = RuntimeExport.html(target)
        val before = tool.generate(tool.preview(target, generatedAt = 0), File(output, "before.zip"))
        val repository = TraceRepository(File(work(), "repository"))
        val b = bundle(work(), p, listOf(trace(p)))
        AnalysisArchive.import(preview(work(), b, target, repository), identity(target), repository, setOf("root"))
        assertEquals(json, RuntimeExport.json(target)); assertEquals(html, RuntimeExport.html(target))
        val after = tool.generate(tool.preview(target, generatedAt = 0), File(output, "after.zip"))
        assertEquals(before.sha256, after.sha256)
        File(System.getProperty("masao.evidence"), "phase9/public-purity.json").apply { parentFile.mkdirs() }.writeText(buildJsonObject {
            put("jsonUnchanged", true); put("htmlUnchanged", true); put("publishZipUnchanged", true)
            put("publishSha256", after.sha256); put("generatedAtFixed", 0); put("sessionsImported", repository.list(target.id).sessions.size)
        }.toString())
    }
    @Test fun cancellationDuringCommitRollsBackEveryNewTraceAndExportLeavesNoPendingFile() {
        val root = work(); val p = MasaoProject.blank(width = 20, height = 15); val repo = TraceRepository(File(root, "repo"))
        val old = trace(p, "existing"); repo.save(old)
        val original = File(root, "repo/${p.id}/existing.trace").readBytes()
        var cancelled = false
        try {
            repo.commitImport(listOf(trace(p, "a"), trace(p, "b")), check = { if(cancelled) throw java.util.concurrent.CancellationException() }, beforeMove = { cancelled = true })
            fail("cancelled transaction committed")
        } catch(_: java.util.concurrent.CancellationException) { }
        assertEquals(listOf("existing"), repo.list(p.id).sessions.map { it.id })
        assertArrayEquals(original, File(root, "repo/${p.id}/existing.trace").readBytes())
        var calls = 0; val file = File(root, "cancel.masao-analysis")
        try { AnalysisArchive.write(identity(p), listOf(trace(p)), file, check = { if(++calls > 3) throw java.util.concurrent.CancellationException() }); fail("cancelled export completed") }
        catch(_: java.util.concurrent.CancellationException) { }
        assertFalse(file.exists()); assertFalse(File(root, "${file.name}.pending").exists())
    }
}
