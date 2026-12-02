package jp.masaomaker.core

import org.junit.Test
import org.junit.Assert.*
import java.nio.file.Files
import java.io.File

class Phase4CoreTest {
    private fun base(mode: TraceLaunchMode = TraceLaunchMode.NormalPlay, id: String = "trace-1") = TraceSession(id, "project-1", 100, 200, null, mode, 0, null, intArrayOf(100, 100), intArrayOf(30, 30), 33)
    private fun sample(t: Long, x: Float, y: Float, ground: Int = 1, stage: Int = 0, run: Int = 1): TraceSample {
        val raw = RuntimeCoordinateMapper.rawTopLeft(TracePoint(x, y)); return TraceSample(t, stage, raw.x, raw.y, 100, 100, ground, run)
    }
    private fun death(t: Long = 1, stage: Int = 0, x: Float = 2.5f, y: Float = 28.5f): TraceEvent {
        val raw = RuntimeCoordinateMapper.rawTopLeft(TracePoint(x, y)); return TraceEvent(t, TraceEventType.Death, stage, raw.x, raw.y, 1, "condition 240")
    }
    @Test fun pixelPaddingAndCenterInverse() {
        assertEquals(TracePoint(.5f, .5f), RuntimeCoordinateMapper.center(32f, 320f))
        assertEquals(TracePoint(2.5f, 28.5f), RuntimeCoordinateMapper.center(96f, 1216f))
        val p = TracePoint(12.375f, -3.25f); assertEquals(p, RuntimeCoordinateMapper.center(RuntimeCoordinateMapper.rawTopLeft(p).x, RuntimeCoordinateMapper.rawTopLeft(p).y))
    }
    @Test fun outOfWorldDeathRetainsRawWhileHeatClamps() {
        val e = death(x = -2f, y = 40f); val s = base().copy(events = listOf(e)); val a = TraceAnalysis.derive(listOf(s)).stages.getValue(0)
        assertEquals(Cell(0, 29), a.deaths.single().cell); assertEquals(-2f, a.deaths.single().event.point.x)
        assertEquals(HeatCell(0, 29, 1), a.heatChunks.values.single().single())
    }
    @Test fun primitiveSnapshotsDoNotChangeWhenBuilderAppends() {
        val b = TraceBuilder(base()); b.add(sample(1, 1f, 2f)); val snap = b.snapshot(); b.add(sample(2, 2f, 2f))
        assertEquals(1, snap.samples.size); assertEquals(2, b.size); assertThrows(IllegalArgumentException::class.java) { b.add(sample(0, 0f, 0f)) }
    }
    @Test fun sampleAndDurationBudgetsStopRecording() {
        val b = TraceBuilder(base()); repeat(TraceLimits.SAMPLES) { assertTrue(b.add(sample(it.toLong(), 2f, 28f))) }
        assertFalse(b.add(sample(TraceLimits.SAMPLES.toLong(), 2f, 28f))); assertTrue(b.limited)
        val other = TraceBuilder(base()); assertFalse(other.add(sample(600001, 0f, 0f)))
    }
    @Test fun stageAndRunBreaksNeverDrawConnectingTeleport() {
        val b = TraceBuilder(base()); b.add(sample(1, 1f, 2f)); b.add(sample(2, 2f, 2f)); b.add(sample(3, 50f, 20f, run = 2)); b.add(sample(4, 51f, 20f, run = 2))
        b.add(sample(5, 5f, 6f, stage = 1)); b.add(sample(6, 6f, 6f, stage = 1))
        val a = TraceAnalysis.derive(listOf(b.snapshot())); assertEquals(2, a.stages.getValue(0).strokes.size); assertEquals(1, a.stages.getValue(1).strokes.size)
        assertTrue(a.stages.getValue(0).strokes.all { it.right - it.left <= 1f })
    }
    @Test fun heatFiltersNormalAndPfhAndSelection() {
        val n = base().copy(events = listOf(death(), death(2)))
        val p = base(TraceLaunchMode.PlayFromHere, "trace-2").copy(events = listOf(death()))
        assertEquals(3, TraceAnalysis.derive(listOf(n,p)).stages.getValue(0).maximumDeaths)
        assertEquals(2, TraceAnalysis.derive(listOf(n,p), TraceFilter.Normal).stages.getValue(0).maximumDeaths)
        assertEquals(1, TraceAnalysis.derive(listOf(n,p), selected = setOf(p.id)).stages.getValue(0).maximumDeaths)
    }
    @Test fun recordedJumpStatisticsUseActualPoints() {
        val b = TraceBuilder(base()); listOf(sample(0, 2f, 28f), sample(33, 3f, 26f, 0), sample(66, 4f, 24f, 0), sample(99, 5f, 26f, 0), sample(132, 6f, 28f)).forEach { b.add(it) }
        val j = TraceAnalysis.jumps(b.snapshot()).single()
        assertEquals(132L, j.durationMs); assertEquals(4f, j.distance); assertEquals(4f, j.maximumHeight); assertEquals(0f, j.verticalDifference); assertTrue(j.complete); assertTrue(j.detection.startsWith("INFERRED"))
    }
    @Test fun fallingDoesNotBecomeJumpAndUnknownEndsPartial() {
        val b = TraceBuilder(base()); b.add(sample(0, 2f, 20f)); b.add(sample(33, 3f, 21f, 0)); b.add(sample(66, 4f, 22f)); assertTrue(TraceAnalysis.jumps(b.snapshot()).isEmpty())
        val j = TraceBuilder(base()); j.add(sample(0, 1f, 20f)); j.add(sample(33, 2f, 18f, 0)); j.add(sample(66, 3f, 17f, -1))
        assertFalse(TraceAnalysis.jumps(j.snapshot()).single().complete)
    }
    @Test fun eventCoordinatesAndMetadataSurviveBinaryRoundTrip() {
        val dir = Files.createTempDirectory("trace-test").toFile(); val f = File(dir, "one.trace")
        val b = TraceBuilder(base(TraceLaunchMode.PlayFromHere)); b.add(sample(33, 2.125f, 28.25f)); b.event(death()); val s = b.snapshot(TraceEnd.Stopped, 400)
        TraceCodec.write(s, f); val read = TraceCodec.read(f)
        assertEquals(s.id, read.id); assertEquals(s.events, read.events); assertArrayEquals(s.samples.xs, read.samples.xs, 0f); assertEquals(s.launchMode, read.launchMode); assertEquals(s.sourceModifiedAt, read.sourceModifiedAt)
    }
    @Test fun checksumAndTruncatedFilesAreIsolatedFromProject() {
        val root = Files.createTempDirectory("trace-corrupt").toFile(); val repo = TraceRepository(File(root, "analysis")); val p = MasaoProject.blank(); val projects = ProjectRepository(File(root, "projects")); projects.save(Workspace(p))
        val s = base().copy(projectId = p.id); repo.save(s)
        val f = File(root, "analysis/${p.id}/${s.id}.trace"); val bytes = f.readBytes(); bytes[20] = (bytes[20].toInt() xor 1).toByte(); f.writeBytes(bytes)
        assertTrue(repo.list(p.id).sessions.isEmpty()); assertEquals(1, repo.list(p.id).errors.size); assertEquals(p, projects.load(p.id).workspace.project)
        f.writeBytes(byteArrayOf(1,2,3)); assertEquals(1, repo.list(p.id).errors.size)
    }
    @Test fun checkpointRecoveryAndFinalPreference() {
        val root = Files.createTempDirectory("trace-partial").toFile(); val repo = TraceRepository(root); val s = base()
        repo.checkpoint(s); assertEquals(TraceEnd.Interrupted, repo.list(s.projectId).sessions.single().end)
        repo.save(s.copy(end = TraceEnd.Stopped)); assertEquals(TraceEnd.Stopped, repo.list(s.projectId).sessions.single().end); assertFalse(File(root, "${s.projectId}/${s.id}.partial").exists())
    }
    @Test fun oldestRetentionDeleteAndIndependentProject() {
        val repo = TraceRepository(Files.createTempDirectory("trace-retain").toFile())
        repeat(12) { repo.save(base(id = "trace-$it").copy(startedAt = it.toLong())) }
        assertEquals(10, repo.list("project-1").sessions.size); assertFalse(repo.list("project-1").sessions.any { it.id == "trace-0" })
        repo.save(base().copy(projectId = "project-2")); repo.deleteProject("project-1"); assertTrue(repo.list("project-1").sessions.isEmpty()); assertEquals(1, repo.list("project-2").sessions.size)
    }
    @Test fun staleTemporaryAndUnsafeIdsCannotEscapeAnalysis() {
        val root = Files.createTempDirectory("trace-temp").toFile(); File(root, "project-1").mkdir(); val temp = File(root, "project-1/trace-1.tmp").apply { writeText("partial") }
        val repo = TraceRepository(root); assertFalse(temp.exists()); assertThrows(IllegalArgumentException::class.java) { repo.list("../escape") }
    }
    @Test fun analysisDoesNotChangePublicOrPrivateProjectFormats() {
        val p = MasaoProject.blank(); val w = Workspace(p); val json = RuntimeExport.json(p); val html = RuntimeExport.html(p); val snapshot = SnapshotCodec.encode(w)
        val repo = TraceRepository(Files.createTempDirectory("trace-pure").toFile()); repo.save(base().copy(projectId = p.id))
        assertEquals(json, RuntimeExport.json(p)); assertEquals(html, RuntimeExport.html(p)); assertEquals(snapshot, SnapshotCodec.encode(w)); assertFalse(json.contains("telemetry")); assertTrue(repo.list(p.copy(id = "duplicate").id).sessions.isEmpty())
        val archive=java.io.ByteArrayOutputStream();ProjectArchive.write(w,emptyMap(),archive)
        val names=mutableSetOf<String>();java.util.zip.ZipInputStream(archive.toByteArray().inputStream()).use{zip->while(true){val entry=zip.nextEntry?:break;names+=entry.name;zip.closeEntry()}}
        assertEquals(setOf("manifest.json","project.json"),names)
        val staging=Files.createTempDirectory("trace-pure-archive").toFile()
        assertEquals(w,ProjectArchive.read(archive.toByteArray().inputStream(),staging).workspace)
    }
    @Test fun wrapperOnlyObserverIsOffByDefaultAndDoesNotPatchOriginal() {
        val p = MasaoProject.blank(); val data = RuntimeDocument.data(p, 0)
        assertFalse(RuntimeDocument.html(data).contains("window.RuntimeTelemetry="))
        val html = RuntimeDocument.html(data, true, 50); assertTrue(html.contains("interval:50")); assertTrue(html.contains("RuntimeTelemetry.sample(ap,mode)")); assertFalse(html.contains("setMyMiss")); assertFalse(html.contains("prototype"))
        assertFalse(RuntimeExport.html(p).contains("RuntimeTelemetry"))
    }
    @Test fun spatialDisplayBucketsBoundHardwarePathsAndKeepSourceUntouched() {
        val b=TraceBuilder(base());repeat(1000){b.add(sample(it.toLong(),it.toFloat(),10f))}
        val s=b.snapshot();val original=s.samples.xs.copyOf();val a=TraceAnalysis.derive(listOf(s))
        assertTrue(a.stages.getValue(0).strokes.all{it.right-it.left<=48f&&it.bottom-it.top<=48f})
        assertTrue(a.stages.getValue(0).strokes.size>20);assertArrayEquals(original,s.samples.xs,0f)
        assertTrue(s.samples.xs.all{it.isFinite()})
    }
    @Test fun eventBudgetReservesCloseReason() {
        val b=TraceBuilder(base());repeat(TraceLimits.EVENTS-2){assertTrue(b.event(death(it.toLong())))}
        assertFalse(b.event(death(5000)));assertTrue(b.limited)
        assertTrue(b.event(TraceEvent(5001,TraceEventType.PlayStop,0,32f,320f)))
        assertTrue(b.snapshot(TraceEnd.Limit).events.last().type==TraceEventType.PlayStop)
    }
}
