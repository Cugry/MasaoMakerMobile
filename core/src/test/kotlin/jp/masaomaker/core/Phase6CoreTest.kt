package jp.masaomaker.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.jsonObject

class Phase6CoreTest {
    @Test fun revisionRegionBoundsCoverChangedCellWithoutClaimingIndividualCellDiff() {
        val project = MasaoProject.blank(width = 11, height = 7)
        val cell = Cell(7, 4)
        val edited = project.replaceLayer(0, 0, project.stages[0].layers[0].patch(mapOf(cell to TileCode.Number(97))))
        val original = GeometryRevision.capture(project)[0]; val current = GeometryRevision.capture(edited)[0]
        val diff = GeometryRevision.difference(original, current)
        assertEquals(1, diff.changedRegions); assertEquals(1, diff.changedBounds.size)
        val region = diff.changedBounds.single()
        assertTrue(cell.x in region.left until region.right && cell.y in region.top until region.bottom)
        assertTrue(region.width * region.height > 1)
        assertTrue(GeometryRevision.difference(original, GeometryRevision.capture(MasaoProject.blank(width = 12, height = 7))[0]).changedBounds.isEmpty())
    }
    @Test fun streamedLibraryIndexPreservesEscapedMetadataAndEveryThumbnailPixel() {
        val entries = (0 until 75).map { i -> ProjectSummary("index-$i", "日本語\"\\\n$i", 100L+i,
            1000, 200, 1, 2, Overview(200, 80, List(16000) { if (it % 3 == 0) -16777216 else it }), 20L+i, 9000L+i) }
        val text = ProjectIndexCodec.encode(entries)
        assertEquals(entries, ProjectIndexCodec.decode(text))
        val renamed = entries.mapIndexed { i, p -> if (i == 0) p.copy(title = "変更", fileTime = 999) else p }
        assertEquals(renamed, ProjectIndexCodec.decode(ProjectIndexCodec.encode(renamed)))
    }
    private fun base(id: String = "root") = TraceSession(id, "project", 1, 1, null, TraceLaunchMode.NormalPlay, 0, null,
        intArrayOf(80), intArrayOf(30), 33, telemetryVersion = 2, inputs = InputTimeline())
    private fun sample(frame: Int, t: Long = frame * 40L) = TraceSample(t, 0, 80f + frame, 1100f, 100, 100, 1, 1, frame, 100, 3, 0, 0)
    private fun recorded(): TraceSession = TraceBuilder(base()).apply {
        repeat(10) { add(sample(it)) }; input(0, 0, 39, InputAction.Press, InputSource.Touch)
        input(200, 5, 39, InputAction.Release, InputSource.Touch)
    }.snapshot(TraceEnd.Stopped, 2)
    @Test fun sameTimeTransitionsKeepSequenceAndDuplicateKeyStateIsCompressed() {
        val b = InputTimelineBuilder()
        b.add(0, 0, 39, InputAction.Press, InputSource.Touch); b.add(0, 0, 32, InputAction.Press, InputSource.Keyboard)
        b.add(0, 0, 39, InputAction.Press, InputSource.Keyboard); b.add(1, 0, 32, InputAction.Release, InputSource.Synthetic)
        assertEquals(listOf(39, 32, 32), b.snapshot().events.map { it.keyCode }); assertEquals(listOf(0, 1, 2), b.snapshot().events.map { it.sequence })
        assertEquals(setOf(39, 32), b.snapshot().heldAt(0)); assertEquals(setOf(39), b.snapshot().heldAt(1))
    }
    @Test fun inputOrderingAndBudgetsAreValidated() {
        val b = InputTimelineBuilder(); repeat(TraceLimits.INPUTS) { b.add(it.toLong(), it, 39, if (it % 2 == 0) InputAction.Press else InputAction.Release, InputSource.Synthetic) }
        assertFalse(b.add(TraceLimits.INPUTS.toLong(), TraceLimits.INPUTS, 39, InputAction.Press, InputSource.Touch)); assertFalse(b.snapshot().complete)
        assertThrows(IllegalArgumentException::class.java) { InputTimeline(listOf(InputEvent(0, RuntimeControl.Right, InputAction.Release, InputSource.Touch, 0, 0, 39))) }
    }
    @Test fun deltaCodecAndObservedStateRoundTripAndCorruptionIsRejected() {
        val dir = Files.createTempDirectory("phase6-codec").toFile()
        try {
            val file = File(dir, "r.trace"); val original = recorded(); TraceCodec.write(original, file); val loaded = TraceCodec.read(file)
            assertEquals(original.inputs!!.events, loaded.inputs!!.events); assertEquals(original.samples[7], loaded.samples[7]); assertEquals(ReplayCapability.FullInput, loaded.replayCapability)
            val bytes = file.readBytes(); bytes[bytes.lastIndex - 9] = (bytes[bytes.lastIndex - 9].toInt() xor 1).toByte(); file.writeBytes(bytes)
            assertThrows(Exception::class.java) { TraceCodec.read(file) }
        } finally { dir.deleteRecursively() }
    }
    @Test fun legacyMtr1IsPositionOnlyAndIncompleteInputNeverBecomesFullReplay() {
        val dir = Files.createTempDirectory("phase6-old").toFile()
        try {
            val old = base().copy(telemetryVersion = 1, inputs = null); val file = File(dir, "old.trace")
            TraceCodec.write(old, file); assertEquals(ReplayCapability.PositionOnly, TraceCodec.read(file).replayCapability)
            assertEquals(ReplayCapability.Unsupported, recorded().copy(end = TraceEnd.Interrupted).replayCapability)
            assertEquals(ReplayCapability.Unsupported, recorded().copy(inputs = InputTimeline(complete = false)).replayCapability)
        } finally { dir.deleteRecursively() }
    }
    @Test fun seekUsesObservedFrameBeforeRequestedTimeAndNeverInventsPosition() {
        val s = recorded(); val target = ReplayTarget.select(s, 225)
        assertEquals(200, target.timestamp); assertEquals(5, target.frame); assertEquals(5, target.sampleIndex)
        assertThrows(IllegalArgumentException::class.java) { ReplayTarget.select(s, 400) }
    }
    @Test fun fidelityChecksPositionGroundLifeTimeAbilitiesAndDeath() {
        val e = sample(5)
        assertEquals(FidelityResult.Exact, ReplayComparison.compare(e, e).result)
        assertEquals(FidelityResult.Close, ReplayComparison.compare(e, e.copy(rawX = e.rawX + 8)).result)
        assertEquals(FidelityResult.Diverged, ReplayComparison.compare(e, e.copy(rawX = e.rawX + 8.1f)).result)
        listOf(e.copy(stage = 1), e.copy(mode = 200), e.copy(condition = 200), e.copy(ground = 0), e.copy(runtimeTime = 99), e.copy(lives = 2), e.copy(abilities = 1), e.copy(deathCount = 1)).forEach {
            assertEquals(FidelityResult.Diverged, ReplayComparison.compare(e, it).result)
        }
        assertEquals(FidelityResult.Unknown, ReplayComparison.compare(e.copy(frame = -1), e).result)
    }
    @Test fun divergenceRetainsExpectedActualAndLastInputDiagnostics() {
        val e = sample(5); val input = recorded().inputs!!.events.first(); val result = ReplayComparison.compare(e, e.copy(condition = 240), input)
        assertEquals(e, result.expected); assertEquals(240, result.actual.condition); assertEquals(input, result.lastInput); assertEquals(listOf("condition"), result.reasons)
    }
    @Test fun parentReplayResolvesPrefixReleasesHeldKeysAndRejectsMissingOrCyclicAncestors() {
        val root = recorded()
        val child = TraceBuilder(base("child").copy(replayParent = ReplayParent(root.id, 120, 3))).apply {
            add(sample(0, 0).copy(rawX = root.samples[3].rawX)); add(sample(1, 40).copy(rawX = 84f))
            input(1, 0, 37, InputAction.Press, InputSource.Keyboard); input(39, 0, 37, InputAction.Release, InputSource.Keyboard)
        }.snapshot(TraceEnd.Stopped, 3)
        val resolved = ReplayLineage.resolve(child, listOf(root, child))
        assertEquals(120, resolved.originMs); assertEquals(listOf(39, 39, 37, 37), resolved.session.inputs!!.events.map { it.keyCode })
        assertEquals(InputAction.Release, resolved.session.inputs.events[1].action)
        assertEquals(4, resolved.session.samples.frames.last()); assertEquals(160, resolved.session.samples.times.last())
        assertThrows(IllegalStateException::class.java) { ReplayLineage.resolve(child, listOf(child)) }
        assertThrows(IllegalArgumentException::class.java) { ReplayLineage.resolve(child, listOf(root.copy(replayParent = ReplayParent("child", 0, 0)), child)) }
        assertThrows(IllegalArgumentException::class.java) { root.copy(replayParent = ReplayParent(root.id, 0, 0)) }
    }
    @Test fun productionControlWrapperHasNoCollectorWhenOffAndDoesNotPatchRuntime() {
        val p = MasaoProject.blank(); val off = RuntimeDocument.html(RuntimeDocument.data(p, 0))
        assertFalse(off.contains("RuntimeTelemetry")); assertFalse(off.contains("prototype")); assertTrue(off.contains("RuntimeInput.dispatch"))
        val on = RuntimeDocument.html(RuntimeDocument.data(p, 0), true)
        assertTrue(on.contains("columns:13")); assertTrue(on.contains("performance.now()-RuntimeTelemetry.born"))
    }
    @Test fun profilesKeepResearchUnknownAndWaterSeparateFromNormalGround() {
        val p = MasaoProject.blank(width = 80, height = 30).let { project -> project.replaceLayer(0, 0,
            MapLayer(LayerKind.MAIN, List(30) { y -> List(80) { if (y == 29) TileCode.Number(97) else EMPTY } })) }
        val point = TracePoint(40.5f, 28.5f); val context = PhysicsContext.from(p)
        assertEquals(PhysicsProfileId.StandardGround, PhysicsProfiles.select(p.stages[0], context, point).id)
        assertEquals(PhysicsProfileId.Water, PhysicsProfiles.select(p.stages[0], context, point, 64).id)
        assertEquals(PhysicsProfileId.SpecialPlayer, PhysicsProfiles.select(p.stages[0], context, point, 1).id)
        PhysicsProfileId.entries.filter { it != PhysicsProfileId.StandardGround }.forEach {
            val result = PhysicsProfiles.predict(it, p.stages[0], context, JumpRequest(point)); assertFalse(result.complete)
            assertEquals(EvidenceKind.UNKNOWN, result.evidence); assertEquals(it, result.profile)
        }
    }
    @Test fun onlyCompleteInputWithJumpAndKnownAbilitiesIsFitCandidate() {
        val raw0 = RuntimeCoordinateMapper.rawTopLeft(TracePoint(40.5f,28.5f)); val raw1 = RuntimeCoordinateMapper.rawTopLeft(TracePoint(40.5f,28f))
        val b = TraceBuilder(base()); b.add(sample(0,0).copy(rawX=raw0.x,rawY=raw0.y))
        b.add(sample(1,40).copy(rawX=raw1.x,rawY=raw1.y,ground=0)); b.add(sample(2,80).copy(rawX=raw0.x,rawY=raw0.y))
        b.input(0,0,32,InputAction.Press,InputSource.Touch); b.input(40,1,32,InputAction.Release,InputSource.Touch)
        val trace=b.snapshot(TraceEnd.Stopped,2);val jump=TraceAnalysis.jumps(trace).single()
        val evidence=InputAwarePhysics.evidence(trace,jump);assertTrue(evidence.fitEligible);assertEquals(40L,evidence.holdMs)
        assertFalse(InputAwarePhysics.evidence(trace.copy(inputs=null),jump).fitEligible)
    }
    @Test fun edgeValidationCacheIsBoundedAndGeometryContextProfileChangesMiss() {
        val context=PhysicsContext.from(MasaoProject.blank());val cache=RuntimeEdgeCache(2)
        val edge=ReachabilityEdge("a","b",1,JumpInput.FromRest,.5f,LandingMargin.Tight,PhysicsConfidence.Medium,TracePoint(2.5f,28.5f),TracePoint(5.5f,28.5f))
        val key=cache.key("project","a".repeat(64),context,0,edge)
        cache.put(RuntimeEdgeEvidence(key,EdgeEvidence.Validated,"trace",edge.landing,"input"));assertNotNull(cache.get(key))
        assertNull(cache.get(key.copy(geometry="b".repeat(64))));assertNull(cache.get(key.copy(profileVersion="other")))
        assertNull(cache.get(key.copy(context="c".repeat(64))));repeat(3){cache.put(RuntimeEdgeEvidence(key.copy(source="a$it"),EdgeEvidence.Rejected,"trace",edge.landing,"input"))}
        assertEquals(2,cache.size());assertNull(cache.get(key));cache.clear();assertEquals(0,cache.size())
    }
    @Test fun cachedSnapshotStringPreservesLargeMapsAndCameraOnlySavesAndPurity() {
        val p=MasaoProject.blank(width=1000,height=200);val original=Workspace(p,EditorSession())
        val first=SnapshotCodec.encode(original);val moved=original.copy(session=original.session.copy(camera=Camera(40f,60f,.5f)))
        val second=SnapshotCodec.encode(moved);assertEquals(p,SnapshotCodec.decode(second).project);assertEquals(moved,SnapshotCodec.decode(second))
        val a=MasaoAdapter.json.parseToJsonElement(first);val b=MasaoAdapter.json.parseToJsonElement(second)
        assertEquals(a.jsonObject["runtime"],b.jsonObject["runtime"])
        val public=RuntimeExport.json(p)+RuntimeExport.html(p)+second
        listOf("InputEvent","ReplayController","ReplayFidelity","PhysicsProfile","RuntimeEdgeCache").forEach { assertFalse(public.contains(it)) }
    }
}
