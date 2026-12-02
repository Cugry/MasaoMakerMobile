package jp.masaomaker

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Trace
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import jp.masaomaker.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

/** Compiled exclusively into the isolated, profileable benchmark target. */
internal object BenchmarkFixtures {
    const val LARGE = "benchmark-large"
    const val PLAY = "benchmark-play"
    const val SOURCE = "benchmark-source"
    fun family(family: RuntimeFamily): MasaoProject {
        val id = "benchmark-family-${family.name.lowercase()}"
        val p = MasaoProject.blank("Benchmark ${family.label}", runtimeFamily = family).copy(id = id, lineageId = id)
        return p.replaceLayer(0, 0, p.stages[0].layers[0].copy(rows = List(30) { y -> List(180) { x ->
            when { y == 29 -> TileCode.Number(97); x == 2 && y == 28 -> TileCode.Number(65); else -> EMPTY }
        } }))
    }
    fun play(): MasaoProject {
        val p = MasaoProject.blank("Benchmark Play", 30, 20).copy(id = PLAY, lineageId = PLAY)
        val layer = p.stages[0].layers[0]
        return p.replaceLayer(0, 0, layer.copy(rows = layer.rows.mapIndexed { y, row -> row.mapIndexed { x, tile ->
            when { y == 19 -> TileCode.Number(97); x == 2 && y == 18 -> TileCode.Number(65); else -> tile }
        } }))
    }
    fun prepare(context: Context, fixture: String) {
        val repository = ProjectRepository(File(context.filesDir, "projects"))
        RuntimeFamily.entries.forEach { f -> val p = family(f); if (!repository.exists(p.id)) repository.save(Workspace(p)) }
        if (!repository.exists(PLAY)) repository.save(Workspace(play()))
        if (!repository.exists(LARGE)) {
            val main = List(200) { y -> List(1000) { x -> TileCode.Number(when { y == 199 -> 97; y == 198 && x == 2 -> 65; y % 10 == 0 && x % 11 < 5 -> 100; else -> 0 }) } }
            val background = List(200) { y -> List(1000) { x -> TileCode.Number((x + y) % 256) } }
            val p = MasaoProject(id = LARGE, lineageId = LARGE, title = "Benchmark 400000 cells", stages = listOf(Stage(1000, 200, listOf(MapLayer(LayerKind.MAIN, main), MapLayer(LayerKind.MAPCHIP, background)))),
                parameters = mapOf("filename_pattern" to "pattern.gif", "filename_mapchip" to "mapchip.gif", "layer_mode" to "2", "stage_max" to "1"))
            repository.save(Workspace(p))
        }
        if(fixture == "library") repeat(100) { i ->
            val id = "benchmark-library-$i"
            if(!repository.exists(id)) repository.save(Workspace(play().copy(id = id, lineageId = id, title = "Library fixture $i")))
        }
        context.getSharedPreferences("editor", 0).edit().apply { if(fixture == "library") remove("lastProject") else putString("lastProject", when (fixture) { "large" -> LARGE; "fx-family" -> family(RuntimeFamily.FX).id; "v28-family" -> family(RuntimeFamily.V28).id; else -> PLAY }) }.commit()
    }
}
class BenchmarkSetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); val text = TextView(this).apply { text = "Preparing benchmark fixture" }; setContentView(text)
        Thread {
            try { BenchmarkFixtures.prepare(this, intent.getStringExtra("fixture") ?: "library"); runOnUiThread { text.text = "BENCHMARK_PREPARED" } }
            catch(e: Exception) { runOnUiThread { text.text = "BENCHMARK_ERROR ${e.message}" } }
        }.start()
    }
}
class BenchmarkActivity : MainActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); BenchmarkBridge.model = ViewModelProvider(this)[EditorViewModel::class.java] }
    override fun onDestroy() { BenchmarkBridge.model = null; super.onDestroy() }
}
internal object BenchmarkBridge {
    var model: EditorViewModel? = null
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var publish: Pair<WebPublish, PublishPlan>? = null
    private var archive: File? = null
    private var receiverProject: MasaoProject? = null
    private var archivePreview: AnalysisImportPreview? = null
    private var archiveWork: File? = null
    private var remoteServer: FixtureHttpServer? = null
    private var coordinator: RemoteImportCoordinator? = null
    private var remoteProjectId: String? = null
    private suspend fun await(model: EditorViewModel, condition: (AppState) -> Boolean) = withTimeout(60_000) {
        model.state.first { s -> require(s.error == null) { s.error.orEmpty() }; require(s.runtime?.failures?.isEmpty() != false) { s.runtime?.failures.toString() }; condition(s) }
    }
    private suspend fun open(model: EditorViewModel, id: String) { model.open(id); await(model) { !it.loading && it.workspace?.project?.id == id && !it.analysis.deriving } }
    private fun source(app: MakerApplication) = app.traceRepository.list(BenchmarkFixtures.PLAY).sessions.first { it.id == BenchmarkFixtures.SOURCE }
    suspend fun command(app: MakerApplication, command: String): JsonObject {
        val model = model ?: error("BenchmarkActivity must be running")
        if(command.startsWith("pan-")) {
            val index = command.substringAfterLast('-').toInt(); require(index in 1..3)
            if(command.startsWith("pan-start-")) Trace.beginAsyncSection("Pan$index", index) else Trace.endAsyncSection("Pan$index", index)
            return buildJsonObject { put("marker", command) }
        }
        if(command.startsWith("prepare-")) {
            when(command) {
                "prepare-family-play" -> { model.stopPlay(); await(model) { it.runtime == null }; model.telemetry(false) }
                "prepare-publish" -> withContext(Dispatchers.IO) { if(publish == null) { val p = BenchmarkFixtures.play(); val tool = AndroidPublish(app).tool(p); publish = tool to tool.preview(p, generatedAt = 0) } }
                "prepare-archive" -> withContext(Dispatchers.IO) {
                    val work = File(app.cacheDir, "benchmark-analysis").apply { mkdirs() }; work.listFiles().orEmpty().forEach { if(it.isFile) it.delete() }
                    val p = BenchmarkFixtures.play(); archive = AnalysisArchive.write(AnalysisIdentity.capture(p, RuntimeGateway(app).assetIdentity(p)), listOf(source(app)), File(work, "source.masao-analysis"))
                }
                "prepare-import" -> withContext(Dispatchers.IO) {
                    val p = BenchmarkFixtures.play().copy(id = "benchmark-import-target"); app.traceRepository.deleteProject(p.id); receiverProject = p
                    archiveWork?.walkBottomUp()?.forEach { it.delete() }
                    val work = File(app.cacheDir, "benchmark-import-${UUID.randomUUID()}").apply { mkdir() }; archiveWork = work
                    val b = AnalysisArchive.read(archive ?: error("prepare-archive first"), File(work, "staging").apply { mkdir() })
                    archivePreview = AnalysisArchive.preview(b, AnalysisIdentity.capture(p, RuntimeGateway(app).assetIdentity(p)), emptyList(), app.traceRepository.usage(p.id), work)
                }
                "prepare-remote" -> withContext(Dispatchers.IO) {
                    remoteProjectId?.let { id -> ProjectRepository(File(app.filesDir, "projects")).delete(id); File(app.filesDir, "sprites").listFiles().orEmpty().filter { it.name.startsWith("$id-") }.forEach { it.delete() } }
                    remoteProjectId = null; remoteServer?.close(); remoteServer = FixtureHttpServer(app); coordinator = RemoteImportCoordinator(remoteServer!!.transport)
                }
                "prepare-validate" -> withContext(Dispatchers.IO) { val root = File(app.cacheDir, "benchmark-validate"); if(root.exists()) root.walkBottomUp().forEach { it.delete() }; check(root.mkdir()) }
                "prepare-pan" -> { model.analysis { it.copy(inspectMode = true) }; model.camera(Camera()); await(model) { it.analysis.inspectMode }; delay(250) }
                "prepare-play", "prepare-cf" -> {
                    model.stopPlay(); await(model) { it.runtime == null }
                    withContext(Dispatchers.IO) {
                        ProjectRepository(File(app.filesDir, "projects")).save(Workspace(BenchmarkFixtures.play()))
                        app.traceRepository.list(BenchmarkFixtures.PLAY).sessions.filter { it.id != BenchmarkFixtures.SOURCE }.forEach { app.traceRepository.delete(BenchmarkFixtures.PLAY, it.id) }
                    }
                    open(model, BenchmarkFixtures.PLAY)
                    if(command == "prepare-cf") { model.execute(EditCommand.Tiles(0, 0, listOf(CellChange(Cell(25, 10), EMPTY, TileCode.Number(97))))); await(model) { it.workspace!!.project.stages[0].layers[0].rows[10][25] == TileCode.Number(97) } }
                }
                else -> error("Unknown prepare command")
            }
            return buildJsonObject { put("prepared", command) }
        }
        val cookie = command.hashCode(); Trace.beginAsyncSection("Scenario.$command", cookie)
        val began = System.nanoTime()
        val details = try {
            when(command) {
                "publish-family" -> withContext(Dispatchers.IO) {
                    val p = model.state.value.workspace!!.project; val tool = AndroidPublish(app).tool(p); val plan = tool.preview(p, generatedAt = 0)
                    val root = File(app.cacheDir,"benchmark-family-publish").apply { mkdirs() }; val file = File(root,"${p.runtimeFamily.name}.zip")
                    val result = tool.generate(plan,file)
                    buildJsonObject { put("family",p.runtimeFamily.name); put("bytes",result.bytes); put("status",plan.status.name);put("timings",JsonObject(result.timingsMs.mapValues { JsonPrimitive(it.value) })) }
                }
                "play-family" -> {
                    model.telemetry(false); model.play(); val ready = await(model) { it.runtime?.ready == true }; val launch = ready.runtime!!.launchMs
                    delay(1500); model.stopPlay(); await(model) { it.runtime == null }
                    buildJsonObject { put("family",model.state.value.workspace!!.project.runtimeFamily.name);put("launchMs",launch ?: -1) }
                }
                "open-large" -> { open(model, BenchmarkFixtures.LARGE); JsonObject(emptyMap()) }
                "record-baseline" -> {
                    // Each scenario starts from a fresh observed source, never a prior CF/child result.
                    model.stopPlay(); await(model) { it.runtime == null }
                    withContext(Dispatchers.IO) {
                        ProjectRepository(File(app.filesDir, "projects")).save(Workspace(BenchmarkFixtures.play()))
                        app.traceRepository.deleteProject(BenchmarkFixtures.PLAY)
                    }
                    open(model, BenchmarkFixtures.PLAY); model.telemetry(true); model.play(); await(model) { it.runtime?.ready == true }; delay(4000)
                    model.stopPlay(); await(model) { it.runtime == null && it.analysis.sessions.any { s -> s.replayCapability == ReplayCapability.FullInput && s.samples.size > 20 } }
                    withContext(Dispatchers.IO) { val recorded = app.traceRepository.list(BenchmarkFixtures.PLAY).sessions.first { it.replayCapability == ReplayCapability.FullInput && it.samples.size > 20 }
                        app.traceRepository.save(recorded.copy(id = BenchmarkFixtures.SOURCE)); app.traceRepository.list(BenchmarkFixtures.PLAY).sessions.filter { it.id != BenchmarkFixtures.SOURCE }.forEach { app.traceRepository.delete(BenchmarkFixtures.PLAY, it.id) }
                        buildJsonObject { put("samples", recorded.samples.size); put("durationMs", recorded.durationMs); put("inputs", recorded.inputs!!.events.size) }
                    }
                }
                "publish" -> withContext(Dispatchers.IO) {
                    val (tool, plan) = publish ?: error("prepare-publish first"); val root = File(app.cacheDir, "benchmark-publish").apply { mkdirs() }
                    val file = File(root, "measured.zip"); file.delete(); val result = tool.generate(plan, file)
                    buildJsonObject { put("bytes", file.length()); put("sha256", result.sha256); put("status", plan.status.name); put("timings", JsonObject(result.timingsMs.mapValues { JsonPrimitive(it.value) })) }
                }
                "publish-preview" -> withContext(Dispatchers.IO) {
                    val p = BenchmarkFixtures.play(); val plan = AndroidPublish(app).tool(p).preview(p, generatedAt = 0)
                    buildJsonObject { put("status", plan.status.name); put("files", plan.files.size) }
                }
                "archive-export" -> withContext(Dispatchers.IO) {
                    val root = File(app.cacheDir, "benchmark-analysis").apply { mkdirs() }; val file = File(root, "measured.masao-analysis"); file.delete()
                    val p = BenchmarkFixtures.play(); AnalysisArchive.write(AnalysisIdentity.capture(p, RuntimeGateway(app).assetIdentity(p)), listOf(source(app)), file)
                    buildJsonObject { put("bytes", file.length()) }
                }
                "portable-export" -> withContext(Dispatchers.IO) {
                    val root = File(app.getExternalFilesDir(null), "phase9-portable").apply { mkdirs() }
                    val p = BenchmarkFixtures.play(); val sessions = app.traceRepository.list(p.id).sessions.filter { it.id == BenchmarkFixtures.SOURCE || it.counterfactual != null }.take(10)
                    val projectArchive = File(root, "source.masao-project"); projectArchive.outputStream().use { ProjectArchive.write(Workspace(p), emptyMap(), it) }
                    val analysisArchive = File(root, "source.masao-analysis"); analysisArchive.delete()
                    AnalysisArchive.write(AnalysisIdentity.capture(p, RuntimeGateway(app).assetIdentity(p)), sessions, analysisArchive)
                    val json = RuntimeExport.json(p); val html = RuntimeExport.html(p); File(root, "source.json").writeText(json); File(root, "source.html").writeText(html)
                    val info = buildJsonObject { put("sourceProjectId", p.id); put("lineageId", p.lineageId); put("sourceTrace", BenchmarkFixtures.SOURCE)
                        put("runtimeHash", WebPublish.RUNTIME_HASH); put("jsonHash", json.byteInputStream().use(ProjectArchive::sha256)); put("htmlHash", html.byteInputStream().use(ProjectArchive::sha256))
                        put("sessions", sessions.size); put("samples", sessions.sumOf { it.samples.size }); put("durationMs", source(app).durationMs) }
                    File(root, "source-info.json").writeText(info.toString()); info
                }
                "archive-validate" -> withContext(Dispatchers.IO) {
                    val root = File(app.cacheDir, "benchmark-validate")
                    val b = AnalysisArchive.read(archive ?: error("prepare-archive first"), root); buildJsonObject { put("sessions", b.sessions.size); put("bytes", b.bytes) }
                }
                "archive-import" -> withContext(Dispatchers.IO) {
                    val p = receiverProject ?: error("prepare-import first"); val ids = AnalysisArchive.import(archivePreview!!, AnalysisIdentity.capture(p, RuntimeGateway(app).assetIdentity(p)), app.traceRepository, archivePreview!!.bundle.sessions.map { it.id }.toSet())
                    buildJsonObject { put("sessions", ids.size) }
                }
                "remote" -> withContext(Dispatchers.IO) {
                    val coordinator = coordinator ?: error("prepare-remote first")
                    val result = coordinator.analyze("http://benchmark.example/fixture.html")
                    val prepared = coordinator.prepare(result, 0, true)
                    val repo = ProjectRepository(File(app.filesDir, "projects")); val tx = RemoteImportTransaction(File(app.filesDir, "benchmark-remote"), File(app.filesDir, "sprites"), repo)
                    tx.commit(prepared, validate = { file, format -> if(format in setOf("gif", "png", "jpg", "webp")) { val image = BitmapFactory.decodeFile(file.path) ?: error("invalid fixture image"); require(image.width <= 4096 && image.height <= 4096); image.recycle() } })
                    remoteProjectId = prepared.workspace.project.id
                    buildJsonObject { put("fetchedBytes", result.fetchedBytes); put("charset", result.charset); put("candidates", result.candidates.size) }
                }
                "play-normal", "play-record" -> {
                    model.telemetry(command == "play-record"); model.play(); await(model) { it.runtime?.ready == true }; delay(3000); model.stopPlay(); await(model) { it.runtime == null }; JsonObject(emptyMap())
                }
                "play-exact" -> {
                    val s = withContext(Dispatchers.IO) { source(app) }; model.replayTrace(s.id, minOf(3000, s.durationMs)); val state = await(model) { it.runtime?.replay?.phase in setOf(ReplayPhase.HandedOff, ReplayPhase.Diverged) }
                    val replay = state.runtime!!.replay!!; require(replay.phase == ReplayPhase.HandedOff && replay.fidelity == FidelityResult.Exact) { replay.toString() }
                    model.stopPlay(); await(model) { it.runtime == null }; buildJsonObject { put("checks", replay.checks); put("fidelity", replay.fidelity.name) }
                }
                "play-cf" -> {
                    model.previewCounterfactual(BenchmarkFixtures.SOURCE, 3000); await(model) { it.counterfactualPrompt != null }; model.startCounterfactual(CounterfactualPolicy.Continue)
                    val state = await(model) { it.runtime?.replay?.counterfactual != null && it.runtime?.replay?.phase != ReplayPhase.Replaying }
                    val result = state.runtime!!.replay!!.counterfactual!!; model.stopPlay(); await(model) { it.runtime == null }
                    buildJsonObject { put("checks", result.checks); put("outcome", result.currentOutcome); put("compareCpuMs", result.comparisonCpuMs); put("compareMaxMs", result.maxComparisonMs) }
                }
                else -> error("Unknown benchmark command: $command")
            }
        } finally { Trace.endAsyncSection("Scenario.$command", cookie) }
        return buildJsonObject { put("command", command); put("durationNs", System.nanoTime() - began); put("details", details) }
    }
}
class BenchmarkControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync(); val command = intent.getStringExtra("command") ?: ""
        BenchmarkBridge.scope.launch {
            try {
                val result = BenchmarkBridge.command(context.applicationContext as MakerApplication, command)
                val root = File(context.getExternalFilesDir(null), "benchmark-results").apply { mkdirs() }
                withContext(Dispatchers.IO) { File(root, "${System.currentTimeMillis()}-$command.json").writeText(result.toString()) }
                pending.resultCode = 0; pending.resultData = "OK $command"
            } catch(e: Exception) { pending.resultCode = 1; pending.resultData = "ERROR ${e.message}" }
            finally { pending.finish() }
        }
    }
}
/** Actual bounded loopback HTTP, with a benchmark-only route. Production public-address policy is unchanged. */
private class FixtureHttpServer(context: Context) : AutoCloseable {
    private val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
    @Volatile private var closed = false
    private val project = BenchmarkFixtures.play().copy(parameters = BenchmarkFixtures.play().parameters + ("filename_pattern" to "custom.gif"))
    private val pages = mapOf(
        "/fixture.html" to ("text/html; charset=Shift_JIS" to ("<html><title>性能測定</title><div id='game'></div><script src='CanvasMasao.js'></script><script>const data=" + MasaoAdapter.exportObject(project).toString() + ";new CanvasMasao.Game(data.params,'game',{'advanced-map':data['advanced-map']});</script></html>").toByteArray(java.nio.charset.Charset.forName("windows-31j"))),
        "/CanvasMasao.js" to ("text/javascript" to context.assets.open("masao/CanvasMasao.js").use { it.readBytes() }),
        "/custom.gif" to ("image/gif" to context.assets.open("masao/pattern.gif").use { it.readBytes() })
    )
    private val thread = Thread {
        while(!closed) try { server.accept().use { socket ->
            socket.soTimeout = 5000; val request = socket.getInputStream().bufferedReader().readLine().orEmpty().split(' ').getOrNull(1)
            val page = pages[request] ?: ("text/plain" to "missing".toByteArray())
            val status = if(request in pages) "200 OK" else "404 Not Found"
            socket.getOutputStream().apply { write("HTTP/1.1 $status\r\nContent-Type: ${page.first}\r\nContent-Length: ${page.second.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(page.second); flush() }
        } } catch(e: Exception) { if(!closed) android.util.Log.w("BenchmarkHTTP", e.message.orEmpty()) }
    }.apply { name = "BenchmarkFixtureHTTP"; isDaemon = true; start() }
    val transport = ImportTransport { url, limit, cancellation ->
        cancellation.check(); val uri = java.net.URI(url); require(uri.host == "benchmark.example")
        Socket(InetAddress.getLoopbackAddress(), server.localPort).use { socket ->
            socket.soTimeout = 5000; socket.getOutputStream().write("GET ${uri.rawPath} HTTP/1.1\r\nHost: benchmark.example\r\nConnection: close\r\n\r\n".toByteArray())
            val input = socket.getInputStream().buffered()
            fun line(): String { val out = java.io.ByteArrayOutputStream(); while(true) { val b = input.read(); require(b >= 0); if(b == 10) break; require(out.size() < 8192); if(b != 13) out.write(b) }; return out.toString("US-ASCII") }
            require(line().startsWith("HTTP/1.1 200")); val headers = linkedMapOf<String, String>()
            while(true) { val h = line(); if(h.isEmpty()) break; headers[h.substringBefore(':').lowercase()] = h.substringAfter(':').trim() }
            val size = headers.getValue("content-length").toInt(); require(size in 0..limit); val bytes = ByteArray(size); var read = 0
            while(read < size) { cancellation.check(); val n = input.read(bytes, read, size-read); require(n > 0); read += n }
            RemoteResource(url, url, bytes, headers["content-type"])
        }
    }
    override fun close() { closed = true; server.close(); thread.join(1000) }
}
