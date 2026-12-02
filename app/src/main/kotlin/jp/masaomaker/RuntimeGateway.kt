package jp.masaomaker

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.webkit.*
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import java.io.ByteArrayInputStream
import java.io.File

enum class RuntimeErrorKind { RUNTIME_ERROR, MISSING_ASSET, INVALID_DATA, UNSUPPORTED_FEATURE }
data class RuntimeFailure(val kind: RuntimeErrorKind, val detail: String)
class RuntimePlan(val html: String, val images: Map<String, File>, val telemetry: Boolean = false, val trace: TraceSession? = null, val replay: ReplayRequest? = null, val standardImages: Map<String, String> = emptyMap(), val runtimeFamily: RuntimeFamily = RuntimeFamily.FX)
data class RuntimeState(val plan: RuntimePlan? = null, val preparing: Boolean = false, val ready: Boolean = false,
    val failures: List<RuntimeFailure> = emptyList(), val launchMs: Long? = null, val start: Cell? = null,
    val stopping: TraceEnd? = null, val recorded: Int = 0, val recordingStopped: Boolean = false, val replay: ReplayState? = null)

/** The editor passes an immutable snapshot. No WebView or mutable game state enters EditorSession. */
class RuntimeGateway(private val context: Context) {
    fun assetIdentity(project: MasaoProject): String {
        val mapped=linkedMapOf<String,File>();val standard=linkedMapOf<String,String>()
        project.stages.forEachIndexed{si,stage->stage.layers.forEachIndexed{li,layer->
            val file=SpriteFiles.layer(context,project,si,li)
            if(layer.useDefaultSprite)standard["bundled-standard-$si-$li.gif"]=if(layer.kind==LayerKind.MAIN)"pattern.gif" else "mapchip.gif"
            else if(file.isFile)mapped["local-$si-$li.${file.extension}"]=file
        }}
        project.localAssets.forEach{(name,key)->mapped[name]=SpriteFiles.asset(context,project,key).also{require(it.isFile){"素材がありません: $name"}}}
        val hashes=mutableMapOf<File,String>()
        return GeometryRevision.hashText(mapped.toSortedMap().entries.joinToString("\n"){(name,file)->name+":"+hashes.getOrPut(file){file.inputStream().use{ProjectArchive.sha256(it)}}}+standard.toSortedMap().toString())
    }
    fun prepare(workspace: Workspace, start: Cell? = null, telemetry: Boolean = false, intervalMs: Int = 33, replay: ReplayRequest? = null): RuntimePlan {
        val p = if (start == null) workspace.project else PlayFromHere.prepare(workspace.project, workspace.session.stage, start).project
        val profile = p.runtimeProfile
        replay?.let { RuntimeIdentity.requireReplay(it.source, p); RuntimeIdentity.requireReplay(it.timeline, p) }
        val mapped = linkedMapOf<String, File>()
        val standardImages = linkedMapOf<String, String>()
        val stages = p.stages.mapIndexed { si, stage ->
            stage.copy(layers = stage.layers.mapIndexed { li, layer ->
                val file = SpriteFiles.layer(context, p, si, li)
                require(layer.useDefaultSprite || layer.editorAsset == null || file.isFile) { "レイヤー素材がありません: $si-$li" }
                if (layer.useDefaultSprite) {
                    val path = "bundled-standard-$si-$li.gif"
                    standardImages[path] = if (layer.kind == LayerKind.MAIN) "pattern.gif" else "mapchip.gif"
                    layer.copy(extra = JsonObject(layer.extra + ("src" to JsonPrimitive(path))))
                } else if (file.isFile) {
                    val path = "local-$si-$li.${file.extension}"; mapped[path] = file
                    layer.copy(extra = JsonObject(layer.extra + ("src" to JsonPrimitive(path))))
                } else layer
            })
        }
        p.localAssets.forEach { (name, key) -> mapped[name] = SpriteFiles.asset(context, p, key).also { require(it.isFile) { "Project画像がありません: $name" } } }
        val active = stages[workspace.session.stage]
        val parameters = p.parameters.toMutableMap()
        if (active.layers.any { it.kind == LayerKind.MAPCHIP }) parameters.putIfAbsent("layer_mode", "2")
        active.layers.forEach { layer ->
            val source = layer.extra["src"]?.jsonPrimitive?.content
            if (source in mapped || source in standardImages) parameters[if (layer.kind == LayerKind.MAIN) "filename_pattern" else "filename_mapchip"] = source!!
        }
        val prepared = p.copy(stages = stages, parameters = parameters)
        val runtimeData = RuntimeDocument.data(prepared, workspace.session.stage)
        val legacyReplay = replay != null && replay.source.executionContext?.get("runtimeFamily") == null
        val identity = if (telemetry || replay != null) { if (legacyReplay) GeometryRevision.hashText(GeometryRevision.canonical(runtimeData)) else profile.executionIdentity(runtimeData) } else null
        if (replay != null && replay.counterfactual == null) require(replay.source.runtimeIdentity == identity) { "記録時から実行データ・素材設定が変わっています" }
        val executionContext = if (telemetry) buildJsonObject {
            val keys = p.localAssets.values.toSet() + p.stages.flatMap { it.layers.mapNotNull { layer -> layer.editorAsset } }
            put("compatibility", OriginalRuntimeCompatibilityValidator.inspect(workspace.project, keys).status.name)
            put("runtimeHash", profile.runtimeHash); put("runtimeFamily", profile.family.name)
            put("assetsHash", assetIdentity(p))
        } else null
        val trace = if (telemetry) TraceSession(projectId = workspace.project.id, sourceModifiedAt = workspace.project.modifiedAt,
            startedAt = System.currentTimeMillis(), endedAt = null, launchMode = if (start == null) TraceLaunchMode.NormalPlay else TraceLaunchMode.PlayFromHere,
            stage = workspace.session.stage, start = start, widths = p.stages.map { it.width }.toIntArray(), heights = p.stages.map { it.height }.toIntArray(), intervalMs = intervalMs,
            revisions = GeometryRevision.capture(workspace.project), physicsContext = PhysicsContext.from(workspace.project), telemetryVersion = if (profile.feature(RuntimeFeature.ExactReplay) == Capability.Supported) 2 else 1,
            runtimeInfo = if (profile.family == RuntimeFamily.FX) "CanvasMasao v5.6.3 original" else "CanvasMasao_v28 v5.6.3 original",
            inputs = if (profile.feature(RuntimeFeature.ExactReplay) == Capability.Supported) InputTimeline() else null, replayParent = replay?.takeIf { it.counterfactual == null }?.let { ReplayParent(it.source.id, it.sourceTarget.timestamp, it.sourceTarget.frame) }, runtimeIdentity = identity,
            executionContext = executionContext, counterfactual = replay?.counterfactual?.let { buildJsonObject {
                put("sourceTrace", replay.source.id); put("sourceRevision", JsonArray(replay.source.revisions.map { JsonPrimitive(it.hash) })); put("currentRevision", JsonArray(it.eligibility.current.map { revision -> JsonPrimitive(revision.hash) })); put("policy", it.policy.name)
                put("lineage", "Current StageStart and replayed inputs are fully recorded; historical trace is a reference, not an Exact Replay prefix")
            } }) else null
        return RuntimePlan(profile.adapter.testHtml(runtimeData, telemetry, intervalMs, replay?.let { ReplayController(it).script() }.orEmpty()), mapped, telemetry, trace, replay, standardImages, profile.family)
    }

