package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import java.nio.file.Files

class Phase5CoreTest {
    private fun flat(width: Int = 80, height: Int = 30): MasaoProject = MasaoProject.blank(width = width, height = height).let { p ->
        p.replaceLayer(0, 0, MapLayer(LayerKind.MAIN, List(height) { y -> List(width) { x -> when {
            y == height - 1 -> TileCode.Number(97); x == 30 && y == height - 2 -> TileCode.Number(65); else -> EMPTY
        } } }))
    }
    private fun trace(p: MasaoProject, mode: TraceLaunchMode = TraceLaunchMode.NormalPlay, legacy: Boolean = false): TraceBuilder = TraceBuilder(
        TraceSession(projectId = p.id, sourceModifiedAt = p.modifiedAt, startedAt = 1000, endedAt = null, launchMode = mode, stage = 0,
            start = null, widths = intArrayOf(p.stages[0].width), heights = intArrayOf(p.stages[0].height), intervalMs = 33,
            revisions = if (legacy) emptyList() else GeometryRevision.capture(p), physicsContext = if (legacy) null else PhysicsContext.from(p)))
    private fun sample(b: TraceBuilder, t: Long, x: Float, y: Float, ground: Int, run: Int = 0) {
        val p = RuntimeCoordinateMapper.rawTopLeft(TracePoint(x, y)); b.add(TraceSample(t, 0, p.x, p.y, 100, 100, ground, run))
    }
    @Test fun geometryIgnoresTimestampAndTitleButRestoresThroughUndo() {
        val p = flat(); val before = GeometryRevision.capture(p); val session = trace(p).snapshot()
        assertEquals(before, GeometryRevision.capture(p.copy(title = "別名", modifiedAt = p.modifiedAt + 100)))
        val command = EditCommand.Tiles(0, 0, listOf(CellChange(Cell(3, 28), EMPTY, TileCode.Number(97))))
        val w = Workspace(p, EditorSession()).execute(command)
        assertEquals(RevisionStatus.Historical, GeometryRevision.status(session, GeometryRevision.capture(w.project)))
        assertEquals(RevisionStatus.Current, GeometryRevision.status(session, GeometryRevision.capture(w.undo().project)))
        assertEquals(RevisionStatus.Historical, GeometryRevision.status(session, GeometryRevision.capture(w.undo().redo().project)))
        val diff = GeometryRevision.difference(before[0], GeometryRevision.capture(w.project)[0])
        assertEquals(1, diff.occupiedDelta); assertEquals(1, diff.solidDelta); assertEquals(1, diff.changedRegions)
    }
    @Test fun fingerprintIncludesCustomBackgroundParamsAndJssWithCanonicalKeyOrder() {
        val p = flat(); val h = GeometryRevision.capture(p)[0].hash
        assertEquals(h, GeometryRevision.capture(p.copy(parameters = p.parameters + ("j_tokugi" to "1")))[0].hash)
        assertEquals(h, GeometryRevision.capture(p.copy(parameters = p.parameters + ("se_switch" to "1") + ("filename_pattern" to "other.gif")))[0].hash)
        assertNotEquals(h, GeometryRevision.capture(p.copy(parameters = p.parameters + ("j_tokugi" to "2")))[0].hash)
        assertNotEquals(h, GeometryRevision.capture(p.copy(parameters = p.parameters + ("unknown-physics" to "7")))[0].hash)
        val a = JsonObject(mapOf("userJS" to JsonPrimitive("x"), "extensions" to JsonArray(emptyList())))
        val b = JsonObject(a.entries.reversed().associate { it.key to it.value })
        assertEquals(GeometryRevision.capture(p.copy(runtimeExtra = a)), GeometryRevision.capture(p.copy(runtimeExtra = b)))
        assertNotEquals(h, GeometryRevision.capture(p.copy(runtimeExtra = a))[0].hash)
        val bg = MapLayer(LayerKind.MAPCHIP, p.stages[0].layers[0].rows.map { row -> row.map { EMPTY } })
        val withBg = p.copy(stages = listOf(p.stages[0].copy(layers = p.stages[0].layers + bg)))
        assertNotEquals(GeometryRevision.capture(withBg)[0].hash, GeometryRevision.capture(withBg.replaceLayer(0, 1, bg.patch(mapOf(Cell(1, 1) to TileCode.Number(3)))))[0].hash)
    }
    @Test fun legacyTraceIsUnknownAndNewMetadataRoundTripsWithoutFormatChange() {
        val p = flat(); val dir = Files.createTempDirectory("phase5-codec").toFile()
        try {
            for (legacy in listOf(false, true)) {
                val session = trace(p, legacy = legacy).snapshot(TraceEnd.Stopped, 1100)
                val file = File(dir, "$legacy.trace"); TraceCodec.write(session, file); val loaded = TraceCodec.read(file)
                assertEquals(session.revisions, loaded.revisions); assertEquals(session.physicsContext, loaded.physicsContext)
                assertEquals(if (legacy) RevisionStatus.Unknown else RevisionStatus.Current, GeometryRevision.status(loaded, GeometryRevision.capture(p)))
                assertTrue(file.length() < 3000); assertEquals("MTR1", file.readBytes().take(4).map { it.toInt().toChar() }.joinToString(""))
            }
        } finally { dir.deleteRecursively() }
    }
    @Test fun physicsContextsSeparateAbilitiesTimingAndJss() {
        val p = flat(); val context = PhysicsContext.from(p)
        assertTrue(context.supported); assertEquals("1", context.parameters["j_add_tokugi"])
        assertFalse(PhysicsContext.from(p.copy(parameters = p.parameters + ("j_add_tokugi2" to "7"))).supported)
        assertFalse(PhysicsContext.from(p.copy(parameters = p.parameters + ("view_move_type" to "3"))).supported)
        assertFalse(PhysicsContext.from(p.copy(runtimeExtra = buildJsonObject { put("userJS", "function(){}") })).supported)
        assertNotEquals(context.hash, PhysicsContext.from(p.copy(parameters = p.parameters + ("game_speed" to "16"))).hash)
        assertEquals(context, PhysicsContext.from(p.copy(parameters = p.parameters + ("se_switch" to "1"))))
    }
    @Test fun datasetSeparatesObservedPositionsAndInferredBoundariesAndRejectsGaps() {
        val p = flat(); val b = trace(p)
        sample(b, 0, 30.5f, 28.5f, 1); sample(b, 33, 30.7f, 28f, 0); sample(b, 66, 31f, 27.5f, 0); sample(b, 200, 31.5f, 28.5f, 1)
        val s = b.snapshot(); val d = PhysicsLab.dataset(listOf(s), GeometryRevision.capture(p), p)
        assertEquals(1, d.eligible); assertEquals(EvidenceKind.OBSERVED, d.jumps[0].positionEvidence); assertEquals(EvidenceKind.INFERRED, d.jumps[0].boundaryEvidence)
        b.event(TraceEvent(60, TraceEventType.Gap, 0, 32f, 320f, 0, "stream changed"))
        assertEquals(0, PhysicsLab.dataset(listOf(b.snapshot()), GeometryRevision.capture(p), p).eligible)
        assertEquals(0, PhysicsLab.dataset(listOf(s), GeometryRevision.capture(p.copy(parameters = p.parameters + ("game_speed" to "16"))), p).eligible)
        val incomplete = trace(p); sample(incomplete, 0, 30.5f, 28.5f, 1); sample(incomplete, 33, 30.7f, 28f, 0)
        assertEquals(0, PhysicsLab.dataset(listOf(incomplete.snapshot()), GeometryRevision.capture(p), p).eligible)
    }
    @Test fun movingFloorAndUnknownGroundCannotBecomeCalibration() {
        val p = flat().let { it.replaceLayer(0, 0, it.stages[0].layers[0].patch(mapOf(Cell(31, 27) to TileCode.Number(75)))) }
        val b = trace(p); sample(b, 0, 30.5f, 28.5f, 1); sample(b, 33, 31f, 28f, 0); sample(b, 200, 31.5f, 28.5f, 1)
        assertEquals(0, PhysicsLab.dataset(listOf(b.snapshot()), GeometryRevision.capture(p), p).eligible)
        val unknown = trace(flat()); sample(unknown, 0, 30.5f, 28.5f, -1); sample(unknown, 33, 31f, 28f, 0)
        assertTrue(PhysicsLab.dataset(listOf(unknown.snapshot()), emptyList(), flat()).jumps.isEmpty())
    }
    @Test fun discreteModelReproducesKnownSourceHeightsAndSignedSymmetry() {
        val p = flat(); val stage = p.stages[0]; val context = PhysicsContext.from(p)
        val standing = StandardJumpModel.predict(stage, context, JumpRequest(TracePoint(30.5f, 28.5f), JumpInput.Standing))
        assertTrue(standing.complete); assertEquals(51 / 32f, standing.maximumHeight, .0001f)
        val right = StandardJumpModel.predict(stage, context, JumpRequest(TracePoint(30.5f, 28.5f)))
        val left = StandardJumpModel.predict(stage, context, JumpRequest(TracePoint(30.5f, 28.5f), direction = -1))
        assertTrue(right.complete); assertTrue(left.complete); assertEquals(146 / 32f, right.maximumHeight, .0001f)
        assertEquals(right.landing!!.x - 30.5f, 30.5f - left.landing!!.x, .0001f)
        assertEquals(EvidenceKind.PREDICTED, right.evidence)
    }
    @Test fun wallCeilingWaterAndSpecialPlayersNeverProduceFalseReachability() {
        val p = flat(); val request = JumpRequest(TracePoint(30.5f, 28.5f)); val context = PhysicsContext.from(p)
        for (values in listOf(mapOf(Cell(31, 27) to TileCode.Number(52)), (24..28).associate { Cell(32, it) to TileCode.Number(97) },
            (28..40).associate { Cell(it, 26) to TileCode.Number(97) })) {
            val stage = p.replaceLayer(0, 0, p.stages[0].layers[0].patch(values)).stages[0]
            assertFalse(StandardJumpModel.predict(stage, context, request).complete)
        }
        assertFalse(StandardJumpModel.predict(p.stages[0], PhysicsContext.from(p.copy(parameters = p.parameters + ("j_tokugi" to "7"))), request).complete)
    }
    @Test fun exposureSeparatesRunVisitsSessionsAndNormalPfhWithoutSuccessClaim() {
        val p = flat(); val normal = trace(p)
        sample(normal, 0, 3.5f, 10.5f, 1); sample(normal, 100, 3.5f, 10.5f, 1); sample(normal, 200, 18.5f, 10.5f, 1); sample(normal, 300, 3.5f, 10.5f, 1)
        sample(normal, 400, 3.5f, 10.5f, 1, 1)
        val raw = RuntimeCoordinateMapper.rawTopLeft(TracePoint(3.5f, 10.5f))
        normal.event(TraceEvent(410, TraceEventType.Death, 0, raw.x, raw.y, 1, "observed test"))
        val pfh = trace(p, TraceLaunchMode.PlayFromHere); sample(pfh, 0, 3.5f, 10.5f, 1)
        val areas = DifficultyAnalysis.derive(listOf(normal.snapshot(), pfh.snapshot()))
        val area = areas.first { it.mode == TraceLaunchMode.NormalPlay && it.x == 0 }
        assertEquals(2, area.estimatedAttempts); assertEquals(1, area.deaths); assertEquals(.5f, area.estimatedRatio!!, 0f)
        assertEquals(100L, area.dwellMs); assertTrue(area.retryCandidates > 0); assertFalse(area.sufficient)
        assertEquals(1, areas.first { it.mode == TraceLaunchMode.PlayFromHere }.estimatedAttempts)
    }
    @Test fun revisionComparisonKeepsSampleCountsAndMissingHistoricGeometryUnknown() {
        val p = flat(); val before = trace(p); sample(before, 0, 3.5f, 10.5f, 1); sample(before, 100, 3.5f, 10.5f, 1)
        val changed = p.copy(parameters = p.parameters + ("game_speed" to "16")); val after = trace(changed)
        sample(after, 0, 3.5f, 10.5f, 1); sample(after, 200, 3.5f, 10.5f, 1)
        val comparisons = DifficultyAnalysis.compare(listOf(before.snapshot(), after.snapshot()), GeometryRevision.capture(changed), 0)
        assertEquals(2, comparisons.size); assertEquals(setOf(100L, 200L), comparisons.map { it.recordedMs }.toSet())
        assertTrue(comparisons.any { it.status == RevisionStatus.Historical }); assertTrue(comparisons.all { it.graphSummary == null })
    }
    @Test fun platformExtractionBoundsManySurfacesAndWorkersCanCancel() {
        val p = MasaoProject.blank(width = 1000, height = 200)
        val stage = p.replaceLayer(0, 0, MapLayer(LayerKind.MAIN, List(200) { y -> List(1000) { x -> if (y % 2 == 1 && x % 2 == 1) TileCode.Number(97) else EMPTY } })).stages[0]
        val region = AnalysisRegion.around(stage, TracePoint(500f, 100f)); val (nodes, capped) = Reachability.extract(stage, 0, region)
        assertEquals(512, nodes.size); assertTrue(capped); assertEquals(128, region.right - region.left); assertEquals(80, region.bottom - region.top)
        var checks = 0
        try { GeometryRevision.capture(p) { if (++checks > 3) throw InterruptedException("cancel") }; fail("cancel ignored") } catch (_: InterruptedException) { }
    }
    @Test fun analysisNeverEntersPublicPrivateOrArchiveAndCacheIsBounded() {
        val p = flat(); val w = Workspace(p, EditorSession()); val public = RuntimeExport.json(p); val private = SnapshotCodec.encode(w)
        val rev = GeometryRevision.capture(p); val dataset = PhysicsLab.dataset(listOf(trace(p).snapshot()), rev, p)
        val result = PhysicsResult(rev[0].hash, PhysicsContext.from(p), dataset, null, null, emptyList(), 0)
        val cache = PhysicsCache(2); repeat(10) { cache.put(it.toString(), result) }; assertEquals(2, cache.size()); assertNull(cache.get("0"))
        assertEquals(public, RuntimeExport.json(p)); assertEquals(private, SnapshotCodec.encode(w))
        val restored = MasaoAdapter.import(public)
        assertFalse(RuntimeExport.json(restored).contains("fingerprint")); assertFalse(RuntimeExport.html(p).contains("Physics Lab"))
        val archive = ByteArrayOutputStream().also { ProjectArchive.write(w, emptyMap(), it) }.toByteArray()
        ZipInputStream(archive.inputStream()).use { zip ->
            val entries = mutableListOf<String>()
            while (true) {
                val entry = zip.nextEntry ?: break; entries += entry.name
                val data = zip.readBytes().toString(Charsets.UTF_8)
                assertFalse(data.contains("physicsContext")); assertFalse(data.contains("revisions")); assertFalse(data.contains("Physics Lab"))
            }
            assertEquals(listOf("manifest.json", "project.json"), entries)
        }
        cache.clear(); assertEquals(0, cache.size())
    }
    @Test fun graphDoesNotCrossFullHeightWallAndLimitsGraphWork() {
        val p = flat(); val wall = p.stages[0].layers[0].patch((0..28).associate { Cell(32, it) to TileCode.Number(97) })
        val graph = Reachability.build(p.replaceLayer(0, 0, wall).stages[0], 0, PhysicsContext.from(p), TracePoint(30.5f, 28.5f))
        assertNotNull(graph.source); assertEquals(1, graph.reachable.size)
        assertTrue(graph.edges.none { edge -> graph.platforms.first { it.id == edge.source }.right <= 32 && graph.platforms.first { it.id == edge.target }.left >= 33 })
        assertTrue(graph.probes <= Reachability.PROBE_LIMIT); assertTrue(graph.platforms.size <= Reachability.NODE_LIMIT)
        assertFalse(Reachability.NO_ROUTE.contains("到達不可能"))
    }
    @Test fun graphFindsRaisedSurfaceAndReportsMarginGeometry() {
        val p = flat(); val layer = p.stages[0].layers[0].patch((35..44).associate { Cell(it, 26) to TileCode.Number(97) })
        val graph = Reachability.build(p.replaceLayer(0, 0, layer).stages[0], 0, PhysicsContext.from(p), TracePoint(30.5f, 28.5f))
        val raised = graph.platforms.first { it.y == 26 }
        assertTrue(graph.edges.any { it.target == raised.id }); assertTrue(raised.id in graph.reachable)
        assertTrue(graph.edges.all { it.marginCells >= 0 && it.confidence == PhysicsConfidence.Medium })
    }
    @Test fun predictionErrorUsesCellUnitsAndQuantilesAreExplicit() {
        val request = JumpRequest(TracePoint(0f, 0f))
        val prediction = JumpPrediction(listOf(PredictionFrame(request.launch, 0), PredictionFrame(TracePoint(1f, -1f), 1), PredictionFrame(TracePoint(2f, 0f), 2)),
            TracePoint(2f, 0f), 1f, 140, PhysicsConfidence.Low, emptyList(), null, request)
        val measured = listOf(PredictionFrame(TracePoint(0f, 0f), 0), PredictionFrame(TracePoint(1f, -.5f), 1), PredictionFrame(TracePoint(2.25f, .5f), 2))
        val error = PredictionValidation.error(prediction, measured, 180)
        assertEquals(.25, error.landingXCells, 0.0); assertEquals(.5, error.landingYCells, 0.0); assertEquals(.5, error.heightCells, 0.0)
        assertEquals(40.0, error.durationMs, 0.0); assertEquals(10.0, PredictionValidation.percentile(listOf(0.0, 5.0, 10.0), .9), 0.0)
    }
}
