package jp.masaomaker

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import jp.masaomaker.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.*
import java.io.File
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

/** FIFO storage worker survives activity recreation. Every operation completes or reports its exception. */
class MakerApplication : Application() {
    internal var importTransportForTests: ImportTransport? = null
    val standardSprites by lazy { StandardSprites(assets) }
    val traceRepository by lazy { TraceRepository(File(filesDir, "analysis")) }
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onCreate() { super.onCreate(); PerfettoSections.install(); scope.launch { for (job in queue) job() } }
    suspend fun <T> storage(block: () -> T): T {
        val result = CompletableDeferred<T>()
        queue.send { try { result.complete(block()) } catch (e: Exception) { result.completeExceptionally(e) } }
        return result.await()
    }
}
data class AppState(
    val index: List<ProjectSummary> = emptyList(),
    val workspace: Workspace? = null,
    val loading: Boolean = true, val saveStatus: String = "保存済み", val error: String? = null,
    val libraryErrors: List<String> = emptyList(), val sprites: Map<String, Bitmap> = emptyMap(),
    val inspected: Cell? = null, val runtime: RuntimeState? = null,
    val clipboard: EditorClipboard? = null, val busy: Boolean = false,
    val favorites: Set<String> = emptySet(), val exportPreview: ExportPreview? = null, val focusedParameter: String? = null,
    val stylusDraw: Boolean = false, val telemetryEnabled: Boolean = false, val telemetryInterval: Int = 33,
    val remoteImport: RemoteImportState = RemoteImportState(), val analysis: AnalysisState = AnalysisState(),
    val publish: PublishState = PublishState(), val assetRepair: AssetRepairState = AssetRepairState(), val importRecovery: ImportRecovery? = null,
    val counterfactualPrompt: CounterfactualPrompt? = null, val analysisArchive: AnalysisArchiveState = AnalysisArchiveState(),
    val renderedProjectId: String? = null, val localImport: RuntimeImportPreview? = null
)
data class ExportPreview(val id: String, val html: Boolean, val report: CompatibilityReport)
class EditorViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MakerApplication
    private val repo = ProjectRepository(File(app.filesDir, "projects")) { name, ns -> EditorDiagnostics.duration(name, ns) }
    private val assets = File(app.filesDir, "sprites").apply { mkdirs() }
    private val preferences = app.getSharedPreferences("editor", 0)
    private val mutable = MutableStateFlow(AppState(favorites = preferences.getStringSet("favorites", emptySet()).orEmpty()))
    val state = mutable.asStateFlow()
    private val importTransaction = RemoteImportTransaction(File(app.filesDir, "remote-import-staging"), assets, repo)
    private var remoteJob: Job? = null; private var remoteCancellation: ImportCancellation? = null; private var remoteGeneration = 0
    private val recoveryStore = ImportRecoveryStore(File(app.filesDir,"remote-import-recovery.json"))
    private var publishJob: Job? = null; private var publishGeneration = 0; private var publishProject: MasaoProject? = null
    private var repairJob: Job? = null; private var repairCancellation: ImportCancellation? = null
    private var sessionSave: Job? = null
    private var prepareGeneration = 0
    private var analysisGeneration = 0
    private var analysisJob: Job? = null
    private val physicsCache = PhysicsCache(2)
    private val runtimeEdges = RuntimeEdgeCache(128)
    private val graphSummaries = linkedMapOf<String, GraphSummary>()
    @Volatile private var fingerprintCache: Pair<MasaoProject, List<StageGeometryFingerprint>>? = null
    private var recorder: PlayRecorder? = null
    private var checkpointJob: Job? = null
    private data class PendingPlay(val start: Cell?)
    private var pendingPlay: PendingPlay? = null
    private var analysisArchiveProject: MasaoProject? = null
    private var analysisImportWork: File? = null
    private var archiveCancellation: ImportCancellation? = null
    init { task {
        val listing = app.storage {
            importTransaction.recover()
            app.cacheDir.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith("analysis-import-") }.forEach { it.walkBottomUp().forEach { file -> file.delete() } }
            repo.listMetadata()
        }
        val recovery = app.storage { recoveryStore.load() }
        val lastProject = preferences.getString("lastProject", null)?.takeIf { id -> listing.projects.any { it.id == id } }
        mutable.value = mutable.value.copy(index = listing.projects, libraryErrors = listing.errors, loading = lastProject != null, importRecovery = recovery)
        // Keep the loading screen until automatic restoration has completed, so a
        // new import/create cannot race the pending restoration and be replaced.
        lastProject?.let(::open)
    } }
    private fun task(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() } catch (e: Exception) {
            if (e is CancellationException) throw e
            mutable.value = mutable.value.copy(loading = false, error = e.message ?: e.toString(), saveStatus = "未保存・エラー")
        }
    }
    private suspend fun refresh() {
        val listing = app.storage { repo.listMetadata() }
        mutable.value = mutable.value.copy(index = listing.projects, libraryErrors = listing.errors, loading = false)
    }
    fun dismissError() { mutable.value = mutable.value.copy(error = null) }
    fun editorRendered(id: String) {
        if(mutable.value.workspace?.project?.id == id && mutable.value.renderedProjectId != id) mutable.update { it.copy(renderedProjectId = id) }
    }
    fun updateAnalysisArchive(transform: (AnalysisArchiveState) -> AnalysisArchiveState) {
        if (!mutable.value.analysisArchive.working) mutable.update { it.copy(analysisArchive = transform(it.analysisArchive)) }
    }
    fun openAnalysisArchive(id: String) = task {
        mutable.update { it.copy(analysisArchive = AnalysisArchiveState(visible = true, working = true, projectId = id)) }
        try {
            val project = mutable.value.workspace?.project?.takeIf { it.id == id } ?: app.storage { repo.load(id).workspace.project }
            val listing = app.storage { app.traceRepository.list(id) }; analysisArchiveProject = project
            mutable.update { it.copy(analysisArchive = AnalysisArchiveState(visible = true, projectId = id, title = project.title, sessions = listing.sessions,
                selected = listing.sessions.map { s -> s.id }.toSet(), error = listing.errors.takeIf { it.isNotEmpty() }?.joinToString("\n"))) }
        } catch(e: Exception) { archiveError(e) }
    }
    fun dismissAnalysisArchive() {
        if (mutable.value.analysisArchive.working) return
        mutable.update { it.copy(analysisArchive = AnalysisArchiveState()) }; analysisArchiveProject = null
        analysisImportWork?.let { work -> task { app.storage { work.walkBottomUp().forEach { it.delete() } } } }; analysisImportWork = null
    }
    private fun archiveError(e: Exception) {
        mutable.update { it.copy(analysisArchive = it.analysisArchive.copy(working = false,
            error = if(e is CancellationException) null else e.message ?: "解析Archive処理に失敗しました",
            notice = if(e is CancellationException) "処理を中止しました。取込途中の記録は追加していません。" else null)) }
    }
    fun cancelAnalysisArchive() { archiveCancellation?.cancel() }
    private fun archiveIdentity(project: MasaoProject) = AnalysisIdentity.capture(project, RuntimeGateway(app).assetIdentity(project))
    fun generateAnalysisArchive() = task {
        val s = mutable.value.analysisArchive; val project = analysisArchiveProject ?: return@task
        if(s.working || s.selected.isEmpty()) return@task
        mutable.update { it.copy(analysisArchive = s.copy(working = true, error = null)) }
        val cancellation = ImportCancellation().also { archiveCancellation = it }
        try {
            val file = app.storage {
                val root = File(app.cacheDir, "analysis-export").apply { require(mkdirs() || isDirectory) }
                root.listFiles().orEmpty().filter { it.isFile && it.extension == "masao-analysis" && System.currentTimeMillis() - it.lastModified() > 86_400_000L }.forEach { it.delete() }
                val selected = AnalysisArchive.select(app.traceRepository.list(project.id).sessions, s.selected, s.includeDependencies)
                AnalysisArchive.write(archiveIdentity(project), selected, File(root, "${UUID.randomUUID()}.masao-analysis"), check = cancellation::check)
            }
            mutable.update { it.copy(analysisArchive = it.analysisArchive.copy(working = false, generated = file)) }
        } catch(e: Exception) { archiveError(e) }
    }
    fun exportAnalysisArchive(uri: Uri) = task {
        val file = mutable.value.analysisArchive.generated ?: return@task
        if(mutable.value.analysisArchive.working) return@task
        mutable.update { it.copy(analysisArchive = it.analysisArchive.copy(working = true, error = null)) }
        val cancellation = ImportCancellation().also { archiveCancellation = it }
        try {
            app.storage {
                app.contentResolver.openOutputStream(uri, "wt")?.use { out -> file.inputStream().use { AnalysisArchive.copy(it, out, cancellation::check) } } ?: error("保存先を開けません")
                cancellation.check()
                val expected = file.inputStream().use(ProjectArchive::sha256)
                val actual = app.contentResolver.openInputStream(uri)?.use(ProjectArchive::sha256) ?: error("保存先の再検査ができません")
                require(expected == actual) { "保存先のSHA-256が一致しません" }
            }
            mutable.update { it.copy(analysisArchive = it.analysisArchive.copy(working = false, notice = "解析Archiveを保存しました")) }
        } catch(e: Exception) {
            archiveError(e)
            if(e is CancellationException) mutable.update { it.copy(analysisArchive = it.analysisArchive.copy(notice = "保存を中止しました。保存先に未完成のファイルが残る場合があります。")) }
        }
    }
    fun previewAnalysisArchive(uri: Uri) = task {
        val project = analysisArchiveProject ?: return@task; val s = mutable.value.analysisArchive
        if(s.working) return@task
        mutable.update { it.copy(analysisArchive = s.copy(working = true, error = null, preview = null, sessions = emptyList(), selected = emptySet(), generated = null, confirmedPossible = false)) }
        val cancellation = ImportCancellation().also { archiveCancellation = it }
        try {
            val preview = app.storage {
                analysisImportWork?.walkBottomUp()?.forEach { it.delete() }
                val work = File(app.cacheDir, "analysis-import-${UUID.randomUUID()}").apply { require(mkdirs()) }; analysisImportWork = work
                val zip = File(work, "source.masao-analysis")
                app.contentResolver.openInputStream(uri)?.use { AnalysisArchive.copyBounded(it, zip, cancellation::check) } ?: error("解析Archiveを開けません")
                val staging = File(work, "staging").apply { require(mkdir()) }; val bundle = AnalysisArchive.read(zip, staging, cancellation::check)
                AnalysisArchive.preview(bundle, archiveIdentity(project), app.traceRepository.list(project.id).sessions, app.traceRepository.usage(project.id), work)
            }
            mutable.update { it.copy(analysisArchive = s.copy(working = false, preview = preview, sessions = preview.bundle.sessions, selected = preview.bundle.sessions.map { s -> s.id }.toSet(), generated = null, confirmedPossible = false)) }
        } catch(e: Exception) { archiveError(e) }
    }
    fun commitAnalysisArchive() = task {
        val s = mutable.value.analysisArchive; val preview = s.preview ?: return@task
        if(s.working) return@task
        mutable.update { it.copy(analysisArchive = s.copy(working = true, error = null)) }
        val cancellation = ImportCancellation().also { archiveCancellation = it }
        try {
            val imported = app.storage {
                val current = mutable.value.workspace?.project?.takeIf { it.id == s.projectId } ?: repo.load(s.projectId).workspace.project
                AnalysisArchive.import(preview, archiveIdentity(current), app.traceRepository, s.selected, s.policy, s.confirmedPossible, cancellation::check)
            }
            physicsCache.clear(); runtimeEdges.clear(); graphSummaries.clear()
            if (mutable.value.workspace?.project?.id == s.projectId) loadAnalysis(s.projectId)
            val listing = app.storage { app.traceRepository.list(s.projectId) }
            mutable.update { it.copy(analysisArchive = s.copy(working = false, preview = null, sessions = listing.sessions, selected = imported.values.toSet(), notice = "取込が完了しました。既存記録・作品・素材は変更していません。")) }
        } catch(e: Exception) { archiveError(e) }
    }
    fun play() = beginPlay(null)
    fun playFromHere(cell: Cell) = beginPlay(cell)
    fun previewCounterfactual(id: String, timestamp: Long) = task {
        val workspace = mutable.value.workspace ?: return@task
        val source = mutable.value.analysis.sessions.firstOrNull { it.id == id } ?: return@task
        val eligibility = app.storage {
            val plan = AndroidPublish(app).tool(workspace.project).preview(workspace.project)
            val keys = workspace.project.localAssets.values.toSet() + workspace.project.stages.flatMap { it.layers.mapNotNull { layer -> layer.editorAsset } }
            val eligibility=CounterfactualComparison.eligibility(source, workspace.project, GeometryRevision.capture(workspace.project), keys, plan.status == PublishStatus.SelfContained)
            val oldAssets=source.executionContext?.get("assetsHash")?.jsonPrimitive?.content
            if(oldAssets!=null&&oldAssets!=RuntimeGateway(app).assetIdentity(workspace.project))eligibility.copy(warnings=eligibility.warnings+"素材の参照・内容も変わっています。見た目や音の差は地形の修正効果とは区別して確認してください。")else eligibility
        }
        if (eligibility.unchanged) { replayTrace(id,timestamp); return@task }
        mutable.value = mutable.value.copy(counterfactualPrompt = CounterfactualPrompt(id,timestamp,eligibility))
    }
    fun dismissCounterfactual() { mutable.value = mutable.value.copy(counterfactualPrompt = null) }
    fun retryBeforeDivergence() = task {
        val comparison = mutable.value.analysis.counterfactual ?: return@task; val source = comparison.source ?: return@task
        val divergence = comparison.result.firstDivergence ?: return@task
        val resolved = ReplayLineage.resolve(source,mutable.value.analysis.sessions)
        val index = resolved.session.samples.frames.indexOfLast { it < (divergence.frame-3).coerceAtLeast(0) }.coerceAtLeast(0)
        val timestamp = (resolved.session.samples.times[index]-resolved.originMs).coerceAtLeast(0)
        startCounterfactual(CounterfactualPolicy.Continue,source.id,timestamp,true)
    }
    fun startCounterfactual(policy: CounterfactualPolicy = CounterfactualPolicy.Stop, sourceId: String? = null, timestamp: Long? = null, takeoverAtTarget: Boolean = false) {
        if (mutable.value.runtime != null || mutable.value.busy) return
        val workspace = mutable.value.workspace ?: return; val prompt = mutable.value.counterfactualPrompt
        val source = mutable.value.analysis.sessions.firstOrNull { it.id == (sourceId ?: prompt?.sourceId) } ?: return
        val sessions = mutable.value.analysis.sessions; val at = timestamp ?: prompt?.timestamp ?: source.durationMs
        val generation = ++prepareGeneration
        mutable.value = mutable.value.copy(counterfactualPrompt = null, runtime = RuntimeState(preparing = true, replay = ReplayState(targetMs = at)))
        task {
            try {
                val plan = app.storage {
                    val publish = AndroidPublish(app).tool(workspace.project).preview(workspace.project)
                    val keys = workspace.project.localAssets.values.toSet() + workspace.project.stages.flatMap { it.layers.mapNotNull { layer -> layer.editorAsset } }
                    val eligibility = CounterfactualComparison.eligibility(source,workspace.project,GeometryRevision.capture(workspace.project),keys,publish.status == PublishStatus.SelfContained)
                    require(!eligibility.unchanged) { "地形・設定が同じ記録はExact Replayを使用してください" }
                    val resolved = ReplayLineage.resolve(source,sessions); val localTarget = ReplayTarget.select(source,at)
                    val target = ReplayTarget.select(resolved.session,resolved.originMs+localTarget.timestamp)
                    require(resolved.session.samples.stages[0] == source.stage) { "Stage Startを解決できません" }
                    RuntimeGateway(app).prepare(workspace.copy(session = workspace.session.copy(stage = resolved.session.samples.stages[0])),telemetry = true,intervalMs = source.intervalMs,
                        replay = ReplayRequest(source,resolved.session,target,localTarget,CounterfactualConfig(eligibility,policy,takeoverAtTarget)))
                }
                if (generation == prepareGeneration) mutable.value = mutable.value.copy(runtime = RuntimeState(plan = plan,replay = ReplayState(phase = ReplayPhase.Replaying,targetMs = at)))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (generation == prepareGeneration) mutable.value = mutable.value.copy(runtime = RuntimeState(failures = listOf(RuntimeFailure(RuntimeErrorKind.UNSUPPORTED_FEATURE,e.message.orEmpty()))))
            }
        }
    }
    fun replayTrace(id: String, timestamp: Long) {
        if (mutable.value.runtime != null || mutable.value.busy) return
        val workspace = mutable.value.workspace ?: return
        val source = mutable.value.analysis.sessions.firstOrNull { it.id == id } ?: return
        val sessions = mutable.value.analysis.sessions
        val generation = ++prepareGeneration
        mutable.value = mutable.value.copy(runtime = RuntimeState(preparing = true, replay = ReplayState(targetMs = timestamp)))
        task {
            try {
                val plan = app.storage {
                    RuntimeIdentity.requireReplay(source, workspace.project)
                    require(source.projectId == workspace.project.id && source.replayCapability == ReplayCapability.FullInput) { "入力を持たない・中断した記録はReplayできません" }
                    require(GeometryRevision.status(source, GeometryRevision.capture(workspace.project)) == RevisionStatus.Current) { "記録時から地形・設定が変わっています" }
                    require(workspace.project.localAssets.isEmpty() && workspace.project.stages.all { s -> s.layers.all { it.editorAsset == null } }) { "Phase 6 Replayは標準のローカル素材に対応します" }
                    val resolved = ReplayLineage.resolve(source, sessions)
                    val localTarget = ReplayTarget.select(source, timestamp)
                    val target = ReplayTarget.select(resolved.session, resolved.originMs + localTarget.timestamp)
                    val request = ReplayRequest(source, resolved.session, target, localTarget)
                    val replayWorkspace = workspace.copy(session = workspace.session.copy(stage = resolved.session.stage))
                    RuntimeGateway(app).prepare(replayWorkspace, resolved.session.start, true, source.intervalMs, request)
                }
                if (generation == prepareGeneration && mutable.value.runtime?.preparing == true)
                    mutable.value = mutable.value.copy(runtime = RuntimeState(plan = plan, start = plan.trace?.start, replay = ReplayState(targetMs = plan.replay!!.target.timestamp)))
            } catch (e: Exception) {
                if (generation == prepareGeneration) mutable.value = mutable.value.copy(runtime = RuntimeState(
                    failures = listOf(RuntimeFailure(RuntimeErrorKind.UNSUPPORTED_FEATURE, e.message ?: e.toString()))))
            }
        }
    }
    fun restartPlay() { val start = mutable.value.runtime?.start; pendingPlay = PendingPlay(start); stopPlay(TraceEnd.Restarted) }
    fun telemetry(enabled: Boolean) { mutable.value = mutable.value.copy(telemetryEnabled = enabled) }
    fun telemetryInterval(interval: Int) { require(interval in 16..200); mutable.value = mutable.value.copy(telemetryInterval = interval) }
    fun stylusMode(enabled: Boolean) { mutable.value = mutable.value.copy(stylusDraw = enabled) }
    private fun beginPlay(start: Cell?) {
        if (mutable.value.runtime != null) { pendingPlay = PendingPlay(start); stopPlay(TraceEnd.Restarted); return }
        if (mutable.value.busy) return
        val workspace = mutable.value.workspace ?: return
        val enabled = mutable.value.telemetryEnabled; val interval = mutable.value.telemetryInterval
        val generation = ++prepareGeneration
        mutable.value = mutable.value.copy(runtime = RuntimeState(preparing = true, start = start))
        task {
            try {
                val plan = app.storage { RuntimeGateway(app).prepare(workspace, start, enabled, interval) }
                if (generation == prepareGeneration && mutable.value.runtime?.preparing == true) mutable.value = mutable.value.copy(runtime = RuntimeState(plan = plan, start = start))
            } catch (e: Exception) {
                val kind = if (e.message?.contains("ありません") == true) RuntimeErrorKind.MISSING_ASSET else if (e.message?.contains("拡張") == true || e.message?.contains("4ステージ") == true) RuntimeErrorKind.UNSUPPORTED_FEATURE else RuntimeErrorKind.INVALID_DATA
                if (generation == prepareGeneration) mutable.value = mutable.value.copy(runtime = RuntimeState(failures = listOf(RuntimeFailure(kind, e.message ?: e.toString()))))
            }
        }
    }
    fun stopPlay() = stopPlay(TraceEnd.Stopped)
    fun stopPlay(reason: TraceEnd) {
        val runtime = mutable.value.runtime ?: return
        if (runtime.stopping != null) return
        if (runtime.plan == null) { prepareGeneration++; mutable.value = mutable.value.copy(runtime = null); launchPending(); return }
        mutable.value = mutable.value.copy(runtime = runtime.copy(stopping = reason, ready = false))
    }
    private fun launchPending() { pendingPlay?.let { pendingPlay = null; beginPlay(it.start) } }
    fun attachTrace(plan: RuntimePlan, stream: String, recordingBase: TraceSession? = null) {
        if (mutable.value.runtime?.plan !== plan || plan.trace == null) return
        if (plan.replay != null && plan.replay.counterfactual == null && mutable.value.runtime?.replay?.phase != ReplayPhase.HandedOff) return
        if (recorder?.base?.id != plan.trace.id) {
            recorder = PlayRecorder(recordingBase ?: plan.trace)
            checkpointJob?.cancel()
            val active = recorder!!
            checkpointJob = viewModelScope.launch {
                while (recorder === active) {
                    delay(5_000)
                    try {
                        val snapshot = withContext(Dispatchers.Default) { active.snapshot() }
                        app.storage { if (repo.exists(snapshot.projectId)) app.traceRepository.checkpoint(snapshot) }
                    } catch (e: Exception) { if (e is CancellationException) throw e; analysisError(e) }
                }
            }
        }
        recorder?.attach(stream)
    }
    fun ingestTrace(plan: RuntimePlan, stream: String, batch: String) {
        if (mutable.value.runtime?.plan !== plan) return
        try {
            if (plan.replay != null) {
                val replay = ReplayController.decode(batch)
                val previous = mutable.value.runtime?.replay
                if (replay != null) {
                    mutable.value.runtime?.let { mutable.value = mutable.value.copy(runtime = it.copy(replay = replay)) }
                    if (plan.replay.counterfactual == null && replay.phase == ReplayPhase.HandedOff && previous?.phase != ReplayPhase.HandedOff) {
                        val encoded = MasaoAdapter.json.parseToJsonElement(batch).jsonPrimitive.content
                        val data = MasaoAdapter.json.parseToJsonElement(encoded).jsonObject
                        val samples = data.getValue("samples").jsonArray
                        val observedStage = samples.getOrNull(1)?.jsonPrimitive?.int?.minus(1) ?: plan.trace!!.stage
                        val observedMs = data["time"]?.jsonPrimitive?.longOrNull ?: 0
                        attachTrace(plan, stream, plan.trace!!.copy(stage = observedStage, startedAt = System.currentTimeMillis() - observedMs))
                    }
                    if (plan.replay.counterfactual == null && replay.phase == ReplayPhase.Diverged && previous?.phase != ReplayPhase.Diverged) {
                        val directory = File(app.filesDir, "replay-diagnostics/${plan.replay.source.projectId}")
                        viewModelScope.launch { app.storage {
                            if (!repo.exists(plan.replay.source.projectId)) return@storage
                            directory.mkdirs(); val file = File(directory, "${plan.trace!!.id}.json")
                            file.writeText(replay.diagnostic)
                            directory.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(10).forEach { it.delete() }
                        } }
                    }
                }
                if (plan.replay.counterfactual == null && replay?.phase != ReplayPhase.HandedOff) return
            }
            recorder?.ingest(stream, batch)
            mutable.value.runtime?.let { mutable.value = mutable.value.copy(runtime = it.copy(recorded = recorder?.size ?: 0, recordingStopped = recorder?.halted == true)) }
        } catch (e: Exception) { analysisError(e) }
    }
    fun completeStop(plan: RuntimePlan) {
        val runtime = mutable.value.runtime ?: return
        if (runtime.plan !== plan) return
        val active = recorder; recorder = null; checkpointJob?.cancel(); checkpointJob = null
        mutable.value = mutable.value.copy(runtime = null)
        if (active != null) viewModelScope.launch {
            try {
                val session = withContext(Dispatchers.Default) {
                    val closed = active.close(runtime.stopping ?: TraceEnd.Interrupted, runtime.failures.lastOrNull()?.detail.orEmpty())
                    val result = runtime.replay?.counterfactual
                    if (result != null) closed.copy(counterfactual = JsonObject(closed.counterfactual.orEmpty() + ("result" to CounterfactualComparison.encode(result)))) else closed
                }
                app.storage { if (repo.exists(session.projectId)) app.traceRepository.checkpoint(session, false) }
                if (mutable.value.workspace?.project?.id == session.projectId) {
                    val a = mutable.value.analysis
                    mutable.value = mutable.value.copy(analysis = a.copy(paths = a.paths || a.automatic,
                        filter = if (a.automatic && !a.filter.accepts(session.launchMode)) TraceFilter.All else a.filter,
                        selection = if (a.automatic) "Latest" else a.selection, inspectMode = a.inspectMode || a.automatic))
                    loadAnalysis(session.projectId)
                }
            } catch (e: Exception) { if (e is CancellationException) throw e; analysisError(e) }
        }
        launchPending()
    }
    private fun analysisError(e: Exception) { mutable.value = mutable.value.copy(analysis = mutable.value.analysis.copy(errors = (mutable.value.analysis.errors + (e.message ?: "解析を保存できません")).takeLast(10))) }
    private suspend fun loadAnalysis(id: String) {
        try {
            val listing = app.storage { app.traceRepository.list(id) }
            if (mutable.value.workspace?.project?.id != id) return
            mutable.value = mutable.value.copy(analysis = mutable.value.analysis.copy(sessions = listing.sessions, bytes = listing.bytes, errors = listing.errors, deriving = true))
            listing.sessions.firstOrNull { it.counterfactual?.get("result") != null }?.let { actual ->
                val meta = actual.counterfactual!!; val sourceId = meta["sourceTrace"]?.jsonPrimitive?.content
                mutable.value = mutable.value.copy(analysis = mutable.value.analysis.copy(counterfactual = CounterfactualOverlay(listing.sessions.firstOrNull { it.id == sourceId },actual,CounterfactualComparison.decode(meta.getValue("result").jsonObject))))
            }
            deriveAnalysis(loaded = true)
        } catch (e: Exception) { if (e is CancellationException) throw e; analysisError(e) }
    }
    fun analysis(transform: (AnalysisState) -> AnalysisState) {
        val before = mutable.value.analysis; val after = transform(before)
        mutable.value = mutable.value.copy(analysis = after)
        if (before.filter != after.filter || before.selection != after.selection || before.revisionFilter != after.revisionFilter ||
            before.physicsEnabled != after.physicsEnabled || before.reachability != after.reachability || before.danger != after.danger || before.request != after.request ||
            (!before.panel && after.panel) || (!before.visible && after.visible && after.overlay === AnalysisOverlay.EMPTY)) deriveAnalysis()
    }
    fun setReplayTarget(id: String, timestamp: Long) {
        val a = mutable.value.analysis; val s = a.sessions.firstOrNull { it.id == id } ?: return
        val ids = a.sessions.map { it.id }.toSet()
        analysis { it.copy(replayTargets = it.replayTargets.filterKeys { key -> key in ids } + (id to timestamp.coerceIn(0, s.durationMs))) }
    }
    fun cancelAnalysis() {
        analysisJob?.cancel(); analysisGeneration++
        mutable.value = mutable.value.copy(analysis = mutable.value.analysis.copy(deriving = false, lab = false, predicted = false, reachability = false, danger = false, physics = null))
    }
    private fun deriveAnalysis(loaded: Boolean = false) {
        analysisJob?.cancel()
        val token = ++analysisGeneration; val a = mutable.value.analysis; val workspace = mutable.value.workspace ?: return
        val project = workspace.project; val stageIndex = workspace.session.stage
        val previousSummaries = graphSummaries.toMap()
        if (!a.physicsEnabled && !a.danger && (a.sessions.isEmpty() || !loaded && !a.visible && !a.panel)) {
            mutable.value = mutable.value.copy(analysis = a.copy(overlay = AnalysisOverlay.EMPTY, revisions = emptyList(), statuses = emptyMap(),
                physics = null, dangerAreas = emptyList(), comparisons = emptyList(), deriving = false)); return
        }
        mutable.value = mutable.value.copy(analysis = a.copy(deriving = true, selectedJump = null, physics = null, dangerAreas = emptyList(), comparisons = emptyList()))
        analysisJob = viewModelScope.launch {
            try {
                val computed = withContext(Dispatchers.Default) {
                    val check = { ensureActive() }
                    val needsRevision = a.physicsEnabled || a.danger || a.visible || a.panel
                    val cached = fingerprintCache
                    val hashStarted = if (EditorDiagnostics.enabled) System.nanoTime() else 0L
                    val revisions = if (!needsRevision) emptyList() else if (cached?.first === project) cached.second else GeometryRevision.capture(project, check).also {
                        EditorDiagnostics.duration("firstHash", System.nanoTime() - hashStarted)
                        ensureActive(); fingerprintCache = project to it
                    }
                    val statuses = a.sessions.associate { it.id to GeometryRevision.status(it, revisions) }
                    val chosen = a.sessions.filter { a.filter.accepts(it.launchMode) && (a.revisionFilter != RevisionFilter.CurrentOnly || statuses[it.id] == RevisionStatus.Current) }
                    val selected = when (a.selection) { "All" -> chosen; "Latest" -> chosen.take(1); else -> chosen.filter { it.id == a.selection } }
                    val overlay = TraceAnalysis.derive(selected, a.filter); ensureActive()
                    val areas = if (a.danger) DifficultyAnalysis.derive(selected, check) else emptyList()
                    val physics = if (a.physicsEnabled) {
                        val stage = project.stages[stageIndex]; val context = PhysicsContext.from(project)
                        val launch = a.request?.launch ?: Reachability.start(stage)
                        val request = launch?.let { a.request ?: JumpRequest(it) }
                        val revision = revisions[stageIndex]
                        val key = "${project.id}:${revision.hash}:${context.hash}:${PhysicsLab.MODEL_VERSION}:${a.reachability}:$request:${selected.map { it.id to it.samples.size }}"
                        physicsCache.get(key) ?: PerformanceSections.span("PhysicsDerive") {
                            val started = System.nanoTime()
                            val dataset = PhysicsLab.dataset(selected, revisions, project, check)
                            val prediction = request?.let { StandardJumpModel.predict(stage, context, it, check) }
                            val graph = if (a.reachability && launch != null) Reachability.build(stage, stageIndex, context, launch, check) else null
                            val tiles = linkedSetOf<String>()
                            stage.layers.first { it.kind == LayerKind.MAIN }.rows.forEach { row -> check(); row.forEach {
                                if (tiles.size < 20 && !StandardCollision.solid(it) && !StandardCollision.passable(it)) tiles += StandardCollision.reason(it)
                            } }
                            val validated = graph?.let { runtimeEdges.observe(project, revision, context, it, dataset, selected, check) }.orEmpty()
                            PhysicsResult(revision.hash, context, dataset, prediction, graph, tiles.take(20), (System.nanoTime() - started) / 1_000_000, validated).also {
                                EditorDiagnostics.duration("firstPhysicsDerive", System.nanoTime() - started)
                                ensureActive(); physicsCache.put(key, it)
                            }
                        }
                    } else null
                    val summaries = previousSummaries.toMutableMap()
                    physics?.graph?.let { graph ->
                        if (graph.unknownReasons.isEmpty() || graph.edges.isNotEmpty()) summaries[physics.fingerprint] =
                            GraphSummary(graph.modelVersion, graph.platforms.size, graph.reachable.size, graph.minimumMargin, graph.region, graph.origin)
                    }
                    val comparisons = if (a.danger || a.physicsEnabled) DifficultyAnalysis.compare(a.sessions.filter { a.filter.accepts(it.launchMode) }, revisions, stageIndex, summaries, check) else emptyList()
                    a.copy(overlay = overlay, revisions = revisions, statuses = statuses, physics = physics, dangerAreas = areas, comparisons = comparisons, deriving = false)
                }
                if (token == analysisGeneration && project === mutable.value.workspace?.project && stageIndex == mutable.value.workspace?.session?.stage) {
                    computed.physics?.graph?.let { graph ->
                        if (graph.unknownReasons.isEmpty() || graph.edges.isNotEmpty()) graphSummaries[computed.physics.fingerprint] =
                            GraphSummary(graph.modelVersion, graph.platforms.size, graph.reachable.size, graph.minimumMargin, graph.region, graph.origin)
                        while (graphSummaries.size > 8) graphSummaries.remove(graphSummaries.keys.first())
                    }
                    mutable.value = mutable.value.copy(analysis = mutable.value.analysis.copy(overlay = computed.overlay, revisions = computed.revisions,
                        statuses = computed.statuses, physics = computed.physics, dangerAreas = computed.dangerAreas, comparisons = computed.comparisons, deriving = false))
                }
            } catch (e: Exception) { if (e is CancellationException) throw e; if (token == analysisGeneration) {
                mutable.value = mutable.value.copy(analysis = mutable.value.analysis.copy(deriving = false)); analysisError(e)
            } }
        }
    }
    fun deleteTrace(sessionId: String? = null) {
        val id = mutable.value.workspace?.project?.id ?: return
        viewModelScope.launch { try {
            app.storage { if (sessionId == null) app.traceRepository.deleteProject(id) else app.traceRepository.delete(id, sessionId) }
            physicsCache.clear(); runtimeEdges.clear(); graphSummaries.clear(); loadAnalysis(id)
        } catch (e: Exception) { if (e is CancellationException) throw e; analysisError(e) } }
    }
    fun analysisNavigate(stage: Int, point: TracePoint, detail: String, jump: JumpSegment? = null) {
        if (mutable.value.workspace?.project?.stages?.indices?.contains(stage) != true) return
        if (mutable.value.workspace?.session?.stage != stage) switchStage(stage)
        val camera = mutable.value.workspace!!.session.camera
        camera(camera.copy(x = (point.x - 2).coerceAtLeast(0f), y = (point.y - 2).coerceAtLeast(0f)))
        analysis { it.copy(detail = detail, selectedJump = jump, panel = true, inspectMode = true) }
    }
    fun analysisHit(cell: Cell) {
        val stage = mutable.value.workspace?.session?.stage ?: return; val a = mutable.value.analysis
        if (a.predicted || a.reachability) {
            val layer = mutable.value.workspace!!.project.stages[stage].layers.first { it.kind == LayerKind.MAIN }
            val launch = if (StandardCollision.solid(layer[cell])) TracePoint(cell.x + .5f, cell.y - .5f) else TracePoint(cell.x + .5f, cell.y + .5f)
            analysis { it.copy(request = (it.request ?: JumpRequest(launch)).copy(launch = launch), panel = true, inspectMode = true,
                detail = "PREDICTED 離陸位置 ${launch.x},${launch.y} · 通常地面を選択してください") }; return
        }
        val overlay = a.overlay.stages[stage] ?: return
        val markers = overlay.deaths.filter { it.cell == cell }
        val count = overlay.heatChunks[TraceAnalysis.chunkKey(cell.x / 32, cell.y / 32)]?.firstOrNull { it.x == cell.x && it.y == cell.y }?.count ?: 0
        val detail = markers.joinToString("\n") { "Death ${(it.event.t / 1000f)}s ${it.sessionId.take(8)} raw(${it.event.rawX},${it.event.rawY}) ${it.event.detail}" }
        analysis { it.copy(panel = true, detail = "セル ${cell.x},${cell.y} · 死亡 $count 回\n$detail") }
    }
    fun runtimeUpdate(plan: RuntimePlan, ready: Boolean, launchMs: Long?, failure: RuntimeFailure?) {
        val runtime = mutable.value.runtime ?: return
        if (runtime.plan !== plan) return
        mutable.value = mutable.value.copy(runtime = runtime.copy(ready = ready || runtime.ready, launchMs = launchMs ?: runtime.launchMs,
            failures = if (failure == null) runtime.failures else (runtime.failures + failure).distinct().take(30)))
        if (failure != null && (recorder != null || plan.replay != null)) {
            mutable.value = mutable.value.copy(error = "Test Play: ${runtime.failures.firstOrNull()?.detail ?: failure.detail}")
            stopPlay(TraceEnd.RuntimeError)
        }
    }
    fun create(title: String, width: Int, height: Int, family: RuntimeFamily = RuntimeFamily.FX) = task {
        val project = MasaoProject.blank(title, width, height, family)
        val workspace = Workspace(project, EditorSession(camera = Camera(y = (height - 10).coerceAtLeast(0).toFloat())))
        app.storage { repo.save(workspace) }; refresh(); show(workspace)
    }
    fun open(id: String) = task {
        EditorDiagnostics.projectOpen()
        mutable.value = mutable.value.copy(loading = true)
        val started = System.nanoTime()
        val loaded = app.storage { repo.load(id) }
        EditorDiagnostics.duration("projectLoad", System.nanoTime() - started)
        if (loaded.recovered) {
            app.storage { repo.repairRecovered(loaded.workspace) }
            mutable.value = mutable.value.copy(error = "直前のバックアップから復元しました。破損した保存は別ファイルに保管しました。")
        }
        show(loaded.workspace)
    }
    private suspend fun show(workspace: Workspace) {
        val migrated = app.storage {
            val project = workspace.project.copy(stages = workspace.project.stages.mapIndexed { si, stage ->
                stage.copy(layers = stage.layers.mapIndexed { li, layer ->
                    if (!layer.useDefaultSprite && layer.editorAsset == null && SpriteFiles.layer(app, workspace.project, si, li).isFile) layer.copy(editorAsset = "$si-$li") else layer
                })
            })
            val result = if (project == workspace.project) workspace else workspace.copy(project = project).also(repo::save)
            val started = if (EditorDiagnostics.enabled) System.nanoTime() else 0L
            SnapshotCodec.prepare(result.project)
            EditorDiagnostics.duration("firstRuntimeEncode", System.nanoTime() - started)
            result
        }
        preferences.edit().putString("lastProject", migrated.project.id).apply()
        analysisGeneration++
        analysisJob?.cancel(); physicsCache.clear(); runtimeEdges.clear(); graphSummaries.clear(); fingerprintCache = null
        mutable.value = mutable.value.copy(workspace = migrated, loading = false, saveStatus = "保存済み", inspected = null, sprites = emptyMap(), analysis = AnalysisState())
        EditorDiagnostics.mark("projectReady")
        loadSprites(migrated.project)
        loadAnalysis(migrated.project.id)
    }
    private suspend fun loadSprites(project: MasaoProject) {
        val sprites = app.storage {
            val started = if (EditorDiagnostics.enabled) System.nanoTime() else 0L
            buildMap {
                project.stages.forEachIndexed { stageIndex, stage ->
                    stage.layers.forEachIndexed { layerIndex, layer ->
                        val key = "$stageIndex-$layerIndex"
                        val file = SpriteFiles.layer(app, project, stageIndex, layerIndex)
                        val image = if (!layer.useDefaultSprite && file.isFile) BitmapFactory.decodeFile(file.path) ?: error("素材を読めません: ${file.name}")
                            else app.standardSprites.forLayer(project, layer)
                        if (image != null) put(key, image)
                    }
                }
            }.also { EditorDiagnostics.duration("spriteDecode", System.nanoTime() - started) }
        }
        val current = mutable.value.workspace?.project
        if (current?.id == project.id && StandardSprites.references(current) == StandardSprites.references(project))
            mutable.value = mutable.value.copy(sprites = sprites)
    }
    fun back() {
        stopPlay()
        analysisJob?.cancel(); analysisGeneration++; physicsCache.clear(); runtimeEdges.clear(); graphSummaries.clear(); fingerprintCache = null
        save(); preferences.edit().remove("lastProject").apply()
        mutable.value = mutable.value.copy(workspace = null, inspected = null, focusedParameter = null)
        task { refresh() }
    }
    private fun update(transform: (Workspace) -> Workspace, immediate: Boolean = false) {
        val workspace = mutable.value.workspace ?: return
        val updated = transform(workspace)
        val referencesChanged = workspace.project !== updated.project && StandardSprites.references(workspace.project) != StandardSprites.references(updated.project)
        mutable.value = mutable.value.copy(workspace = updated, saveStatus = "未保存",
            sprites = if (referencesChanged) emptyMap() else mutable.value.sprites)
        if (workspace.project !== updated.project || workspace.session.stage != updated.session.stage) {
            mutable.value = mutable.value.copy(analysis = mutable.value.analysis.copy(overlay = AnalysisOverlay.EMPTY, physics = null, statuses = emptyMap(),
                dangerAreas = emptyList(), comparisons = emptyList(), request = if (workspace.session.stage != updated.session.stage) null else mutable.value.analysis.request))
            deriveAnalysis()
        }
        if (referencesChanged) task { loadSprites(updated.project) }
        if (immediate) save() else {
            sessionSave?.cancel(); sessionSave = viewModelScope.launch { delay(600); save() }
        }
    }
    fun execute(command: EditCommand) { if (!mutable.value.busy) update({ it.execute(command) }, true) }
    fun undo() = history(false)
    fun redo() = history(true)
    private fun history(redo: Boolean) {
        val snapshot = mutable.value.workspace ?: return
        if (mutable.value.busy) return
        val command = (if (redo) snapshot.session.history.redo else snapshot.session.history.undo).lastOrNull() ?: return
        mutable.value = mutable.value.copy(busy = true)
        task {
            try {
                val result = withContext(Dispatchers.Default) { if (redo) snapshot.redo() else snapshot.undo() }
                val current = mutable.value.workspace
                require(current?.project === snapshot.project && current.session.stage == snapshot.session.stage && current.session.layer == snapshot.session.layer) { "履歴の計算中に編集対象が変わりました" }
                val s = current.session
                val session = result.session.copy(camera = s.camera, tool = s.tool, selected = if (command is EditCommand.LayerChange) result.session.selected else s.selected, recent = s.recent,
                    selection = if (command is EditCommand.LayerChange) null else s.selection,
                    hidden = if (command is EditCommand.LayerChange) result.session.hidden else s.hidden,
                    locked = if (command is EditCommand.LayerChange) result.session.locked else s.locked,
                    opacity = if (command is EditCommand.LayerChange) result.session.opacity else s.opacity)
                val changed = StandardSprites.references(snapshot.project) != StandardSprites.references(result.project)
                mutable.value = mutable.value.copy(workspace = result.copy(session = session), saveStatus = "未保存", sprites = if (changed) emptyMap() else mutable.value.sprites)
                mutable.value = mutable.value.copy(analysis = mutable.value.analysis.copy(overlay = AnalysisOverlay.EMPTY, physics = null, statuses = emptyMap(), dangerAreas = emptyList(), comparisons = emptyList()))
                deriveAnalysis()
                if (changed) loadSprites(result.project)
                save()
            } finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }
    fun camera(camera: Camera) = update({ it.copy(session = it.session.copy(camera = camera)) })
    fun shortcut(key: String) { when (key) {
        "copy" -> copySelection(); "cut" -> copySelection(true); "paste" -> paste(); "delete" -> deleteSelection()
        "play" -> play(); "playHere" -> mutable.value.inspected?.let(::playFromHere)
        "draw" -> tool(Tool.DRAW); "erase" -> tool(Tool.ERASE); "pan" -> tool(Tool.PAN); "select" -> tool(Tool.SELECT)
    } }
    fun tool(tool: Tool) = update({ it.copy(session = it.session.copy(tool = tool)) })
    fun select(tile: TileCode) = update({ workspace ->
        require(workspace.project.runtimeProfile.tile(tile, workspace.project.stages[workspace.session.stage].layers[workspace.session.layer].kind) == Capability.Supported) { "このFamilyで配置できないパーツです" }; workspace.copy(session = workspace.session.copy(selected = tile,
        tool = Tool.DRAW, recent = (listOf(tile) + workspace.session.recent).distinct().take(12))) })
    fun switchStage(index: Int) = update({ workspace ->
        val stage = workspace.project.stages[index]
        workspace.copy(session = workspace.session.copy(stage = index, layer = stage.layers.indexOfFirst { it.kind == LayerKind.MAIN },
            selected = TileCode.Number(97), selection = null, camera = Camera(y = (stage.height - 10).coerceAtLeast(0).toFloat())))
    })
    fun switchLayer(index: Int) = update({ workspace -> workspace.copy(session = workspace.session.copy(layer = index, selection = null,
        selected = if (workspace.project.stages[workspace.session.stage].layers[index].kind == LayerKind.MAIN) TileCode.Number(97) else TileCode.Number(1))) })
    fun visibility(visible: Boolean) = update({ w -> w.copy(session = w.session.copy(hidden = if (visible) w.session.hidden - w.session.layerKey else w.session.hidden + w.session.layerKey)) })
    fun lock(locked: Boolean) = update({ w -> w.copy(session = w.session.copy(locked = if (locked) w.session.locked + w.session.layerKey else w.session.locked - w.session.layerKey)) })
    fun minimap(enabled: Boolean) = update({ it.copy(session = it.session.copy(showMinimap = enabled)) })
    fun inspect(cell: Cell?) { mutable.value = mutable.value.copy(inspected = cell) }
    fun navigate(issue: ValidationIssue) {
        issue.layer?.let(::switchLayer)
        issue.cell?.let { cell ->
            val camera = mutable.value.workspace?.session?.camera ?: return
            camera(camera.copy(x = (cell.x - 2).coerceAtLeast(0).toFloat(), y = (cell.y - 2).coerceAtLeast(0).toFloat()))
            inspect(cell)
        }
    }
    fun selection(rect: CellRect?) = update({ it.copy(session = it.session.copy(selection = rect)) })
    fun opacity(value: Float) = update({ w -> w.copy(session = w.session.copy(opacity = w.session.opacity + (w.session.layerKey to value.coerceIn(0f, 1f)))) })
    fun favorite(tile: TileCode) {
        val key = Parts.key(tile)
        val favorites = mutable.value.favorites.let { if (key in it) it - key else it + key }
        preferences.edit().putStringSet("favorites", favorites).apply(); mutable.value = mutable.value.copy(favorites = favorites)
    }
    private fun calculate(operation: (Workspace) -> EditCommand?, after: (EditorSession) -> EditorSession = { it }) {
        val snapshot = mutable.value.workspace ?: return
        if (mutable.value.busy || snapshot.session.layerKey in snapshot.session.locked || snapshot.session.layerKey in snapshot.session.hidden) return
        mutable.value = mutable.value.copy(busy = true)
        task {
            try {
                val command = withContext(Dispatchers.Default) { operation(snapshot) }
                val current = mutable.value.workspace
                if (current?.project !== snapshot.project || current.session.stage != snapshot.session.stage || current.session.layer != snapshot.session.layer) error("計算中に編集対象が変わったため操作を中止しました")
                if (command != null) {
                    val result = withContext(Dispatchers.Default) { current.execute(command) }
                    val latest = mutable.value.workspace!!
                    mutable.value = mutable.value.copy(workspace = result.copy(session = after(latest.session.copy(history = result.session.history))), saveStatus = "未保存")
                    save()
                }
            } finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }
    fun rectangle(rect: CellRect) = calculate({ RegionEditing.rectangle(it, rect) })
    fun fill(cell: Cell) = calculate({ RegionEditing.fill(it, cell) })
    fun copySelection(cut: Boolean = false) {
        val w = mutable.value.workspace ?: return; val rect = w.session.selection ?: return
        task {
            val clip = withContext(Dispatchers.Default) { RegionEditing.copy(w, rect) }
            mutable.value = mutable.value.copy(clipboard = clip)
            if (cut) { require(mutable.value.workspace?.project === w.project && mutable.value.workspace?.session?.stage == w.session.stage && mutable.value.workspace?.session?.layer == w.session.layer) { "切り取り中に編集対象が変わりました" }; calculate({ RegionEditing.rectangle(it, rect, EMPTY) }) }
        }
    }
    fun paste(at: Cell? = null) {
        val clip = mutable.value.clipboard ?: return
        val s = mutable.value.workspace?.session ?: return
        val origin = at ?: s.selection?.let { Cell(it.left, it.top) } ?: Cell(s.camera.x.toInt(), s.camera.y.toInt())
        calculate({ RegionEditing.paste(it, clip, origin) })
    }
    fun moveSelection(at: Cell, duplicate: Boolean = false) {
        val rect = mutable.value.workspace?.session?.selection ?: return
        calculate({ RegionEditing.move(it, rect, at, duplicate) }, { it.copy(selection = CellRect(at.x, at.y, rect.width, rect.height)) })
    }
    fun deleteSelection() { val rect = mutable.value.workspace?.session?.selection ?: return; calculate({ RegionEditing.rectangle(it, rect, EMPTY) }) }
    fun flipSelection(horizontal: Boolean) { val rect = mutable.value.workspace?.session?.selection ?: return; calculate({ RegionEditing.flip(it, rect, horizontal) }) }
    fun addBackgroundLayer() {
        val w = mutable.value.workspace ?: return; val stage = w.project.stages[w.session.stage]
        task { require(w.project.runtimeProfile.feature(RuntimeFeature.BackgroundLayer) == Capability.Supported) { "このFamilyは背景レイヤーに未対応です" }; require(stage.layers.size < 16 && w.project.stages.sumOf { it.width.toLong() * it.height * it.layers.size } + stage.width.toLong() * stage.height <= 1_000_000) { "レイヤー数または合計セル上限を超えます" }
            val layer = withContext(Dispatchers.Default) { MapLayer(LayerKind.MAPCHIP, List(stage.height) { List(stage.width) { EMPTY } }) }
            val mode = w.project.parameters["layer_mode"]
            execute(EditCommand.LayerChange(w.session.stage, stage.layers.size, layer, true, mode, mode ?: "2"))
            switchLayer(stage.layers.size)
        }
    }
    fun deleteLayer() {
        val w = mutable.value.workspace ?: return; val s = w.session
        task { val layer = w.project.stages[s.stage].layers[s.layer]; require(layer.kind == LayerKind.MAPCHIP) { "メインレイヤーは削除できません" }
            execute(EditCommand.LayerChange(s.stage, s.layer, layer, false))
        }
    }
    fun parameter(key: String, value: String) {
        require(key.isNotBlank() && !MasaoAdapter.isMapParameter(key))
        val project = mutable.value.workspace?.project ?: return
        if (project.runtimeFamily == RuntimeFamily.V28 && project.runtimeProfile.parameter(key) != Capability.Supported && key !in project.parameters) { mutable.value = mutable.value.copy(error = "Version 2.8で未対応／未確認のparamを新規追加できません"); return }
        val before = project.parameters[key]
        if (before != value) execute(EditCommand.Parameter(key, before, value))
    }
    fun constructionParameter(key: String, value: String?, manualInput: Boolean = false) {
        val project = mutable.value.workspace?.project ?: return
        ConstructionParameters.change(project, key, value, manualInput)?.let(::execute)
    }
    fun clearFocusedParameter() { mutable.value = mutable.value.copy(focusedParameter = null) }
    fun save() {
        sessionSave?.cancel(); sessionSave = null
        val snapshot = mutable.value.workspace ?: return
        mutable.value = mutable.value.copy(saveStatus = "保存中…")
        task {
            app.storage { val started = if (EditorDiagnostics.enabled) System.nanoTime() else 0L
                repo.save(snapshot); if(started!=0L)EditorDiagnostics.duration("autosave", System.nanoTime() - started) }
            if (mutable.value.workspace == snapshot) mutable.value = mutable.value.copy(saveStatus = "保存済み")
        }
    }
    fun rename(id: String, title: String) = task {
        val old = app.storage { repo.load(id).workspace }
        app.storage { repo.save(old.copy(project = old.project.copy(title = title.trim(), modifiedAt = System.currentTimeMillis()))) }; refresh()
    }
    fun duplicate(id: String) = task {
        val old = app.storage { repo.load(id).workspace }
        val new = old.copy(project = old.project.copy(id = UUID.randomUUID().toString(), title = (old.project.title + " のコピー").take(160), modifiedAt = System.currentTimeMillis()),
            session = old.session.copy(history = History()))
        app.storage {
            repo.save(new)
            assets.listFiles().orEmpty().filter { it.name.startsWith("$id-") }.forEach { file -> file.copyTo(File(assets, file.name.replaceFirst(id, new.project.id))) }
        }; refresh()
    }
    fun delete(id: String) = task {
        app.storage {
            repo.delete(id)
            app.traceRepository.deleteProject(id)
            val diagnostics = File(app.filesDir, "replay-diagnostics/$id")
            if (diagnostics.isDirectory) { require(diagnostics.listFiles().orEmpty().all { it.isFile && it.delete() }); require(diagnostics.delete()) }
            assets.listFiles().orEmpty().filter { it.name.startsWith("$id-") }.forEach { require(it.delete()) { "素材を削除できません" } }
        }; refresh()
    }
    override fun onCleared() { remoteCancellation?.cancel(); repairCancellation?.cancel(); archiveCancellation?.cancel(); super.onCleared() }
    fun previewPublish(id: String) {
        val generation = ++publishGeneration; publishJob?.cancel()
        mutable.value = mutable.value.copy(publish = PublishState(visible = true, working = true))
        publishJob = viewModelScope.launch {
            try {
                val project = mutable.value.workspace?.project?.takeIf { it.id == id } ?: app.storage { repo.load(id).workspace.project }
                val plan = withContext(Dispatchers.IO) { AndroidPublish(app).tool(project).preview(project, check = { ensureActive() }) }
                if (generation == publishGeneration) { publishProject = project; mutable.value = mutable.value.copy(publish = PublishState(visible = true, plan = plan)) }
            } catch (e: Exception) { if (e is CancellationException) return@launch; if (generation == publishGeneration) mutable.value = mutable.value.copy(publish = PublishState(visible = true, error = e.message)) }
        }
    }
    fun dismissPublish() { publishGeneration++; publishJob?.cancel(); mutable.value = mutable.value.copy(publish = mutable.value.publish.copy(visible = false, working = false)) }
    fun generatePublish() {
        val plan = mutable.value.publish.plan ?: return; val project = publishProject ?: return
        if (!plan.canPublish || mutable.value.publish.working) return
        val generation = ++publishGeneration
        mutable.value = mutable.value.copy(publish = mutable.value.publish.copy(working = true, error = null))
        publishJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val folder = File(app.cacheDir, "web-publish").apply { mkdirs() }
                    folder.listFiles().orEmpty().filter { it.isFile && it.lastModified() < System.currentTimeMillis() - 24*60*60*1000L }.forEach { it.delete() }
                    AndroidPublish(app).tool(project).generate(plan, File(folder, "masao-${UUID.randomUUID()}.zip"), check = { ensureActive() })
                }
                if (generation == publishGeneration) mutable.value = mutable.value.copy(publish = mutable.value.publish.copy(working = false, result = result))
            } catch (e: Exception) { if (e is CancellationException) return@launch; if (generation == publishGeneration) mutable.value = mutable.value.copy(publish = mutable.value.publish.copy(working = false, error = e.message)) }
        }
    }
    fun exportPublish(uri: Uri) = task {
        val result = mutable.value.publish.result ?: return@task
        app.storage { AndroidPublish(app).tool(publishProject ?: error("公開元がありません")).verify(result.file); app.contentResolver.openOutputStream(uri, "wt")?.use { output -> result.file.inputStream().use { it.copyTo(output) } } ?: error("保存先を開けません") }
        mutable.value = mutable.value.copy(publish = mutable.value.publish.copy(error = "検査済みWeb公開ZIPを保存しました"))
    }
    fun openAssetRepair(reference: String) = task {
        val id = mutable.value.publish.plan?.projectId
        if (id != null && mutable.value.workspace?.project?.id != id) show(app.storage { repo.load(id).workspace })
        val p = mutable.value.workspace?.project ?: return@task
        val entry = (p.provenance?.get("assets") as? JsonArray).orEmpty().firstOrNull { value -> listOf("reference", "localReference", "replacementReference").any { value.jsonObject[it]?.jsonPrimitive?.content == reference } }?.jsonObject
        val url = entry?.get("url")?.jsonPrimitive?.content.orEmpty()
        mutable.value = mutable.value.copy(assetRepair = AssetRepairState(visible = true, reference = reference, url = url))
    }
    fun closeAssetRepair() { repairCancellation?.cancel(); repairJob?.cancel(); mutable.value = mutable.value.copy(assetRepair = AssetRepairState()) }
    fun repairUrl(url: String) { if (!mutable.value.assetRepair.working) mutable.value = mutable.value.copy(assetRepair = mutable.value.assetRepair.copy(url = url.take(4096), error = null)) }
    private fun repairAction(fetch: (ImportCancellation) -> Pair<ByteArray, String?>) {
        val before = mutable.value.workspace ?: return; val ref = mutable.value.assetRepair.reference
        if (mutable.value.assetRepair.working || ref.isBlank()) return
        val cancellation = ImportCancellation(); repairCancellation = cancellation
        mutable.value = mutable.value.copy(assetRepair = mutable.value.assetRepair.copy(working = true, error = null))
        repairJob = viewModelScope.launch {
            try {
                val replacement = withContext(Dispatchers.IO) { val (bytes, url) = fetch(cancellation); cancellation.check(); AssetRepair.replace(before.project, ref, bytes, url) }
                commitRepair(before, replacement, cancellation)
            } catch (e: Exception) { if (e is CancellationException || e is java.util.concurrent.CancellationException) return@launch; mutable.value = mutable.value.copy(assetRepair = mutable.value.assetRepair.copy(working = false, error = e.message)) }
        }
    }
    fun retryAsset() { val url = mutable.value.assetRepair.url; repairAction { token -> val response = (app.importTransportForTests ?: PublicImportTransport()).fetch(url, 8*1024*1024, token); response.bytes to response.finalUrl } }
    fun repairLocal(uri: Uri) = repairAction { token -> token.check(); (app.contentResolver.openInputStream(uri)?.use { it.readBounded(8*1024*1024) } ?: error("素材を開けません")) to null }
    fun repairStandardName(): String? {
        val p = mutable.value.workspace?.project ?: return null; val ref = mutable.value.assetRepair.reference
        val basename = ref.substringAfterLast('/').substringBefore('?')
        if (basename in p.runtimeProfile.bundledAssets && basename != p.runtimeProfile.runtimeFile && !basename.endsWith(".au")) return basename
        return p.parameters.entries.firstOrNull { (key, value) ->
            value == ref || ((key.startsWith("filename_se_") || key.startsWith("filename_fx_")) &&
                ref.substringAfterLast('.').lowercase() in setOf("au", "wav", "mp3", "ogg") &&
                value.substringBeforeLast('.') == ref.substringBeforeLast('.'))
        }?.key?.let { key -> ConstructionParameters.find(key)?.defaultValue }?.let { name -> if (name.endsWith(".au")) name.substringBeforeLast('.') + ".wav" else name }?.takeIf { it in p.runtimeProfile.bundledAssets }
    }
    fun repairWithStandard() {
        val before = mutable.value.workspace ?: return; val name = repairStandardName() ?: return; val ref = mutable.value.assetRepair.reference
        val token = ImportCancellation(); repairCancellation = token
        repairJob = viewModelScope.launch {
            try { val repaired = app.storage { val hash = app.assets.open(before.project.runtimeProfile.assetPath(name)).use { ProjectArchive.sha256(it) }; AssetRepair.standard(before.project, ref, name, hash) }; commitRepair(before, repaired, token) }
            catch (e: Exception) { if (e is CancellationException) return@launch; mutable.value = mutable.value.copy(assetRepair = mutable.value.assetRepair.copy(error = e.message, working = false)) }
        }
    }
    private suspend fun commitRepair(before: Workspace, repaired: RepairedAsset, token: ImportCancellation) {
        token.check(); require(mutable.value.workspace == before) { "作品が変わったため、修復をやり直してください" }
        val updated = before.copy(project = repaired.project)
        app.storage {
            token.check(); var target: File? = null
            try {
                val key = repaired.key
                if (key != null) {
                    target = SpriteFiles.asset(app, repaired.project, key)
                    val atomic = AtomicFile(target); val stream = atomic.startWrite()
                    try { stream.write(repaired.bytes!!); atomic.finishWrite(stream) } catch (e: Exception) { atomic.failWrite(stream); throw e }
                    validateRemoteAsset(target, repaired.format!!)
                }
                token.check(); repo.save(updated)
            } catch (e: Exception) { target?.delete(); throw e }
        }
        mutable.value = mutable.value.copy(workspace = updated, assetRepair = mutable.value.assetRepair.copy(working = false, notice = "素材の参照を更新し、変更履歴を保存しました"), saveStatus = "保存済み")
        loadSprites(updated.project); refresh(); deriveAnalysis()
        if (mutable.value.publish.visible) previewPublish(updated.project.id)
    }
    fun discardImportRecovery() = task { app.storage { recoveryStore.clear() }; mutable.value = mutable.value.copy(importRecovery = null) }
    fun resumeImportRecovery() {
        val recovery = mutable.value.importRecovery ?: return
        mutable.value = mutable.value.copy(remoteImport = RemoteImportState(visible = true, url = recovery.originalUrl, frameParent = recovery.frameParent, frameDepth = recovery.frameDepth, resumedIdentity = recovery.selectedIdentity))
        analyzeRemoteImport()
    }
    fun analyzeFrame(url: String) {
        val state = mutable.value.remoteImport; val result = state.result ?: return
        if (state.working || state.frameDepth != 0 || url !in result.frames) return
        mutable.value = mutable.value.copy(remoteImport = RemoteImportState(visible = true, url = url, frameParent = result.finalUrl, frameDepth = 1))
        analyzeRemoteImport()
    }
    private suspend fun rememberImport(stage: String, result: RemoteImportResult? = mutable.value.remoteImport.result) {
        val current = mutable.value.remoteImport
        val selected = result?.candidates?.getOrNull(current.selected)
        val recovery = ImportRecovery(current.url, result?.finalUrl, selected?.game?.let(ImportRecovery::identity) ?: current.resumedIdentity,
            result?.resources ?: JsonArray(emptyList()), stage, result?.warnings.orEmpty(), System.currentTimeMillis(), current.frameParent, current.frameDepth,
            JsonArray(result?.candidates.orEmpty().map { candidate -> buildJsonObject { put("identity",ImportRecovery.identity(candidate.game)); put("stages",candidate.project?.stages?.size ?: 0); put("status",candidate.game.status.name) } }))
        app.storage { recoveryStore.save(recovery) }; mutable.value = mutable.value.copy(importRecovery = recovery)
    }
    fun openRemoteImport() { mutable.value = mutable.value.copy(remoteImport = mutable.value.remoteImport.copy(visible = true)) }
    fun remoteUrl(url: String) { if (!mutable.value.remoteImport.working) mutable.value = mutable.value.copy(remoteImport = RemoteImportState(visible = true, url = url.take(4096))) }
    fun selectRemoteCandidate(index: Int) { mutable.value = mutable.value.copy(remoteImport = mutable.value.remoteImport.copy(selected = index)); task { if (mutable.value.remoteImport.result != null) rememberImport("Preview") } }
    fun cancelRemoteImport(close: Boolean = false) {
        remoteGeneration++; remoteCancellation?.cancel(); remoteJob?.cancel()
        mutable.value = mutable.value.copy(remoteImport = mutable.value.remoteImport.copy(working = false, progress = "中止しました", visible = !close, result = if (close) null else mutable.value.remoteImport.result))
        if (close) discardImportRecovery()
    }
    private fun remoteCoordinator(): RemoteImportCoordinator {
        val hashes = OriginalRuntimeCompatibilityValidator.standardAssets.filter { it != "CanvasMasao.js" && !it.endsWith(".au") }.mapNotNull { name ->
            runCatching { app.assets.open("masao/$name").use { name to ProjectArchive.sha256(it) } }.getOrNull()
        }.toMap()
        val v28Hashes = RuntimeProfiles.v28.bundledAssets.filter { it.endsWith(".gif") }.associateWith { name ->
            app.assets.open(RuntimeProfiles.v28.assetPath(name)).use(ProjectArchive::sha256)
        }
        return RemoteImportCoordinator(app.importTransportForTests ?: PublicImportTransport(), hashes, familyBundledHashes = mapOf(RuntimeFamily.FX to hashes, RuntimeFamily.V28 to v28Hashes))
    }
    fun analyzeRemoteImport() {
        if (mutable.value.remoteImport.working) return
        val url = mutable.value.remoteImport.url; val generation = ++remoteGeneration; val cancellation = ImportCancellation(); remoteCancellation = cancellation
        mutable.value = mutable.value.copy(remoteImport = mutable.value.remoteImport.copy(working = true, result = null, error = null, progress = "解析を開始しています"))
        remoteJob = viewModelScope.launch {
            try {
                rememberImport("Fetching", null)
                val result = withContext(Dispatchers.IO) { remoteCoordinator().analyze(url, cancellation) { message ->
                    if (generation == remoteGeneration) mutable.update { it.copy(remoteImport = it.remoteImport.copy(progress = message)) }
                } }
                if (generation == remoteGeneration) {
                    val identity = mutable.value.remoteImport.resumedIdentity
                    val selected = result.candidates.indexOfFirst { ImportRecovery.identity(it.game) == identity }.coerceAtLeast(0)
                    mutable.value = mutable.value.copy(remoteImport = mutable.value.remoteImport.copy(result = result, selected = selected, progress = "解析結果を保存しています"))
                    rememberImport("Preview", result)
                    if (generation == remoteGeneration) mutable.value = mutable.value.copy(remoteImport = mutable.value.remoteImport.copy(working = false, progress = "解析が完了しました"))
                }
            } catch (e: Exception) {
                if (e is CancellationException || e is java.util.concurrent.CancellationException) return@launch
                if (generation == remoteGeneration) { mutable.value = mutable.value.copy(remoteImport = mutable.value.remoteImport.copy(working = false, error = e.message ?: e.toString(), progress = "解析に失敗しました")); runCatching { rememberImport("Failed", null) } }
            }
        }
    }
    private fun validateRemoteAsset(file: File, format: String) {
        require(file.length() <= 8 * 1024 * 1024 && ImportedAssetFormats.detect(file.readBytes()) == format) { "素材の形式が不正です" }
        if (format in setOf("png", "gif", "jpg", "webp")) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(file.path, bounds)
            require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096 && bounds.outWidth.toLong() * bounds.outHeight <= 4_000_000) { "素材画像は4096px以下・400万画素以下にしてください" }
        }
    }
    fun commitRemoteImport(allowWarnings: Boolean, family: RuntimeFamily? = mutable.value.remoteImport.result?.candidates?.getOrNull(mutable.value.remoteImport.selected)?.detection?.family) {
        val current = mutable.value.remoteImport; val result = current.result ?: return
        if (current.working) return
        val generation = ++remoteGeneration; val cancellation = ImportCancellation(); remoteCancellation = cancellation
        mutable.value = mutable.value.copy(remoteImport = current.copy(working = true, progress = "素材と作品を保存しています", error = null))
        remoteJob = viewModelScope.launch {
            try {
                val prepared = withContext(Dispatchers.Default) { remoteCoordinator().prepare(result, current.selected, allowWarnings, family).let { initial ->
                    if (current.frameParent == null) initial else initial.copy(workspace = initial.workspace.copy(project = initial.workspace.project.copy(provenance = JsonObject(initial.workspace.project.provenance.orEmpty() + mapOf("frameParent" to JsonPrimitive(current.frameParent), "frameDepth" to JsonPrimitive(current.frameDepth))))))
                } }
                val workspace = app.storage { importTransaction.commit(prepared, cancellation, ::validateRemoteAsset) }
                if (generation == remoteGeneration) {
                    app.storage { recoveryStore.clear() }
                    mutable.value = mutable.value.copy(remoteImport = RemoteImportState())
                    mutable.value = mutable.value.copy(importRecovery = null)
                    refresh(); show(workspace)
                }
            } catch (e: Exception) {
                if (e is CancellationException || e is java.util.concurrent.CancellationException) return@launch
                if (generation == remoteGeneration) mutable.value = mutable.value.copy(remoteImport = mutable.value.remoteImport.copy(working = false, error = e.message ?: e.toString(), progress = "保存に失敗しました"))
            }
        }
    }

    fun import(uri: Uri) = task {
        val archive = app.storage { app.contentResolver.openInputStream(uri)?.buffered()?.use { input -> input.mark(4); val first = input.read(); val second = input.read(); input.reset(); first == 80 && second == 75 } ?: error("ファイルを開けません") }
        if (archive) { importArchive(uri); return@task }
        val preview = app.storage {
            val text = app.contentResolver.openInputStream(uri)?.use { input ->
                ImportCharset.decode(input.readBounded(16 * 1024 * 1024)).text
            } ?: error("ファイルを開けません")
            RuntimeImports.inspect(text, displayName(uri).substringBeforeLast('.').take(160))
        }
        if (preview.detection.family == null) { mutable.value = mutable.value.copy(localImport = preview); return@task }
        saveLocalImport(RuntimeImports.accept(preview))
    }
    fun dismissLocalImport() { mutable.value = mutable.value.copy(localImport = null) }
    fun acceptLocalImport(family: RuntimeFamily) = task {
        val preview = mutable.value.localImport ?: return@task
        saveLocalImport(RuntimeImports.accept(preview, family)); dismissLocalImport()
    }
    private suspend fun saveLocalImport(project: MasaoProject) {
        val workspace = Workspace(project, EditorSession(camera = Camera(y = (project.stages[0].height - 10).coerceAtLeast(0).toFloat()),
            layer = project.stages[0].layers.indexOfFirst { it.kind == LayerKind.MAIN }))
        app.storage { repo.save(workspace) }; refresh(); show(workspace)
    }
    fun export(id: String, uri: Uri, html: Boolean) = task {
        val current = mutable.value.workspace?.takeIf { it.project.id == id }
        app.storage {
            val project = current?.project ?: repo.load(id).workspace.project
            val keys = assets.listFiles().orEmpty().filter { it.name.startsWith("$id-") && it.isFile }.map { it.name.removePrefix("$id-").substringBeforeLast('.') }.toSet()
            val text = if (html) RuntimeExport.html(project, keys) else RuntimeExport.json(project, keys)
            app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("出力先を開けません")
        }
        mutable.value = mutable.value.copy(error = "出力しました。HTMLで遊ぶ場合は${mutable.value.workspace?.project?.runtimeProfile?.runtimeFile ?: "CanvasMasao.js"}と参照画像を同じフォルダに配置してください。画像はこの出力に含まれません。")
    }
    fun previewExport(id: String, html: Boolean) = task {
        val p = mutable.value.workspace?.project?.takeIf { it.id == id } ?: app.storage { repo.load(id).workspace.project }
        val report = app.storage {
            val keys = assets.listFiles().orEmpty().filter { it.name.startsWith("$id-") && it.isFile }.map { it.name.removePrefix("$id-").substringBeforeLast('.') }.toSet()
            OriginalRuntimeCompatibilityValidator.inspect(p, keys)
        }
        mutable.value = mutable.value.copy(exportPreview = ExportPreview(id, html, report))
    }
    fun dismissExportPreview() { mutable.value = mutable.value.copy(exportPreview = null) }
    fun navigateCompatibility(id: String, finding: CompatibilityFinding) = task {
        dismissExportPreview()
        if (mutable.value.workspace?.project?.id != id) show(app.storage { repo.load(id).workspace })
        finding.stage?.let(::switchStage); finding.layer?.let(::switchLayer)
        finding.cell?.let { cell -> camera(Camera((cell.x - 2).coerceAtLeast(0).toFloat(), (cell.y - 2).coerceAtLeast(0).toFloat())); inspect(cell) }
        mutable.value = mutable.value.copy(focusedParameter = finding.parameter)
    }
    private fun displayName(uri: Uri): String = if (uri.scheme == "file") uri.lastPathSegment ?: "読み込んだステージ" else app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: "読み込んだステージ"
    fun resetLayerSprite() {
        val w = mutable.value.workspace ?: return
        ImageResets.layer(w.project, w.session.stage, w.session.layer)?.let(::execute)
    }
    fun resetBackgroundImages() {
        val w = mutable.value.workspace ?: return
        ImageResets.background(w.project)?.let(::execute)
    }
    fun importSprite(uri: Uri) = task {
        val snapshot = mutable.value.workspace ?: return@task
        val s = snapshot.session; val layer = snapshot.project.stages[s.stage].layers[s.layer]
        val key = UUID.randomUUID().toString() // Immutable files also preserve image-reset Undo.
        val name = app.storage {
            val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBounded(8 * 1024 * 1024) } ?: error("画像を開けません")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val expected = if (layer.kind == LayerKind.MAIN) 320 else 512
            require(bounds.outWidth == expected && bounds.outHeight in 32..2048 && bounds.outHeight % 32 == 0) { "幅${expected}px、32px刻みの高さ（2048px以下）の画像を選んでください" }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("画像形式を読めません")
            val target = AtomicFile(File(assets, "${snapshot.project.id}-$key.png"))
            val stream = target.startWrite()
            try { require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)); target.finishWrite(stream) }
            catch (e: Exception) { target.failWrite(stream); throw e }
            bitmap.recycle(); displayName(uri)
        }
        // Do not overwrite edits made while the document picker was open.
        val current = mutable.value.workspace ?: return@task
        if (current.project.id == snapshot.project.id) {
            val target = current.project.stages[s.stage].layers[s.layer]
            execute(EditCommand.Images(listOf(LayerImageChange(s.stage, s.layer, LayerImageReference.from(target),
                LayerImageReference(key, JsonPrimitive(name), false)))))
        }
    }
    fun exportArchive(id: String, uri: Uri) = task {
        val snapshot = mutable.value.workspace?.takeIf { it.project.id == id } ?: app.storage { repo.load(id).workspace }
        app.storage {
            val files = assets.listFiles().orEmpty().filter { it.name.startsWith("$id-") && it.extension in ImportedAssetFormats.mimeTypes }.associateBy { it.name.removePrefix("$id-") }
            app.contentResolver.openOutputStream(uri, "wt")?.use { ProjectArchive.write(snapshot, files, it) } ?: error("出力先を開けません")
        }
        mutable.value = mutable.value.copy(error = "素材込みのProject Archiveを出力しました")
    }
    fun importArchive(uri: Uri) = task {
        val restored = app.storage {
            val staging = File(app.cacheDir, "archive-${UUID.randomUUID()}").apply { require(mkdirs()) }
            val written = mutableListOf<File>()
            var newId: String? = null
            try {
                val archive = app.contentResolver.openInputStream(uri)?.use { ProjectArchive.read(it, staging) } ?: error("Archiveを開けません")
                val workspace = archive.workspace.copy(project = archive.workspace.project.copy(id = UUID.randomUUID().toString()))
                newId = workspace.project.id
                archive.assets.forEach { (name, file) ->
                    val target = File(assets, "${workspace.project.id}-$name")
                    require(!target.exists()); file.copyTo(target); written.add(target)
                    validateRemoteAsset(target, target.extension)
                }
                repo.save(workspace); workspace
            } catch (e: Exception) { newId?.let { runCatching { repo.delete(it) } }; written.forEach { it.delete() }; throw e }
            finally { staging.walkBottomUp().forEach { it.delete() } }
        }
        refresh(); show(restored)
    }
    fun importProjectImage(uri: Uri) = task {
        val w = mutable.value.workspace ?: return@task
        val key = UUID.randomUUID().toString()
        val name = app.storage {
            val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBounded(16 * 1024 * 1024) } ?: error("画像を開けません")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096 && bounds.outWidth.toLong() * bounds.outHeight <= 4_000_000)
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("画像を読めません")
            File(assets, "${w.project.id}-$key.png").outputStream().use { require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }; bitmap.recycle()
            displayName(uri).take(256)
        }
        if (mutable.value.workspace?.project?.id == w.project.id) update({ it.copy(project = it.project.copy(localAssets = it.project.localAssets + (name to key))) }, true)
    }
}

private fun InputStream.readBounded(limit: Int): ByteArray {
    val output = ByteArrayOutputStream(); val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer); if (count < 0) break
        require(output.size().toLong() + count <= limit) { "ファイルサイズが上限を超えています" }
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}





