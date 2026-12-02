package jp.masaomaker

import android.content.Context
import android.graphics.*
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import jp.masaomaker.core.*
import jp.masaomaker.core.Camera
import kotlinx.coroutines.*
import kotlin.math.*

class StageCanvasView(context: Context) : View(context) {
    var onCommand: (EditCommand) -> Unit = {}
    var onCamera: (Camera) -> Unit = {}
    var onPick: (TileCode) -> Unit = {}
    var onInspect: (Cell) -> Unit = {}
    var onUndo: () -> Unit = {}
    var onRedo: () -> Unit = {}
    var onRectangle: (CellRect) -> Unit = {}
    var onFill: (Cell) -> Unit = {}
    var onSelection: (CellRect?) -> Unit = {}
    var onMove: (Cell) -> Unit = {}
    var onShortcut: (String) -> Unit = {}
    var stylusDraw = false
    var onAnalysisHit: (Cell) -> Unit = {}
    private var analysis = AnalysisState()
    private val tracePaths = mutableMapOf<TraceStroke, Path>()
    private val analysisPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val analysisText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val jumpPath = Path()
    private val predictedPath = Path()
    private val counterfactualPaths = mutableMapOf<Pair<Boolean,Int>,Path>()
    private val predictionDash = DashPathEffect(floatArrayOf(.24f, .14f), 0f)
    private val emptyAnalysis = AnalysisStage(emptyList(), emptyList(), emptyMap(), emptyList(), emptyList(), 0)
    private val traceColors = intArrayOf(0xff5FE7E2.toInt(), 0xffFFE080.toInt(), 0xffCCB0FF.toInt(), 0xff86FF9D.toInt())
    private val traceDashes = arrayOf(null, DashPathEffect(floatArrayOf(4f, 2f), 0f), DashPathEffect(floatArrayOf(1f, 2f), 0f))
    fun bindAnalysis(value: AnalysisState) {
        if (analysis === value) return
        if (analysis.overlay !== value.overlay) {
            tracePaths.clear()
            if (value.paths) value.overlay.stages.values.forEach { s -> s.strokes.forEach { tracePaths[it] = path(it.points) } }
        } else if (value.paths && !analysis.paths) value.overlay.stages.values.forEach { s -> s.strokes.forEach { tracePaths[it] = path(it.points) } }
        if (analysis.selectedJump !== value.selectedJump) { jumpPath.reset(); value.selectedJump?.let { jumpPath.set(path(it.points)) } }
        if (analysis.physics !== value.physics) {
            predictedPath.reset()
            value.physics?.prediction?.frames?.forEachIndexed { index, f ->
                if (index == 0) predictedPath.moveTo(f.point.x, f.point.y) else predictedPath.lineTo(f.point.x, f.point.y)
            }
        }
        if(analysis.counterfactual !== value.counterfactual) {
            counterfactualPaths.clear()
            listOf(false to value.counterfactual?.source,true to value.counterfactual?.actual).forEach { (current,session) -> session?.let {
                val samples=it.samples;val stride=max(1,samples.size/5000);var previousStage=-1;var previousRun=-1
                for(i in samples.times.indices step stride) {
                    val stage=samples.stages[i];val p=RuntimeCoordinateMapper.center(samples.xs[i],samples.ys[i]);val path=counterfactualPaths.getOrPut(current to stage){Path()}
                    if(stage!=previousStage||samples.runs[i]!=previousRun)path.moveTo(p.x,p.y)else path.lineTo(p.x,p.y)
                    previousStage=stage;previousRun=samples.runs[i]
                }
            } }
        }
        if (!analysis.inspectMode && value.inspectMode) { stroke = null; draftRect = null; movingTo = null; removeCallbacks(longPress) }
        if (analysis.inspectMode != value.inspectMode) contentDescription = if (value.inspectMode)
            "ステージキャンバス。解析操作中。タップで詳細、ドラッグで移動、2本指でズーム。"
            else "ステージキャンバス。1本指で描画、2本指で移動とズーム。長押しでセル情報。"
        analysis = value; invalidate()
    }
    private fun path(points: FloatArray) = Path().apply {
        var pen = false
        for (i in points.indices step 2) {
            if (!points[i].isFinite()) pen = false
            else if (!pen) { moveTo(points[i], points[i + 1]); pen = true }
            else lineTo(points[i], points[i + 1])
        }
    }
    private fun analysisLabel(canvas: Canvas, label: String, x: Float, y: Float, scale: Float) {
        // Shape text in pixel units; sub-pixel cell font sizes can collapse glyph advances.
        val saved = canvas.save(); canvas.scale(1f / scale, 1f / scale)
        analysisText.textSize = max(9f * density, .32f * scale)
        canvas.drawText(label, x * scale, y * scale, analysisText); canvas.restoreToCount(saved)
    }
    private var workspace: Workspace? = null
    private var sprites: Map<String, Bitmap> = emptyMap()
    private var camera = Camera()
    private val density = resources.displayMetrics.density
    private val fill = Paint()
    private val grid = Paint().apply { color = 0x334BAEAB; strokeWidth = density }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.MONOSPACE }
    private val spriteRenderer = EditorSpriteRenderer()
    private val motionRenderer = EditorMotionRenderer(density)
    private val bitmapPaint = Paint().apply { isFilterBitmap = false }
    private val destination = RectF()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var stroke: Stroke? = null
    private var draftRect: CellRect? = null
    private var movingTo: Cell? = null
    private var anchor = Cell(0, 0)
    private var downX = 0f; private var downY = 0f
    private var previousCell = Cell(0, 0)
    private var navigation = false; private var longPressed = false; private var minimapGesture = false
    private var previousX = 0f; private var previousY = 0f; private var previousDistance = 0f
    private var miniStage: Stage? = null; private var miniVisibility: Set<String> = emptySet()
    private var miniBitmap: Bitmap? = null
    private var miniJob: Job? = null
    private val miniRect = RectF()
    private val viewportRect = RectF()
    private var drawOrder: List<Int> = emptyList()
    private var layerKeys: List<String> = emptyList()
    private var imageKeys: List<String> = emptyList()
    private var cameraDirty = false
    private var spacePan = false
    private var penActive = false
    private var previewStage = -1
    private var previewStageCount = -1
    private var previewParameters: Map<String, String>? = null
    private var previewRuntimeExtra: Map<String, kotlinx.serialization.json.JsonElement>? = null
    private var previews = arrayOfNulls<SpritePreview>(256)
    private var previewFamily: RuntimeFamily? = null
    private var previewStageWidth = 0
    private var previewReachLeft = 0
    private var previewReachRight = 0
    private var previewReachTop = 0
    private var previewReachBottom = 0
    private var motionResolver: FxAthleticMotionResolver? = null
    private data class Guide(val cell: Cell,val preview: SpritePreview)
    private data class GuideChunk(val bounds: SpriteBounds,val guides: List<Guide>)
    private var guideChunks: List<GuideChunk> = emptyList()
    private var waterAlpha = 255
    private val cameraCommit = Runnable { commitCamera() }
    private fun contextMenu(x: Float, y: Float) {
        val cell = cell(x, y); onInspect(cell)
        val w = workspace ?: return
        if (!isAttachedToWindow) return
        android.widget.PopupMenu(context, this).apply {
            menu.add("セル情報").setOnMenuItemClickListener { onInspect(cell); true }
            menu.add("このパーツを選ぶ").setOnMenuItemClickListener { w.project.stages[w.session.stage].layers[w.session.layer][cell]?.let(onPick); true }
            menu.add("ここからTest Play").apply { isEnabled = PlayFromHere.support(w.project, w.session.stage, cell).supported; setOnMenuItemClickListener { onInspect(cell); onShortcut("playHere"); true } }
            menu.add("コピー").setOnMenuItemClickListener { onShortcut("copy"); true }
            menu.add("貼り付け").setOnMenuItemClickListener { onShortcut("paste"); true }
            show()
        }
    }
    private fun commitCamera() {
        removeCallbacks(cameraCommit)
        if (cameraDirty) { cameraDirty = false; if (EditorDiagnostics.enabled) EditorDiagnostics.cameraCommits++; onCamera(camera) }
    }
    private val longPress = Runnable {
        if (!navigation && stroke == null && !minimapGesture) {
            longPressed = true; onInspect(cell(downX, downY)); performLongClick()
        }
    }
    init {
        isFocusable = true; isFocusableInTouchMode = true
        contentDescription = "ステージキャンバス。1本指で描画、2本指で移動とズーム。長押しでセル情報。"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    fun bind(value: Workspace, images: Map<String, Bitmap>) { return PerformanceSections.span("NativeCanvasBind") {
        if (workspace === value && sprites === images) return
        EditorDiagnostics.mark("firstCanvasBind")
        if (EditorDiagnostics.enabled) EditorDiagnostics.binds++
        var catalogChanged=false
        if (previewFamily != value.project.runtimeFamily || previewStageWidth != value.project.stages[value.session.stage].width || previewParameters !== value.project.parameters || previewRuntimeExtra !== value.project.runtimeExtra || previewStage != value.session.stage || previewStageCount != value.project.stages.size) {
            catalogChanged=true
            previewFamily = value.project.runtimeFamily
            previewStageWidth = value.project.stages[value.session.stage].width
            previewParameters = value.project.parameters; previewStage = value.session.stage; previewStageCount = value.project.stages.size
            previewRuntimeExtra = value.project.runtimeExtra
            previews = SpritePreviews.catalog(value.project, value.session.stage)
            val stageWidth = value.project.stages[value.session.stage].width
            previewReachLeft = ceil(previews.filterNotNull().maxOfOrNull { it.editorBounds.right + (it.minimumAnchorX ?: 0f) } ?: 0f).toInt().coerceAtLeast(0)
            previewReachRight = ceil(previews.filterNotNull().maxOfOrNull { -it.editorBounds.left + (it.maximumAnchorX?.let { limit -> stageWidth - 1 - limit } ?: 0f) } ?: 0f).toInt().coerceAtLeast(0)
            previewReachTop = ceil(previews.filterNotNull().maxOfOrNull { it.editorBounds.bottom } ?: 0f).toInt().coerceAtLeast(0)
            previewReachBottom = ceil(previews.filterNotNull().maxOfOrNull { -it.editorBounds.top } ?: 0f).toInt().coerceAtLeast(0)
            waterAlpha = if (value.project.parameters["water_clear_switch"] == "2") (value.project.parameters["water_clear_level"]?.toIntOrNull() ?: 128).coerceIn(0, 255) else 255
        }
        if (workspace?.session?.let { it.stage != value.session.stage || it.layer != value.session.layer || it.tool != value.session.tool } == true) {
            stroke = null; draftRect = null; movingTo = null; removeCallbacks(longPress)
        }
        if (workspace?.project?.stages?.get(workspace!!.session.stage) !== value.project.stages[value.session.stage]) {
            val layers = value.project.stages[value.session.stage].layers
            // DrawGameScreen.ts renders advanced-map layers from the last entry to the first.
            drawOrder = layers.indices.reversed().toList()
            layerKeys = layers.indices.map { "${value.session.stage}:$it" }
            imageKeys = layers.indices.map { "${value.session.stage}-$it" }
        }
        if(catalogChanged || workspace?.project?.stages?.get(workspace!!.session.stage) !== value.project.stages[value.session.stage]) {
            motionResolver=FxAthleticMotionResolver(value.project,value.session.stage,previews)
            val groups=mutableMapOf<Pair<Int,Int>,MutableList<Guide>>()
            val main=value.project.stages[value.session.stage].layers.first { it.kind==LayerKind.MAIN }
            main.rows.forEachIndexed { y,row -> row.forEachIndexed { x,tile ->
                val id=(tile as? TileCode.Number)?.value
                val base=id?.let { previews.getOrNull(it) }
                if(base!=null && (base.motions.isNotEmpty() || base.firebar!=0 || base.athleticType!=null || id==78)) {
                    val preview=motionResolver!!.resolve(id,x,y)!!
                    if(preview.motions.isNotEmpty() || preview.firebar!=0)groups.getOrPut(x/32 to y/32){mutableListOf()}.add(Guide(Cell(x,y),preview))
                }
            } }
            guideChunks=groups.values.map { guides -> GuideChunk(SpriteBounds(
                guides.minOf { it.cell.x+it.preview.editorBounds.left },guides.minOf { it.cell.y+it.preview.editorBounds.top },
                guides.maxOf { it.cell.x+it.preview.editorBounds.right },guides.maxOf { it.cell.y+it.preview.editorBounds.bottom }),guides) }
        }
        if (!cameraDirty || workspace?.session?.camera != value.session.camera) camera = value.session.camera
        workspace = value; sprites = images
        val stage = value.project.stages[value.session.stage]
        if (!value.session.showMinimap) {
            miniJob?.cancel(); miniBitmap?.recycle(); miniBitmap = null; miniStage = null
        } else if (miniStage !== stage || miniVisibility != value.session.hidden) {
            miniJob?.cancel(); miniStage = stage; miniVisibility = value.session.hidden
            val hidden = stage.layers.indices.filter { "${value.session.stage}:$it" in value.session.hidden }.toSet()
            miniJob = CoroutineScope(Dispatchers.Default).launch {
                val overview = Overviews.create(stage, hidden)
                ensureActive()
                val bitmap = Bitmap.createBitmap(overview.colors.toIntArray(), overview.width, overview.height, Bitmap.Config.ARGB_8888)
                post { if (miniStage === stage && miniVisibility == value.session.hidden) { miniBitmap?.recycle(); miniBitmap = bitmap; invalidate() } else bitmap.recycle() }
            }
        }
        invalidate()
        }
}
    private fun tileSize() = 32f * density * camera.zoom
    internal fun inputDiagnostic() = "camera=$camera bound=${workspace?.session?.camera} selected=${workspace?.session?.selected} anchor=$anchor nav=$navigation pen=$penActive stroke=${stroke?.command()?.changes?.size} sample=${workspace?.let { it.project.stages[it.session.stage].layers[it.session.layer][cell(10f,120f)] }}"
    private fun cell(x: Float, y: Float): Cell {
        val s = workspace?.let { it.project.stages[it.session.stage] }
        return Cell(floor(camera.x + x / tileSize()).toInt().coerceIn(-1, s?.width ?: 4096),
            floor(camera.y + y / tileSize()).toInt().coerceIn(-1, s?.height ?: 4096))
    }
    private fun setCamera(x: Float, y: Float, zoom: Float) {
        val stage = workspace?.let { it.project.stages[it.session.stage] } ?: return
        val z = zoom.coerceIn(.25f, 4f); val size = 32f * density * z
        camera = Camera(x.coerceIn(0f, (stage.width - width / size).coerceAtLeast(0f)),
            y.coerceIn(0f, (stage.height - height / size).coerceAtLeast(0f)), z)
        cameraDirty = true; removeCallbacks(cameraCommit); postDelayed(cameraCommit, 120); invalidate()
    }
    var onFirstReadyDraw: ((String) -> Unit)? = null
    private var readyDrawProject: String? = null
    override fun onDraw(canvas: Canvas) { return PerformanceSections.span("NativeCanvasDraw") {
        val started = if (EditorDiagnostics.enabled) System.nanoTime() else 0L
        super.onDraw(canvas)
        val checkpoint = canvas.save()
        try {
            canvas.clipRect(0, 0, width, height)
            drawStage(canvas)
            if (analysis.visible) drawAnalysis(canvas)
            workspace?.project?.id?.let { id -> if(width > 0 && height > 0 && readyDrawProject != id) { readyDrawProject = id; onFirstReadyDraw?.invoke(id) } }
        } finally { canvas.restoreToCount(checkpoint); if (EditorDiagnostics.enabled) {
            EditorDiagnostics.mark("firstNativeDraw"); EditorDiagnostics.duration("firstNativeDrawCpu", System.nanoTime() - started)
            EditorDiagnostics.draws++; EditorDiagnostics.drawNanos += System.nanoTime() - started
        } }
        }
}
    private fun drawAnalysis(canvas: Canvas) {
        val stageIndex = workspace?.session?.stage ?: return
        val a = analysis.overlay.stages[stageIndex] ?: emptyAnalysis
        val scale = tileSize(); val right = camera.x + width / scale; val bottom = camera.y + height / scale
        val saved = canvas.save(); canvas.scale(scale, scale); canvas.translate(-camera.x, -camera.y)
        analysisPaint.pathEffect = null; analysisPaint.style = Paint.Style.FILL
        analysisText.color = Color.WHITE; analysisText.textSize = .32f
        if(analysis.comparisonPaths)analysis.counterfactual?.let { comparison ->
            analysisPaint.style=Paint.Style.STROKE;analysisPaint.strokeWidth=3f*density/scale
            analysisPaint.color=0xffffdf80.toInt();analysisPaint.pathEffect=predictionDash
            counterfactualPaths[false to stageIndex]?.let{canvas.drawPath(it,analysisPaint)}
            analysisPaint.color=0xff5fe7e2.toInt();analysisPaint.pathEffect=null
            counterfactualPaths[true to stageIndex]?.let{canvas.drawPath(it,analysisPaint)}
            comparison.result.firstDivergence?.takeIf{it.actual.stage==stageIndex}?.let { d ->
                val p=RuntimeCoordinateMapper.center(d.actual.rawX,d.actual.rawY);analysisPaint.color=0xffff8190.toInt()
                canvas.drawCircle(p.x,p.y,.35f,analysisPaint);canvas.drawLine(p.x-.5f,p.y,p.x+.5f,p.y,analysisPaint);canvas.drawLine(p.x,p.y-.5f,p.x,p.y+.5f,analysisPaint)
                analysisLabel(canvas,"Δ frame ${d.frame}",p.x,p.y-.55f,scale)
            }
            analysisPaint.pathEffect=null;analysisPaint.style=Paint.Style.FILL
        }
        if (analysis.heat) {
            for (cy in floor(camera.y / 32).toInt()..floor(bottom / 32).toInt()) for (cx in floor(camera.x / 32).toInt()..floor(right / 32).toInt()) {
                a.heatChunks[TraceAnalysis.chunkKey(cx, cy)]?.forEach { c ->
                    analysisPaint.color = Color.argb((65 + 140f * c.count / maxOf(1, a.maximumDeaths)).toInt(), 255, 120, 40)
                    canvas.drawRect(c.x.toFloat(), c.y.toFloat(), c.x + 1f, c.y + 1f, analysisPaint)
                    analysisLabel(canvas, c.count.toString(), c.x + .5f, c.y + .62f, scale)
                }
            }
        }
        if (analysis.paths) {
            analysisPaint.style = Paint.Style.STROKE; analysisPaint.strokeWidth = 2.5f * density / scale
            a.strokes.forEach { s -> if (s.right >= camera.x && s.left <= right && s.bottom >= camera.y && s.top <= bottom) {
                analysisPaint.color = traceColors[s.style % 4]
                analysisPaint.pathEffect = traceDashes[s.style % 3]
                tracePaths[s]?.let { canvas.drawPath(it, analysisPaint) }
            } }
            analysisPaint.pathEffect = null; analysisPaint.style = Paint.Style.FILL
            a.starts.forEach { (mode, p) ->
                analysisPaint.color = Color.WHITE
                if (mode == TraceLaunchMode.NormalPlay) canvas.drawCircle(p.x, p.y, .16f, analysisPaint)
                else { canvas.save(); canvas.rotate(45f, p.x, p.y); canvas.drawRect(p.x - .15f, p.y - .15f, p.x + .15f, p.y + .15f, analysisPaint); canvas.restore() }
            }
        }
        if (analysis.deaths) {
            analysisPaint.style = Paint.Style.STROKE; analysisPaint.strokeWidth = 3f * density / scale; analysisPaint.color = 0xffff8190.toInt()
            // Markers are grouped into sparse heat chunks for culling and tap counts; no world bitmap is allocated.
            for (cy in floor(camera.y / 32).toInt()..floor(bottom / 32).toInt()) for (cx in floor(camera.x / 32).toInt()..floor(right / 32).toInt()) {
                val key = TraceAnalysis.chunkKey(cx, cy)
                a.deathChunks[key]?.forEach { marker ->
                    val point = marker.event.point; val x = point.x; val y = point.y
                    canvas.drawLine(x - .22f, y - .22f, x + .22f, y + .22f, analysisPaint); canvas.drawLine(x + .22f, y - .22f, x - .22f, y + .22f, analysisPaint)
                    val count = a.heatChunks[key]?.firstOrNull { it.x == marker.cell.x && it.y == marker.cell.y }?.count ?: 0
                    if (!analysis.heat) analysisLabel(canvas, "×$count", x, y - .3f, scale)
                }
            }
        }
        if (analysis.jumps) {
            val j = analysis.selectedJump
            if (j != null && j.stage == stageIndex) {
                analysisPaint.color = 0xffffee57.toInt(); analysisPaint.style = Paint.Style.STROKE; analysisPaint.strokeWidth = 4f * density / scale
                canvas.drawPath(jumpPath, analysisPaint)
                analysisPaint.style = Paint.Style.FILL; canvas.drawCircle(j.start.x, j.start.y, .15f, analysisPaint)
                canvas.drawRect(j.end.x - .12f, j.end.y - .12f, j.end.x + .12f, j.end.y + .12f, analysisPaint)
                analysisLabel(canvas, "OBSERVED", j.start.x, j.start.y - .4f, scale)
            }
        }
        if (analysis.danger) {
            analysisPaint.pathEffect = null; analysisPaint.style = Paint.Style.STROKE; analysisPaint.strokeWidth = 2f * density / scale
            analysisPaint.color = 0xffff8190.toInt()
            analysis.dangerAreas.forEach { area ->
                val x = area.x * 16f; val y = area.y * 16f
                if (area.stage == stageIndex && area.deaths > 0 && x + 16 >= camera.x && x <= right && y + 16 >= camera.y && y <= bottom) {
                    canvas.drawRect(x, y, x + 16, y + 16, analysisPaint)
                    val tx = (x + 8).coerceIn(camera.x + 2, right - 2); val ty = (y + 8).coerceIn(camera.y + 1, bottom - 1)
                    analysisLabel(canvas, "OBSERVED ×${area.deaths} / ~${area.estimatedAttempts}", tx, ty, scale)
                }
            }
        }
        if (analysis.reachability) analysis.physics?.graph?.let { graph ->
            analysisPaint.pathEffect = predictionDash; analysisPaint.style = Paint.Style.STROKE; analysisPaint.strokeWidth = 3f * density / scale
            graph.platforms.forEach { p ->
                if (p.right >= camera.x && p.left <= right && p.y >= camera.y && p.y <= bottom) {
                    val reached = p.id in graph.reachable
                    analysisPaint.color = if (reached) 0xff86FF9D.toInt() else 0xffCCCCCC.toInt()
                    canvas.drawLine(max(p.left.toFloat(), camera.x), p.y.toFloat(), min(p.right.toFloat(), right), p.y.toFloat(), analysisPaint)
                    if (!reached) {
                        analysisPaint.pathEffect = null
                        for (x in max(p.left, floor(camera.x).toInt()) until min(p.right, ceil(right).toInt()))
                            canvas.drawLine(x + .15f, p.y - .15f, x + .5f, p.y - .5f, analysisPaint)
                        analysisPaint.pathEffect = predictionDash
                    } else analysisLabel(canvas, "P", ((p.left + p.right) / 2f).coerceIn(camera.x + .5f, right - .5f), p.y - .2f, scale)
                    if (p.id == graph.source) canvas.drawRect(p.left.toFloat(), p.y - .2f, p.right.toFloat(), p.y + .2f, analysisPaint)
                }
            }
        }
        if (analysis.predicted) analysis.physics?.prediction?.let { prediction ->
            analysisPaint.color = 0xffF0B3FF.toInt(); analysisPaint.style = Paint.Style.STROKE
            analysisPaint.strokeWidth = 4f * density / scale; analysisPaint.pathEffect = predictionDash
            canvas.drawPath(predictedPath, analysisPaint)
            analysisPaint.pathEffect = null
            val start = prediction.request.launch
            canvas.drawLine(start.x - .2f, start.y + .15f, start.x, start.y - .2f, analysisPaint)
            canvas.drawLine(start.x, start.y - .2f, start.x + .2f, start.y + .15f, analysisPaint)
            canvas.drawLine(start.x + .2f, start.y + .15f, start.x - .2f, start.y + .15f, analysisPaint)
            analysisLabel(canvas, if (prediction.complete) "PREDICTED" else "UNKNOWN", start.x, start.y - .65f, scale)
            prediction.landing?.let { p ->
                prediction.envelope?.let { envelope -> canvas.drawLine(envelope.minimum, p.y + .3f, envelope.maximum, p.y + .3f, analysisPaint) }
                canvas.drawRect(p.x - .2f, p.y - .2f, p.x + .2f, p.y + .2f, analysisPaint)
            }
        }
        analysisPaint.pathEffect = null
        canvas.restoreToCount(saved)
    }
    private fun drawStage(canvas: Canvas) {
        canvas.drawColor(Color.rgb(15, 30, 40))
        val w = workspace ?: return; val session = w.session; val stage = w.project.stages[session.stage]
        val size = tileSize()
        val left = floor(camera.x).toInt().coerceIn(0, stage.width)
        val top = floor(camera.y).toInt().coerceIn(0, stage.height)
        val right = ceil(camera.x + width / size).toInt().coerceIn(0, stage.width)
        val bottom = ceil(camera.y + height / size).toInt().coerceIn(0, stage.height)
        val anchorLeft = (left - previewReachLeft).coerceAtLeast(0)
        val anchorTop = (top - previewReachTop).coerceAtLeast(0)
        val anchorRight = (right + previewReachRight).coerceAtMost(stage.width)
        val anchorBottom = (bottom + previewReachBottom).coerceAtMost(stage.height)
        drawOrder.forEach { index ->
            val layer = stage.layers[index]
            if (layerKeys[index] in session.hidden) return@forEach
            val image = sprites[imageKeys[index]]
            val alpha = ((session.opacity[layerKeys[index]] ?: 1f) * 255).toInt()
            bitmapPaint.alpha = alpha
            // Runtime objects draw over map tiles. Off-screen anchors can still draw into the viewport.
            for (pass in 0..if (layer.kind == LayerKind.MAIN) 1 else 0) {
                val xs = if (pass == 0) left until right else anchorLeft until anchorRight
                val ys = if (pass == 0) top until bottom else anchorTop until anchorBottom
                for (y in ys) for (x in xs) {
                    val tile = if (index == session.layer) {
                        if (session.tool == Tool.RECTANGLE && draftRect?.let { x >= it.left && x < it.right && y >= it.top && y < it.bottom } == true) session.selected
                        else if (stroke != null) stroke?.previewTile(Cell(x, y)) ?: layer.rows[y][x] else layer.rows[y][x]
                    } else layer.rows[y][x]
                    if (tile.isEmpty(layer.kind)) continue
                    val px = (x - camera.x) * size; val py = (y - camera.y) * size
                    destination.set(px, py, px + size, py + size)
                    val preview = if (layer.kind == LayerKind.MAIN && tile is TileCode.Number) motionResolver?.resolve(tile.value,x,y) else null
                    if ((preview?.extendsCell == true) != (pass == 1)) continue
                    val frame = if (layer.kind == LayerKind.MAPCHIP) (tile as? TileCode.Number)?.value else preview?.frame ?: Parts.sprite(w.project, tile)
                    spriteRenderer.draw(canvas, image, tile, layer.kind, preview, frame, px, py, size, alpha, waterAlpha, cellX = x)
                }
            }
        }
        bitmapPaint.alpha = 255; fill.alpha = 255; text.alpha = 255
        fun outline(rect: CellRect, color: Int) {
            destination.set((rect.left - camera.x) * size, (rect.top - camera.y) * size, (rect.right - camera.x) * size, (rect.bottom - camera.y) * size)
            fill.color = color; fill.alpha = 35; canvas.drawRect(destination, fill); fill.alpha = 255
            fill.style = Paint.Style.STROKE; fill.strokeWidth = 3 * density; canvas.drawRect(destination, fill); fill.style = Paint.Style.FILL
        }
        session.selection?.let { outline(it, 0xff7AE4CF.toInt()) }
        draftRect?.let { outline(it, 0xffF4C86C.toInt()) }
        movingTo?.let { at -> session.selection?.let { rect ->
            val layer = stage.layers[session.layer]
            bitmapPaint.alpha = 140
            for (pass in 0..if (layer.kind == LayerKind.MAIN) 1 else 0) {
                val xs = if (pass == 0) left until right else anchorLeft until anchorRight
                val ys = if (pass == 0) top until bottom else anchorTop until anchorBottom
                for (y in ys) for (x in xs) {
                    val sx = rect.left + x - at.x; val sy = rect.top + y - at.y
                    if (sx < rect.left || sx >= rect.right || sy < rect.top || sy >= rect.bottom) continue
                    val tile = layer.rows[sy][sx]
                    if (tile.isEmpty(layer.kind)) continue
                    val image = sprites[imageKeys[session.layer]]
                    val preview = if (layer.kind == LayerKind.MAIN && tile is TileCode.Number) motionResolver?.resolve(tile.value,x,y) else null
                    if ((preview?.extendsCell == true) != (pass == 1)) continue
                    val frame = if (layer.kind == LayerKind.MAPCHIP) (tile as? TileCode.Number)?.value else preview?.frame ?: Parts.sprite(w.project, tile)
                    spriteRenderer.draw(canvas, image, tile, layer.kind, preview, frame, (x - camera.x) * size, (y - camera.y) * size, size, 140, waterAlpha, cellX = x)
                }
            }
            bitmapPaint.alpha = 255; fill.alpha = 255
        } }
        if (size >= 12 * density) {
            for (x in left..right) { val px = (x - camera.x) * size; canvas.drawLine(px, 0f, px, min(height.toFloat(), (stage.height - camera.y) * size), grid) }
            for (y in top..bottom) { val py = (y - camera.y) * size; canvas.drawLine(0f, py, min(width.toFloat(), (stage.width - camera.x) * size), py, grid) }
        }
        // Draw annotations after all map layers and the grid, so neighbouring terrain cannot hide them.
        drawOrder.forEach { index ->
            val layer=stage.layers[index]
            if(layer.kind!=LayerKind.MAIN || layerKeys[index] in session.hidden)return@forEach
            val alpha=((session.opacity[layerKeys[index]] ?: 1f)*255).toInt()
            guideChunks.forEach { chunk ->
                val b=chunk.bounds
                if(b.right<camera.x || b.left>camera.x+width/size || b.bottom<camera.y || b.top>camera.y+height/size)return@forEach
                chunk.guides.forEach { guide ->
                    val cell=guide.cell
                    val changed=index==session.layer && (stroke?.previewTile(cell)!=null || session.tool==Tool.RECTANGLE && draftRect?.let { cell.x>=it.left&&cell.x<it.right&&cell.y>=it.top&&cell.y<it.bottom }==true)
                    if(!changed)motionRenderer.draw(canvas,guide.preview,(cell.x-camera.x)*size,(cell.y-camera.y)*size,size,alpha)
                }
            }
            for(y in anchorTop until anchorBottom)for(x in anchorLeft until anchorRight) {
                val tile=if(index==session.layer) {
                    if(session.tool==Tool.RECTANGLE && draftRect?.let { x>=it.left && x<it.right && y>=it.top && y<it.bottom }==true)session.selected
                    else stroke?.previewTile(Cell(x,y)) ?: continue
                }else continue
                val preview=(tile as? TileCode.Number)?.let { motionResolver?.resolve(it.value,x,y) } ?: continue
                if(preview.motions.isNotEmpty() || preview.firebar!=0)motionRenderer.draw(canvas,preview,(x-camera.x)*size,(y-camera.y)*size,size,alpha)
            }
        }
        movingTo?.let { at -> session.selection?.let { rect ->
            val layer=stage.layers[session.layer]
            if(layer.kind==LayerKind.MAIN && session.layerKey !in session.hidden) {
                for(y in anchorTop until anchorBottom)for(x in anchorLeft until anchorRight) {
                    val sx=rect.left+x-at.x;val sy=rect.top+y-at.y
                    if(sx<rect.left || sx>=rect.right || sy<rect.top || sy>=rect.bottom)continue
                    val preview=(layer.rows[sy][sx] as? TileCode.Number)?.let { motionResolver?.resolve(it.value,x,y) } ?: continue
                    if(preview.motions.isNotEmpty() || preview.firebar!=0)motionRenderer.draw(canvas,preview,(x-camera.x)*size,(y-camera.y)*size,size,140)
                }
            }
        } }
        text.textSize = 12 * density; text.color = 0xffB9D9DF.toInt(); text.textAlign = Paint.Align.LEFT
        canvas.drawText("${(camera.zoom * 100).toInt()}%   x ${camera.x.toInt()} · y ${camera.y.toInt()}", 12 * density, 21 * density, text)
        text.textAlign = Paint.Align.CENTER
        if (session.showMinimap) drawMinimap(canvas, stage, session)
    }
    private fun drawMinimap(canvas: Canvas, stage: Stage, session: EditorSession) {
        val image = miniBitmap ?: return
        val mw = min(160 * density, width * .42f); val mh = (mw * image.height / image.width).coerceIn(32 * density, 70 * density)
        miniRect.set(width - mw - 12 * density, 12 * density, width - 12 * density, 12 * density + mh)
        fill.color = 0xffB0BEBE.toInt(); canvas.drawRect(miniRect, fill)
        canvas.drawBitmap(image, null, miniRect, bitmapPaint)
        viewportRect.set(miniRect.left + camera.x / stage.width * mw, miniRect.top + camera.y / stage.height * mh,
            miniRect.left + min(stage.width.toFloat(), camera.x + width / tileSize()) / stage.width * mw,
            miniRect.top + min(stage.height.toFloat(), camera.y + height / tileSize()) / stage.height * mh)
        fill.style = Paint.Style.STROKE; fill.strokeWidth = 2 * density; fill.color = 0xff7FF1D8.toInt()
        canvas.drawRect(viewportRect, fill); fill.style = Paint.Style.FILL
    }
    private fun navigateMini(x: Float, y: Float) {
        val stage = workspace?.let { it.project.stages[it.session.stage] } ?: return
        setCamera((x - miniRect.left) / miniRect.width() * stage.width - width / tileSize() / 2,
            (y - miniRect.top) / miniRect.height() * stage.height - height / tileSize() / 2, camera.zoom)
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = workspace ?: return false; val s = w.session; val stage = w.project.stages[s.stage]; val layer = stage.layers[s.layer]
        // Keep tool identity available; stylus/mouse actions can be mapped independently in Phase 2.
        val inputToolType = event.getToolType(0)
        if (penActive && inputToolType == MotionEvent.TOOL_TYPE_FINGER) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                penActive = inputToolType == MotionEvent.TOOL_TYPE_STYLUS || inputToolType == MotionEvent.TOOL_TYPE_ERASER
                requestFocus(); parent?.requestDisallowInterceptTouchEvent(true)
                stroke = null; draftRect = null; movingTo = null
                if (!analysis.inspectMode && inputToolType == MotionEvent.TOOL_TYPE_MOUSE && event.buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                    contextMenu(event.x, event.y); longPressed = true; return true
                }
                navigation = analysis.inspectMode || spacePan || (stylusDraw && inputToolType == MotionEvent.TOOL_TYPE_FINGER) || s.tool == Tool.PAN || (inputToolType == MotionEvent.TOOL_TYPE_MOUSE && event.buttonState and MotionEvent.BUTTON_TERTIARY != 0)
                longPressed = false; downX = event.x; downY = event.y; previousX = event.x; previousY = event.y; previousDistance = 0f
                previousCell = cell(event.x, event.y)
                anchor = previousCell
                minimapGesture = s.showMinimap && miniRect.contains(event.x, event.y)
                if (minimapGesture) navigateMini(event.x, event.y)
                else if (!navigation && (s.tool == Tool.DRAW || s.tool == Tool.ERASE || s.tool == Tool.PICK)) postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (penActive) return true
                removeCallbacks(longPress); stroke = null; draftRect = null; movingTo = null; navigation = true; minimapGesture = false
                previousX = (event.getX(0) + event.getX(1)) / 2; previousY = (event.getY(0) + event.getY(1)) / 2
                previousDistance = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1)); invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (longPressed) return true
                if (minimapGesture) { navigateMini(event.x, event.y); return true }
                if (navigation) {
                    if (event.pointerCount >= 2) {
                        val x = (event.getX(0) + event.getX(1)) / 2; val y = (event.getY(0) + event.getY(1)) / 2
                        val distance = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                        val worldX = camera.x + previousX / tileSize(); val worldY = camera.y + previousY / tileSize()
                        val zoom = (camera.zoom * if (previousDistance > slop && distance > slop) distance / previousDistance else 1f).coerceIn(.25f, 4f)
                        val newSize = 32 * density * zoom
                        setCamera(worldX - x / newSize, worldY - y / newSize, zoom)
                        previousX = x; previousY = y; previousDistance = distance
                    } else {
                        setCamera(camera.x - (event.x - previousX) / tileSize(), camera.y - (event.y - previousY) / tileSize(), camera.zoom)
                        previousX = event.x; previousY = event.y
                    }
                } else if (s.tool == Tool.RECTANGLE || s.tool == Tool.SELECT || s.tool == Tool.MOVE) {
                    val next = cell(event.x, event.y)
                    if (s.tool == Tool.MOVE) s.selection?.let { movingTo = Cell(it.left + next.x - anchor.x, it.top + next.y - anchor.y) }
                    else draftRect = CellRect.between(anchor, next, stage)
                    invalidate()
                } else if ((s.tool == Tool.DRAW || s.tool == Tool.ERASE) && s.layerKey !in s.locked && s.layerKey !in s.hidden) {
                    if (stroke == null && hypot(event.x - downX, event.y - downY) <= slop) return true
                    removeCallbacks(longPress)
                    if (stroke == null) stroke = Stroke(s.stage, s.layer, layer, if (s.tool == Tool.ERASE) EMPTY else s.selected).also { it.add(previousCell) }
                    for (i in 0 until event.historySize) {
                        val next = cell(event.getHistoricalX(0, i), event.getHistoricalY(0, i)); stroke?.line(previousCell, next); previousCell = next
                    }
                    val next = cell(event.x, event.y); stroke?.line(previousCell, next); previousCell = next; invalidate()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (penActive) return true
                navigation = true; stroke = null; draftRect = null; movingTo = null; previousDistance = 0f
                val remaining = (0 until event.pointerCount).firstOrNull { it != event.actionIndex }
                if (remaining != null) { previousX = event.getX(remaining); previousY = event.getY(remaining) }
            }
            MotionEvent.ACTION_UP -> {
                penActive = false; commitCamera()
                removeCallbacks(longPress)
                if (analysis.inspectMode && !minimapGesture && event.pointerCount == 1 && hypot(event.x - downX, event.y - downY) <= slop) {
                    onAnalysisHit(cell(event.x, event.y)); performClick()
                }
                if (!navigation && !longPressed && !minimapGesture) {
                    if (s.tool == Tool.SELECT) onSelection(draftRect ?: CellRect.between(anchor, cell(event.x, event.y), stage))
                    else if (s.tool == Tool.MOVE) movingTo?.let(onMove)
                    else if (s.tool == Tool.RECTANGLE) onRectangle(draftRect ?: CellRect.between(anchor, cell(event.x, event.y), stage))
                    else if (s.tool == Tool.FILL) onFill(anchor)
                    else if (s.tool == Tool.PICK) layer[cell(event.x, event.y)]?.let(onPick)
                    else if (s.layerKey !in s.locked && s.layerKey !in s.hidden) {
                        val draft = stroke ?: Stroke(s.stage, s.layer, layer, if (s.tool == Tool.ERASE) EMPTY else s.selected).also { it.add(cell(event.x, event.y)) }
                        draft.command()?.let(onCommand)
                    }
                    performClick()
                }
                stroke = null; draftRect = null; movingTo = null; invalidate(); parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> { penActive = false; commitCamera(); removeCallbacks(longPress); stroke = null; draftRect = null; movingTo = null; invalidate(); parent?.requestDisallowInterceptTouchEvent(false) }
        }
        return true
    }
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_BUTTON_PRESS && event.actionButton == MotionEvent.BUTTON_SECONDARY) { contextMenu(event.x, event.y); return true }
        if (event.action == MotionEvent.ACTION_SCROLL) {
            if (event.metaState and KeyEvent.META_CTRL_ON != 0) {
                val zoom = (camera.zoom * (1 + event.getAxisValue(MotionEvent.AXIS_VSCROLL) * .1f)).coerceIn(.25f, 4f)
                val wx = camera.x + event.x / tileSize(); val wy = camera.y + event.y / tileSize()
                setCamera(wx - event.x / (32 * density * zoom), wy - event.y / (32 * density * zoom), zoom)
            } else setCamera(camera.x - event.getAxisValue(MotionEvent.AXIS_HSCROLL) * 2,
                camera.y - event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 2, camera.zoom)
            return true
        }
        return super.onGenericMotionEvent(event)
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!event.isCtrlPressed) when (keyCode) {
            KeyEvent.KEYCODE_SPACE -> { spacePan = true; return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { setCamera(camera.x - 1, camera.y, camera.zoom); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { setCamera(camera.x + 1, camera.y, camera.zoom); return true }
            KeyEvent.KEYCODE_DPAD_UP -> { setCamera(camera.x, camera.y - 1, camera.zoom); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { setCamera(camera.x, camera.y + 1, camera.zoom); return true }
            KeyEvent.KEYCODE_P -> { onShortcut(if (event.isShiftPressed) "playHere" else "play"); return true }
            KeyEvent.KEYCODE_1 -> { onShortcut("draw"); return true }
            KeyEvent.KEYCODE_2 -> { onShortcut("erase"); return true }
            KeyEvent.KEYCODE_3 -> { onShortcut("select"); return true }
            KeyEvent.KEYCODE_4 -> { onShortcut("pan"); return true }
        }
        if (event.isCtrlPressed && keyCode == KeyEvent.KEYCODE_Z) { if (event.isShiftPressed) onRedo() else onUndo(); return true }
        if (event.isCtrlPressed && keyCode == KeyEvent.KEYCODE_Y) { onRedo(); return true }
        if (event.isCtrlPressed && keyCode in listOf(KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_V)) { onShortcut(when (keyCode) { KeyEvent.KEYCODE_C -> "copy"; KeyEvent.KEYCODE_X -> "cut"; else -> "paste" }); return true }
        if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL) { onShortcut("delete"); return true }
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) { onSelection(null); return true }
        return super.onKeyDown(keyCode, event)
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean { if (keyCode == KeyEvent.KEYCODE_SPACE) { spacePan = false; return true }; return super.onKeyUp(keyCode, event) }
    override fun onWindowVisibilityChanged(visibility: Int) { if (visibility != VISIBLE) commitCamera(); super.onWindowVisibilityChanged(visibility) }
    override fun onDetachedFromWindow() { commitCamera(); removeCallbacks(longPress); stroke = null; miniJob?.cancel(); miniBitmap?.recycle(); miniBitmap = null; miniStage = null; super.onDetachedFromWindow() }
    companion object {
        fun tileColor(tile: TileCode, kind: LayerKind): Int = if (kind == LayerKind.MAPCHIP) Color.rgb(72, 89, 124) else when ((tile as? TileCode.Number)?.value) {
            65 -> Color.rgb(182, 65, 81); 56, 57 -> Color.rgb(158, 120, 28)
            in 97..106 -> Color.rgb(54, 110, 97); 52 -> Color.rgb(34, 108, 170)
            in 66..74 -> Color.rgb(133, 76, 153); 53, 54 -> Color.rgb(168, 65, 43)
            else -> Color.rgb(61, 92, 119)
        }
    }
}