    @Suppress("SetJavaScriptEnabled")
    fun attach(view: WebView, plan: RuntimePlan, onTelemetry: ((String) -> Unit)? = null, onState: (Boolean, Long?, RuntimeFailure?) -> Unit) {
        val profile = RuntimeProfiles.get(plan.runtimeFamily)
        val started = SystemClock.elapsedRealtime()
        view.settings.apply {
            javaScriptEnabled = true; allowFileAccess = false; allowContentAccess = false
            domStorageEnabled = false; javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false); mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            blockNetworkLoads = false; cacheMode = WebSettings.LOAD_NO_CACHE
            // Test Play is launched by a native user action; allow the engine's existing resume call.
            mediaPlaybackRequiresUserGesture = false
        }
        // Consume native WebView long-click menus; ordinary pointer down/up still reach the game.
        view.setOnLongClickListener { true }
        view.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR)
                    onState(false, null, RuntimeFailure(RuntimeErrorKind.RUNTIME_ERROR, message.message().take(2000)))
                return true
            }
            override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
        }
        view.webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                collectors.remove(view)?.let(view::removeCallbacks); dead.add(view)
                onState(false, null, RuntimeFailure(RuntimeErrorKind.RUNTIME_ERROR, "WebView rendererが終了しました（crash=${detail.didCrash()}）"))
                return true
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.toString() != "https://masao.local/index.html"
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val uri = request.url
                if (uri.scheme != "https" || uri.host != "masao.local" || request.method != "GET") return denied()
                val name = uri.path?.removePrefix("/").orEmpty()
                if (name == "index.html") return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(plan.html.toByteArray(Charsets.UTF_8)))
                if (name == "favicon.ico") return denied()
                // Project image names must never replace the trusted executable.
                if (name == profile.runtimeFile) return WebResourceResponse("application/javascript", "UTF-8", context.assets.open(profile.assetPath(name)))
                if (name.endsWith(".js")) return denied()
                plan.standardImages[name]?.let { standard -> return WebResourceResponse("image/gif", null, context.assets.open(profile.assetPath(standard))) }
                val local = plan.images[name]
                if (local != null) return WebResourceResponse(ImportedAssetFormats.mimeTypes[local.extension] ?: "application/octet-stream", null, local.inputStream())
                StandardSounds.mimeType(name)?.takeIf { name in profile.bundledAssets }?.let { mime ->
                    try { return WebResourceResponse(mime, null, context.assets.open(profile.assetPath(name))) }
                    catch (_: java.io.IOException) { /* Report a missing bundled sound below. */ }
                }
                if (name in profile.bundledAssets && name.matches(Regex("[A-Za-z0-9_]+\\.(gif)"))) {
                    try { return WebResourceResponse(if (name.endsWith(".js")) "application/javascript" else "image/gif", null, context.assets.open(profile.assetPath(name))) }
                    catch (_: java.io.IOException) { /* Report the missing resource below. */ }
                }
                view.post { onState(false, null, RuntimeFailure(RuntimeErrorKind.MISSING_ASSET, "素材がありません: $name")) }
                return denied()
            }
            override fun onPageFinished(view: WebView, url: String) {
                view.requestFocus()
                val poll = object : Runnable {
                    override fun run() {
                        if (view.parent == null || view in dead) return
                        view.evaluateJavascript("JSON.stringify(Object.assign({},window.__masaoStatus||{},{init:window.game&&game.__mc&&game.__mc.th_jm,game:!!window.game,replayPhase:window.RuntimeReplay&&RuntimeReplay.status}))") { value ->
                            try {
                                val encoded = MasaoAdapter.json.parseToJsonElement(value).jsonPrimitive.content
                                val state = MasaoAdapter.json.parseToJsonElement(encoded).jsonObject
                                if (state["ready"]?.jsonPrimitive?.booleanOrNull == true) onState(true, SystemClock.elapsedRealtime() - started, null)
                                else if (state["replayPhase"]?.jsonPrimitive?.content in setOf("Diverged", "Cancelled")) onState(false, SystemClock.elapsedRealtime() - started, null)
                                else if (SystemClock.elapsedRealtime() - started < 20_000) view.postDelayed(this, 100)
                                else onState(false, null, RuntimeFailure(RuntimeErrorKind.RUNTIME_ERROR, "起動が20秒以内に完了しませんでした: $encoded"))
                            } catch (e: Exception) { onState(false, null, RuntimeFailure(RuntimeErrorKind.RUNTIME_ERROR, e.message ?: "起動状態を取得できません")) }
                        }
                    }
                }
                view.post(poll)
                if (plan.telemetry && onTelemetry != null) {
                    val collector = object : Runnable {
                        override fun run() {
                            if (view.parent == null || collectors[view] !== this) return
                            drain(view, onTelemetry) { if (collectors[view] === this) view.postDelayed(this, 250) }
                        }
                    }
                    collectors[view]?.let(view::removeCallbacks); collectors[view] = collector; view.postDelayed(collector, 250)
                }
            }
        }
        view.loadUrl("https://masao.local/index.html")
    }
    private val collectors = java.util.WeakHashMap<WebView, Runnable>()
    private val dead = java.util.Collections.newSetFromMap(java.util.WeakHashMap<WebView, Boolean>())
    private fun drain(view: WebView, consume: (String) -> Unit, done: () -> Unit) {
        view.evaluateJavascript("JSON.stringify(window.RuntimeTelemetry?RuntimeTelemetry.drain():null)") { value -> consume(value); done() }
    }
    fun finish(view: WebView, consume: (String) -> Unit, done: () -> Unit) {
        collectors.remove(view)?.let(view::removeCallbacks)
        if (view in dead) { done(); return }
        view.evaluateJavascript("window.stopMasao&&window.stopMasao()") { drain(view, consume, done) }
    }
    fun dispose(view: WebView) {
        collectors.remove(view)?.let(view::removeCallbacks)
        if (view !in dead) view.evaluateJavascript("window.stopMasao&&window.stopMasao()", null)
        view.stopLoading(); view.onPause(); view.removeAllViews(); view.destroy()
        dead.remove(view)
    }
    private fun denied() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
}

