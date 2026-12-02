package jp.masaomaker

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.UUID

class Phase9ArchiveDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as MakerApplication
    private val device get() = UiDevice.getInstance(instrumentation)
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var model: EditorViewModel
    private lateinit var project: MasaoProject
    private val owned = mutableSetOf<String>()
    private var previousProject: String? = null
    private val output get() = File(app.filesDir, "phase9-test").apply { check(mkdirs() || isDirectory) }
    private fun ui(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun waitUntil(timeout: Long = 60_000, condition: () -> Boolean) {
        val end = android.os.SystemClock.uptimeMillis() + timeout
        while(!condition()) { check(android.os.SystemClock.uptimeMillis() < end) { "timeout: ${model.state.value.error} / ${model.state.value.runtime}" }; Thread.sleep(100) }
    }
    private fun click(text: String) { val item = device.wait(Until.findObject(By.text(text)), 20_000) ?: error("UI missing: $text"); item.click() }
    private fun await(condition: (AppState) -> Boolean) = waitUntil {
        val s = model.state.value; check(s.error == null) { s.error.orEmpty() }; condition(s)
    }
    @Before fun openFixture() {
        device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard")
        previousProject = app.getSharedPreferences("editor", 0).getString("lastProject", null)
        project = MasaoProject.blank("Phase 9 UI fixture", 100, 50)
        owned += project.id; ProjectRepository(File(app.filesDir, "projects")).save(Workspace(project))
        app.getSharedPreferences("editor", 0).edit().putString("lastProject", project.id).commit()
        scenario = ActivityScenario.launch(Intent(app, MainActivity::class.java))
        scenario.onActivity { model = ViewModelProvider(it)[EditorViewModel::class.java] }
        await { !it.loading && it.workspace?.project?.id == project.id && !it.analysis.deriving }
    }
    @After fun cleanup() {
        if(::scenario.isInitialized) scenario.close()
        runBlocking { app.storage {
            val repo = ProjectRepository(File(app.filesDir, "projects"))
            owned.forEach { id -> repo.delete(id); app.traceRepository.deleteProject(id); File(app.filesDir, "sprites").listFiles().orEmpty().filter { it.name.startsWith("$id-") }.forEach { it.delete() } }
        } }
        app.getSharedPreferences("editor", 0).edit().apply { if(previousProject == null) remove("lastProject") else putString("lastProject", previousProject) }.commit()
    }
    private fun seed(p: MasaoProject = project): TraceSession {
        val base = TraceSession(projectId = p.id, sourceModifiedAt = p.modifiedAt, startedAt = 1, endedAt = null,
            launchMode = TraceLaunchMode.NormalPlay, stage = 0, start = null, widths = intArrayOf(p.stages[0].width), heights = intArrayOf(p.stages[0].height),
            intervalMs = 33, runtimeInfo = "Synthetic UI fixture", revisions = GeometryRevision.capture(p))
        val b = TraceBuilder(base); b.add(TraceSample(0, 0, 96f, 448f, 101, 0, 1, 1)); b.add(TraceSample(33, 0, 96f, 448f, 101, 0, 1, 1))
        return b.snapshot(TraceEnd.Stopped, 34)
    }
    private fun archive(p: MasaoProject, traces: List<TraceSession>) = AnalysisArchive.write(AnalysisIdentity.capture(p, RuntimeGateway(app).assetIdentity(p)), traces, File(app.cacheDir, "ui-${UUID.randomUUID()}.masao-analysis"))
    private fun screenshot(name: String) { instrumentation.uiAutomation.takeScreenshot()?.let { bitmap -> File(output, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() } }

    @Test fun previewCancelRecreationAndRealSafSaveLeaveExistingTraceIntact() {
        val trace = seed(); app.traceRepository.save(trace)
        ui { model.openAnalysisArchive(project.id) }; await { it.analysisArchive.visible && !it.analysisArchive.working && it.analysisArchive.sessions.size == 1 }
        ui { model.generateAnalysisArchive() }; await { it.analysisArchive.generated != null }
        val generated = model.state.value.analysisArchive.generated!!; val before = app.traceRepository.usage(project.id)
        val shared = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", generated)
        assertEquals("content", shared.scheme)
        assertEquals(generated.inputStream().use(ProjectArchive::sha256), app.contentResolver.openInputStream(shared)!!.use(ProjectArchive::sha256))
        click("保存")
        val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 20_000) ?: error("SAF filename field missing")
        val name = "phase9-saf-${UUID.randomUUID()}.masao-analysis"; field.text = name
        val pickerPackage = device.currentPackageName!!
        val save = device.findObject(By.pkg(pickerPackage).res("android:id/button1")) ?: device.findObject(By.pkg(pickerPackage).text(java.util.regex.Pattern.compile("保存|SAVE|Save"))) ?: error("SAF save missing")
        save.click(); await { it.analysisArchive.notice == "解析Archiveを保存しました" }
        click("解析Archiveを読込")
        waitUntil(20_000) { device.currentPackageName?.contains("documentsui") == true }
        device.pressBack(); await { !it.analysisArchive.working }; assertNull(model.state.value.analysisArchive.preview)
        ui { model.previewAnalysisArchive(Uri.fromFile(generated)) }; await { it.analysisArchive.preview != null && !it.analysisArchive.working }
        assertEquals(AnalysisMatch.Exact, model.state.value.analysisArchive.preview!!.match)
        ui { model.updateAnalysisArchive { it.copy(policy = AnalysisDuplicatePolicy.ImportAsCopy) } }
        scenario.recreate(); scenario.onActivity { assertSame(model, ViewModelProvider(it)[EditorViewModel::class.java]) }
        assertEquals(AnalysisDuplicatePolicy.ImportAsCopy, model.state.value.analysisArchive.policy)
        assertNotNull(model.state.value.analysisArchive.preview); screenshot("archive-preview-recreated.png")
        ui { model.dismissAnalysisArchive() }; await { !it.analysisArchive.visible }
        assertEquals(before, app.traceRepository.usage(project.id))
        File(output, "saf-ui-result.json").writeText(buildJsonObject { put("save", true); put("pickerCancel", true); put("previewRecreated", true); put("traceCount", before.sessions); put("filename", name) }.toString())
    }
    @Test fun unrelatedProjectIsBlockedInPreviewWithoutMutatingWorkspace() {
        val other = MasaoProject.blank("Unrelated", 30, 20); val file = archive(other, listOf(seed(other)))
        val before = RuntimeExport.json(project)
        ui { model.openAnalysisArchive(project.id) }; await { it.analysisArchive.visible && !it.analysisArchive.working }
        ui { model.previewAnalysisArchive(Uri.fromFile(file)) }; await { it.analysisArchive.preview != null }
        assertEquals(AnalysisMatch.Incompatible, model.state.value.analysisArchive.preview!!.match)
        // UiAutomator reports the text child as enabled even when its Compose button is disabled.
        click("選択した解析を取り込む"); Thread.sleep(300)
        assertNotNull(model.state.value.analysisArchive.preview); assertNull(model.state.value.analysisArchive.error)
        assertEquals(before, RuntimeExport.json(model.state.value.workspace!!.project)); assertEquals(0, app.traceRepository.usage(project.id).sessions)
        val broken = File(app.cacheDir, "broken-analysis.zip").apply { writeBytes(byteArrayOf(80, 75, 1, 2)) }
        ui { model.previewAnalysisArchive(Uri.fromFile(broken)) }; await { !it.analysisArchive.working && it.analysisArchive.error != null }
        assertNull(model.state.value.analysisArchive.preview); assertEquals(0, app.traceRepository.usage(project.id).sessions)
        ui { model.previewAnalysisArchive(Uri.fromFile(file)); model.cancelAnalysisArchive() }
        await { !it.analysisArchive.working && it.analysisArchive.notice?.contains("中止") == true }
        assertNull(model.state.value.analysisArchive.preview); assertEquals(before, RuntimeExport.json(model.state.value.workspace!!.project))
    }
    @Test fun importMeasuredPortableProjectAndReplayOnAnotherDevice() {
        val input = File(output, "portable"); Assume.assumeTrue("cross-device source must be supplied", File(input, "source.masao-analysis").isFile)
        val info = ImportJson.objectValue(File(input, "source-info.json").readText())
        ui { model.importArchive(Uri.fromFile(File(input, "source.masao-project"))) }
        await { it.workspace?.project?.title == "Benchmark Play" && !it.loading && !it.analysis.deriving }
        val target = model.state.value.workspace!!.project; owned += target.id
        assertNotEquals(info.getValue("sourceProjectId").jsonPrimitive.content, target.id)
        assertEquals(info.getValue("lineageId").jsonPrimitive.content, target.lineageId)
        val jsonHash = RuntimeExport.json(target).byteInputStream().use(ProjectArchive::sha256)
        val htmlHash = RuntimeExport.html(target).byteInputStream().use(ProjectArchive::sha256)
        assertEquals(info.getValue("jsonHash").jsonPrimitive.content, jsonHash); assertEquals(info.getValue("htmlHash").jsonPrimitive.content, htmlHash)
        ui { model.openAnalysisArchive(target.id) }; await { it.analysisArchive.visible && !it.analysisArchive.working }
        ui { model.previewAnalysisArchive(Uri.fromFile(File(input, "source.masao-analysis"))) }; await { it.analysisArchive.preview != null }
        assertEquals(AnalysisMatch.Exact, model.state.value.analysisArchive.preview!!.match)
        screenshot("portable-preview.png")
        ui { model.commitAnalysisArchive() }; await { it.analysisArchive.preview == null && !it.analysisArchive.working && it.analysisArchive.notice != null }
        val sessions = app.traceRepository.list(target.id).sessions
        val source = sessions.single { it.analysisOrigin?.get("sourceTrace")?.jsonPrimitive?.content == "benchmark-source" }
        assertEquals(ReplayCapability.FullInput, source.replayCapability)
        assertEquals(jsonHash, RuntimeExport.json(model.state.value.workspace!!.project).byteInputStream().use(ProjectArchive::sha256))
        ui { model.dismissAnalysisArchive(); model.replayTrace(source.id, minOf(3000, source.durationMs)) }
        await { it.runtime?.replay?.phase in setOf(ReplayPhase.HandedOff, ReplayPhase.Diverged) }
        val fidelity = model.state.value.runtime!!.replay!!; assertEquals(ReplayPhase.HandedOff, fidelity.phase); assertEquals(FidelityResult.Exact, fidelity.fidelity)
        screenshot("portable-exact-replay.png")
        ui { model.stopPlay() }; await { it.runtime == null }
        ui { model.execute(EditCommand.Tiles(0, 0, listOf(CellChange(Cell(25, 10), EMPTY, TileCode.Number(97))))); model.previewCounterfactual(source.id, minOf(3000, source.durationMs)) }
        await { it.counterfactualPrompt != null }; ui { model.startCounterfactual(CounterfactualPolicy.Continue) }
        await { it.runtime?.replay?.counterfactual != null && it.runtime?.replay?.phase != ReplayPhase.Replaying }
        val comparison = model.state.value.runtime!!.replay!!.counterfactual!!
        assertEquals("NoMeaningfulObservedDivergence", comparison.currentOutcome)
        ui { model.stopPlay() }; await { it.runtime == null }; ui { model.undo() }
        await { RuntimeExport.json(it.workspace!!.project).byteInputStream().use(ProjectArchive::sha256) == jsonHash }
        ui { model.execute(EditCommand.Tiles(0, 0, listOf(CellChange(Cell(25, 10), EMPTY, TileCode.Number(97))))); model.openAnalysisArchive(target.id) }
        await { it.analysisArchive.visible && !it.analysisArchive.working }
        ui { model.previewAnalysisArchive(Uri.fromFile(File(input, "source.masao-analysis"))) }; await { it.analysisArchive.preview != null }
        assertEquals(AnalysisMatch.Historical, model.state.value.analysisArchive.preview!!.match)
        ui { model.updateAnalysisArchive { it.copy(policy = AnalysisDuplicatePolicy.ImportAsCopy) }; model.commitAnalysisArchive() }
        await { !it.analysisArchive.working && it.analysisArchive.preview == null }
        val historical = app.traceRepository.list(target.id).sessions.filter { it.analysisOrigin?.get("match")?.jsonPrimitive?.content == "Historical" }
        assertEquals(2, historical.size)
        // The source is historical; its CF experiment was recorded with this same far-cell edit.
        // Attaching the archive must preserve each trace's original revision rather than relabel it.
        val currentRevisions = GeometryRevision.capture(model.state.value.workspace!!.project)
        assertEquals(RevisionStatus.Historical, GeometryRevision.status(historical.single { it.analysisOrigin?.get("sourceTrace")?.jsonPrimitive?.content == "benchmark-source" }, currentRevisions))
        assertTrue(historical.all { imported -> imported.revisions == sessions.single { it.analysisOrigin?.get("sourceTrace") == imported.analysisOrigin?.get("sourceTrace") }.revisions })
        ui { model.dismissAnalysisArchive(); model.undo() }
        await { RuntimeExport.json(it.workspace!!.project).byteInputStream().use(ProjectArchive::sha256) == jsonHash }
        File(output, "portability-result.json").writeText(buildJsonObject { put("sourceProject", info.getValue("sourceProjectId")); put("targetProject", target.id); put("lineage", target.lineageId)
            put("sessionsImported", sessions.size); put("exactChecks", fidelity.checks); put("fidelity", fidelity.fidelity.name); put("counterfactualChecks", comparison.checks); put("counterfactualOutcome", comparison.currentOutcome)
            put("historicalAttached", historical.size); put("runtimeHash", WebPublish.RUNTIME_HASH); put("jsonHashUnchanged", jsonHash); put("htmlHashUnchanged", htmlHash) }.toString())
    }
    @Test fun foldedUnfoldedResizedAndRotatedKeepEditorAnalysisAndArchiveState() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("phase9Fold") == "true")
        listOf(0, 1).forEach { display -> device.executeShellCommand("wm size reset -d $display"); device.executeShellCommand("wm density reset -d $display") }
        val windows = mutableListOf<JsonElement>()
        val trace = seed(); app.traceRepository.save(trace)
        ui { model.open(project.id) }; await { it.analysis.sessions.size == 1 && !it.analysis.deriving }
        ui {
            model.camera(Camera(4f, 2f, 1.5f)); model.select(TileCode.Number(97)); model.tool(Tool.SELECT); model.selection(CellRect(4, 2, 3, 2))
            model.execute(EditCommand.Tiles(0, 0, listOf(CellChange(Cell(4, 3), EMPTY, TileCode.Number(97))))); model.undo()
            model.analysis { it.copy(selection = trace.id, panel = true, paths = true) }; model.setReplayTarget(trace.id, 15)
        }
        await { it.workspace!!.session.history.redo.size == 1 && it.analysis.replayTargets[trace.id] == 15L }
        val session = model.state.value.workspace!!.session; val hash = RuntimeExport.json(model.state.value.workspace!!.project).byteInputStream().use(ProjectArchive::sha256)
        fun checkState(name: String) {
            device.executeShellCommand("input keyevent KEYCODE_WAKEUP"); device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard")
            val visible = device.wait(Until.hasObject(By.pkg("jp.masaomaker")), 30_000)
            if (!visible) screenshot("fold-failed-$name.png")
            check(visible) { "Editor is not visible after $name" }
            instrumentation.waitForIdleSync(); val actual = model.state.value
            assertEquals(session.camera, actual.workspace!!.session.camera); assertEquals(session.selected, actual.workspace.session.selected)
            assertEquals(session.tool, actual.workspace.session.tool); assertEquals(session.selection, actual.workspace.session.selection)
            assertEquals(1, actual.workspace.session.history.redo.size); assertEquals(trace.id, actual.analysis.selection); assertEquals(15L, actual.analysis.replayTargets[trace.id])
            assertEquals(hash, RuntimeExport.json(actual.workspace.project).byteInputStream().use(ProjectArchive::sha256)); screenshot("fold-$name.png")
            windows += buildJsonObject { put("phase", name); put("width", device.displayWidth); put("height", device.displayHeight); put("state", device.executeShellCommand("cmd device_state print-state").trim()) }
        }
        try {
            listOf(0 to "closed", 1 to "half", 2 to "open").forEach { (state, name) -> device.executeShellCommand("cmd device_state state $state"); Thread.sleep(1500); checkState(name) }
            device.executeShellCommand("wm size 900x1400"); Thread.sleep(1000); checkState("resize")
            device.setOrientationLeft(); Thread.sleep(1000); checkState("rotation")
            device.setOrientationNatural()
            listOf(0,1).forEach { device.executeShellCommand("wm size reset -d $it") }
            Thread.sleep(1500); checkState("restored")
            ui { model.openAnalysisArchive(project.id) }; await { it.analysisArchive.visible && !it.analysisArchive.working }
            val input = archive(project, listOf(trace)); ui { model.previewAnalysisArchive(Uri.fromFile(input)) }; await { it.analysisArchive.preview != null }
            device.executeShellCommand("cmd device_state state 0"); Thread.sleep(1000); checkState("import-closed"); assertNotNull(model.state.value.analysisArchive.preview)
            assertTrue(device.wait(Until.hasObject(By.textContains("取込プレビュー")), 10_000))
            device.executeShellCommand("cmd device_state state 2"); Thread.sleep(1000); checkState("import-open"); assertNotNull(model.state.value.analysisArchive.preview)
            assertTrue(device.wait(Until.hasObject(By.textContains("取込プレビュー")), 10_000))
            ui { model.dismissAnalysisArchive(); model.previewPublish(project.id) }; await { it.publish.plan != null && !it.publish.working }
            device.executeShellCommand("cmd device_state state 1"); Thread.sleep(1000); checkState("publish-half"); assertNotNull(model.state.value.publish.plan)
            assertTrue(device.wait(Until.hasObject(By.text("Web公開Package")), 10_000))
            File(output, "foldable-result.json").writeText(buildJsonObject { put("postures", JsonArray(listOf("closed", "half", "open", "resize", "rotation", "import", "publish").map(::JsonPrimitive))); put("windows", JsonArray(windows)); put("editorPreserved", true); put("timelineMs", 15); put("projectHash", hash) }.toString())
        } finally { listOf(0,1).forEach { device.executeShellCommand("wm size reset -d $it") }; device.executeShellCommand("cmd device_state state 2"); device.unfreezeRotation() }
    }
}
