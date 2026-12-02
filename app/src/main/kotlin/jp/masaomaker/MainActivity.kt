package jp.masaomaker

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import jp.masaomaker.core.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

open class MainActivity : ComponentActivity() {
    private var editor: EditorViewModel? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        EditorDiagnostics.activityOpen()
        super.onCreate(savedInstanceState); enableEdgeToEdge()
        setContent {
            val model: EditorViewModel = viewModel(); editor = model
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xff7AE4CF))
            else lightColorScheme(primary = Color(0xff006D63), secondary = Color(0xff526A78))) {
                MakerApp(model)
            }
        }
    }
    override fun onStop() { editor?.save(); super.onStop() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun MakerApp(model: EditorViewModel) {
    EditorDiagnostics.appCompose()
    val state by model.state.collectAsStateWithLifecycle()
    ReportDrawnWhen { !state.loading && (state.workspace == null || state.renderedProjectId == state.workspace?.project?.id) }
    var exportRequest by rememberSaveable { mutableStateOf<String?>(null) }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::import) }
    val spriteFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importSprite) }
    val imageFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::importProjectImage) }
    val repairedFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::repairLocal) }
    val publishFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let(model::exportPublish) }
    val analysisInput = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(model::previewAnalysisArchive) }
    val analysisOutput = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let(model::exportAnalysisArchive) }
    val archiveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val request = exportRequest; if (uri != null && request != null) model.exportArchive(request, uri)
    }
    val exportJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val request = exportRequest; if (uri != null && request != null) model.export(request, uri, false)
    }
    val exportHtml = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        val request = exportRequest; if (uri != null && request != null) model.export(request, uri, true)
    }
    val export: (String, Boolean) -> Unit = { id, html -> model.previewExport(id, html) }
    val archive: (String) -> Unit = { id -> exportRequest = id; archiveFile.launch("project.masao-project") }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            if (state.loading) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else if (state.workspace == null) Library(state, model, { importFile.launch(arrayOf("application/json", "text/html", "text/plain", "application/octet-stream", "application/zip")) }, export, archive)
            else Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (state.runtime == null) 1f else 0f }) {
                Editor(state, model, export, archive, { imageFile.launch(arrayOf("image/*")) }) { spriteFile.launch(arrayOf("image/*")) }
            }
            state.runtime?.let { TestPlayScreen(it, model) }
        }
    }
    if (state.remoteImport.visible) RemoteImportDialog(state.remoteImport, model)
    state.localImport?.let { preview ->
        AlertDialog(onDismissRequest = model::dismissLocalImport, title = { Text("取込作品の形式を選択") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("${preview.detection.status} · ${preview.detection.confidence}")
                preview.detection.evidence.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                Text("既存作品は変更しません。選んだ作品形式の原本で新しいProjectを検証します。")
                RuntimeFamily.entries.forEach { family -> OutlinedButton(onClick = { model.acceptLocalImport(family) }, enabled = !state.busy) { Text("${family.label}として取り込む") } }
            }
        }, confirmButton = { TextButton(onClick = model::dismissLocalImport) { Text("キャンセル") } })
    }
    if (state.publish.visible) PublishDialog(state.publish, model) { publishFile.launch("masao-web-package.zip") }
    if (state.analysisArchive.visible) AnalysisArchiveDialog(state.analysisArchive, model,
        { analysisInput.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }, { analysisOutput.launch("analysis.masao-analysis") })
    if (state.assetRepair.visible) AssetRepairDialog(state.assetRepair, model) { repairedFile.launch(arrayOf("image/*", "audio/*", "application/octet-stream")) }
    state.counterfactualPrompt?.let { CounterfactualDialog(it,model) }
    if (state.importRecovery != null && !state.remoteImport.visible && !state.publish.visible && state.runtime == null) AlertDialog(
        onDismissRequest = model::discardImportRecovery, title = { Text("前回のURL解析を再開") },
        text = { Text("${state.importRecovery!!.originalUrl}\n取得ページは保存していません。URLを再取得し、前回の候補を照合します。") },
        confirmButton = { TextButton(onClick = model::resumeImportRecovery) { Text("再解析する") } },
        dismissButton = { TextButton(onClick = model::discardImportRecovery) { Text("破棄する") } })
    state.exportPreview?.let { preview -> AlertDialog(onDismissRequest = model::dismissExportPreview,
        title = { Text("${preview.report.runtimeFamily.label} Original Runtime · ${preview.report.status}") },
        text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            Text("Editorはより多くのステージを保持できます。公開作品は原本CanvasMasao.jsで動作する形式を書き出します。")
            if (preview.report.findings.isEmpty()) Text("静的検証で互換性の問題は見つかりませんでした。")
            preview.report.findings.forEach { finding -> TextButton(onClick = { model.navigateCompatibility(preview.id, finding) }) {
                Text("${finding.severity}: ${finding.message}", color = if (finding.severity == CompatibilitySeverity.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            } }
        } }, dismissButton = { TextButton(onClick = model::dismissExportPreview) { Text("閉じる") } },
        confirmButton = { TextButton(enabled = preview.report.canExport, onClick = {
            exportRequest = preview.id; model.dismissExportPreview()
            if (preview.html) exportHtml.launch("stage.html") else exportJson.launch("stage.masao.json")
        }) { Text("${if (preview.html) "HTML" else "JSON"}を書き出す") } }) }
    state.error?.let { message -> AlertDialog(onDismissRequest = model::dismissError, title = { Text("お知らせ") },
        text = { Text(message) }, confirmButton = { TextButton(onClick = model::dismissError) { Text("閉じる") } }) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun Library(state: AppState, model: EditorViewModel, import: () -> Unit, export: (String, Boolean) -> Unit, archive: (String) -> Unit) {
    var importMenu by remember { mutableStateOf(false) }
    var new by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<ProjectSummary?>(null) }
    var deleting by remember { mutableStateOf<ProjectSummary?>(null) }
    Scaffold(topBar = { TopAppBar(title = { Column { Text("マイステージ"); Text("Canvasまさお · つくる、保存する、またつづける", fontSize = 12.sp) } },
        actions = { Box { TextButton(onClick = { importMenu = true }) { Text("読込") }
            DropdownMenu(expanded = importMenu, onDismissRequest = { importMenu = false }) {
                DropdownMenuItem(text = { Text("ファイルから読込") }, onClick = { importMenu = false; import() })
                DropdownMenuItem(text = { Text("Project Archiveから読込") }, onClick = { importMenu = false; import() })
                DropdownMenuItem(text = { Text("URLから読込") }, onClick = { importMenu = false; model.openRemoteImport() })
            }
        } }) },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { new = true }, icon = { Text("＋", fontSize = 24.sp) }, text = { Text("新しいステージ") }) }) { padding ->
        if (state.index.isEmpty()) Column(Modifier.fillMaxSize().padding(padding).padding(28.dp), verticalArrangement = Arrangement.Center) {
            Text("アイデアを、\nステージに。", style = MaterialTheme.typography.headlineLarge)
            Spacer(Modifier.height(16.dp)); Text("新しいステージを作って、パーツを置いてみましょう。\n指2本で移動・ズームできます。")
            Spacer(Modifier.height(24.dp)); Text("素材画像はエディタの「その他」から読み込めます。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.libraryErrors.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
        } else LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 100.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.libraryErrors.isNotEmpty()) item { Text(state.libraryErrors.joinToString("\n"), color = MaterialTheme.colorScheme.error) }
            items(state.index, key = { it.id }) { project ->
                var menu by remember { mutableStateOf(false) }
                ElevatedCard(Modifier.fillMaxWidth().clickable { model.open(project.id) }) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Thumbnail(project.overview, Modifier.size(100.dp, 68.dp))
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(project.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${project.width} × ${project.height} · ${project.stages}ステージ", style = MaterialTheme.typography.bodySmall)
                            Text(SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN).format(Date(project.modifiedAt)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Box {
                            SymbolButton("⋮", "ステージの操作", { menu = true })
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("名前を変更") }, onClick = { menu = false; rename = project })
                                DropdownMenuItem(text = { Text("複製") }, onClick = { menu = false; model.duplicate(project.id) })
                                DropdownMenuItem(text = { Text("素材込みバックアップ") }, onClick = { menu = false; archive(project.id) })
                                DropdownMenuItem(text = { Text("Web公開Package") }, onClick = { menu = false; model.previewPublish(project.id) })
                                DropdownMenuItem(text = { Text("解析Archive") }, onClick = { menu = false; model.openAnalysisArchive(project.id) })
                                DropdownMenuItem(text = { Text("JSONを書き出す") }, onClick = { menu = false; export(project.id, false) })
                                DropdownMenuItem(text = { Text("HTMLを書き出す") }, onClick = { menu = false; export(project.id, true) })
                                DropdownMenuItem(text = { Text("削除", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; deleting = project })
                            }
                        }
                    }
                }
            }
        }
    }
    if (new) NewProjectDialog({ new = false }) { title, width, height, family -> new = false; model.create(title, width, height, family) }
    rename?.let { project -> NameDialog(project.title, { rename = null }) { title -> rename = null; model.rename(project.id, title) } }
    deleting?.let { project -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text("ステージを削除") },
        text = { Text("「${project.title}」と保存された履歴・素材を削除します。") },
        dismissButton = { TextButton(onClick = { deleting = null }) { Text("キャンセル") } },
        confirmButton = { TextButton(onClick = { deleting = null; model.delete(project.id) }) { Text("削除") } }) }
}

@Composable private fun Thumbnail(overview: Overview, modifier: Modifier) {
    Canvas(modifier.background(Color(0xff10232B), RoundedCornerShape(8.dp))) {
        for (y in 0 until overview.height) for (x in 0 until overview.width) drawRect(Color(overview.colors[y * overview.width + x]),
            topLeft = androidx.compose.ui.geometry.Offset(x * size.width / overview.width, y * size.height / overview.height),
            size = androidx.compose.ui.geometry.Size((size.width / overview.width).coerceAtLeast(1f), (size.height / overview.height).coerceAtLeast(1f)))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun Editor(state: AppState, model: EditorViewModel, export: (String, Boolean) -> Unit, archive: (String) -> Unit, importImage: () -> Unit, importSprite: () -> Unit) { return PerformanceSections.span("EditorFirstCompose") {
    EditorDiagnostics.mark("firstEditorCompose")
    SideEffect { if (EditorDiagnostics.enabled) EditorDiagnostics.editorCompositions++ }
    val workspace = state.workspace ?: return; val session = workspace.session; val stage = workspace.project.stages[session.stage]
    // Side panels do not consume camera coordinates. Keep their identity during high-rate pan/pinch.
    val projection = state.copy(saveStatus = "", runtime = null, workspace = workspace.copy(session = session.copy(camera = Camera())))
    val panelState = remember(projection) { projection }
    var sheet by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var catalogOpen by rememberSaveable { mutableStateOf(false) }
    var catalogInitialKey by rememberSaveable { mutableStateOf<String?>(null) }
    val openCatalog: (String?) -> Unit = { key -> sheet = null; model.inspect(null); catalogInitialKey = key; catalogOpen = true }
    var playWarnings by remember { mutableStateOf(false) }
    var collapsed by rememberSaveable { mutableStateOf(false) }
    var threePanels by remember { mutableStateOf(false) }
    var panelsAvailable by remember { mutableStateOf(false) }
    LaunchedEffect(state.analysis.panel, threePanels) {
        if (threePanels && sheet == "analysis") sheet = null
        else if (state.analysis.panel && !threePanels) sheet = "analysis"
        else if (!state.analysis.panel && sheet == "analysis") sheet = null
    }
    val density = LocalDensity.current
    val adaptive = currentWindowAdaptiveInfo()
    val window = adaptive.windowSizeClass
    var contentOrigin by remember { mutableStateOf(Offset.Zero) }
    BackHandler(enabled = state.runtime == null) { model.back() }
    Scaffold(topBar = { TopAppBar(navigationIcon = { SymbolButton("‹", "マイステージへ戻る", model::back) },
        title = { Column { Text(workspace.project.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            Text("${state.saveStatus} · ${stage.width}×${stage.height}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall) } },
        actions = {
            TextButton(onClick = { if (Validator.inspect(workspace.project, session.stage).isNotEmpty() || ConstructionParameters.issues(workspace.project).isNotEmpty()) playWarnings = true else model.play() }, enabled = !state.busy) { Text("▶ Play") }
            SymbolButton("↶", "元に戻す", model::undo, session.history.undo.isNotEmpty())
            SymbolButton("↷", "やり直す", model::redo, session.history.redo.isNotEmpty())
            Box {
                SymbolButton("⋮", "その他", { menu = true })
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("今すぐ保存") }, onClick = { menu = false; model.save() })
                    DropdownMenuItem({ Text("レイヤー・ステージ・設定") }, onClick = { menu = false; sheet = "inspector" })
                    DropdownMenuItem({ Text("設定項目一覧（まさおコンストラクション）") }, onClick = { menu = false; openCatalog(null) })
                    DropdownMenuItem({ Text("Analysis・プレイ記録") }, onClick = { menu = false; model.analysis { it.copy(panel = true) }; if (!threePanels) sheet = "analysis" })
                    DropdownMenuItem({ Text("このレイヤーの素材画像を読込") }, onClick = { menu = false; importSprite() })
                    DropdownMenuItem({ Text("背景・タイトル用の画像を読込") }, onClick = { menu = false; importImage() })
                    DropdownMenuItem({ Text("素材込みバックアップ") }, onClick = { menu = false; archive(workspace.project.id) })
                    DropdownMenuItem({ Text("Web公開Package") }, onClick = { menu = false; model.previewPublish(workspace.project.id) })
                    DropdownMenuItem({ Text("解析Archive") }, onClick = { menu = false; model.openAnalysisArchive(workspace.project.id) })
                    DropdownMenuItem({ Text("JSONを書き出す") }, onClick = { menu = false; export(workspace.project.id, false) })
                    DropdownMenuItem({ Text("HTMLを書き出す") }, onClick = { menu = false; export(workspace.project.id, true) })
                    if (panelsAvailable) DropdownMenuItem({ Text(if (collapsed) "パネルを展開" else "パネルを折りたたむ") }, onClick = { menu = false; collapsed = !collapsed })
                    DropdownMenuItem({ Text(if (session.showMinimap) "ミニマップを隠す" else "ミニマップを表示") }, onClick = { menu = false; model.minimap(!session.showMinimap) })
                }
            }
        }) }) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).onGloballyPositioned { contentOrigin = it.positionInWindow() }) {
            val verticalHinge = adaptive.windowPosture.hingeList.firstOrNull { it.isVertical && (it.isSeparating || it.isOccluding) }
            val horizontalHinge = adaptive.windowPosture.hingeList.firstOrNull { !it.isVertical && (it.isSeparating || it.isOccluding) }
            val hingeLeft = with(density) { ((verticalHinge?.bounds?.left ?: 0f) - contentOrigin.x).toDp() }.coerceIn(0.dp, maxWidth)
            val hingeRight = with(density) { ((verticalHinge?.bounds?.right ?: 0f) - contentOrigin.x).toDp() }.coerceIn(0.dp, maxWidth)
            val hingeSplit = verticalHinge != null && hingeLeft >= 180.dp && maxWidth - hingeRight >= 160.dp
            val contentHeight = horizontalHinge?.let { with(density) { (it.bounds.top - contentOrigin.y).toDp() }.coerceIn(0.dp, maxHeight) } ?: maxHeight
            val expandedLayout = if(hingeSplit) EditorLayout.TWO_PANE else if (!window.isWidthAtLeastBreakpoint(600)) EditorLayout.COMPACT else LayoutPolicy.choose(maxWidth.value, contentHeight.value, density.fontScale)
            SideEffect { panelsAvailable = expandedLayout != EditorLayout.COMPACT }
            val layout = if (collapsed) EditorLayout.COMPACT else expandedLayout
            LaunchedEffect(state.focusedParameter, layout) { state.focusedParameter?.let { key ->
                if (ConstructionParameters.find(key) != null) openCatalog(key)
                else if (layout != EditorLayout.THREE_PANE) sheet = "inspector"
            } }
            val twoPane = layout != EditorLayout.COMPACT
            val threePane = layout == EditorLayout.THREE_PANE
            SideEffect { threePanels = threePane }
            val short = contentHeight < 380.dp
            Row(Modifier.fillMaxWidth().height(contentHeight).then(if(hingeSplit && !twoPane) Modifier.padding(start = hingeRight) else Modifier)) {
                if (twoPane) Surface(Modifier.fillMaxHeight().then(if(hingeSplit) Modifier.width(hingeLeft) else Modifier.weight(if (threePane) .24f else .26f)).semantics { contentDescription = "パーツパネル" }, tonalElevation = 2.dp) { PartsPanel(panelState, model) }
                if (hingeSplit && twoPane) Spacer(Modifier.width(hingeRight - hingeLeft))
                Column(Modifier.fillMaxHeight().weight(if (threePane) .50f else if (twoPane) .74f else 1f)) {
                    AndroidView(factory = { context -> StageCanvasView(context).apply {
                        onCommand = model::execute; onCamera = model::camera; onPick = model::select; onInspect = model::inspect
                        onUndo = model::undo; onRedo = model::redo
                        onRectangle = model::rectangle; onFill = model::fill; onSelection = model::selection; onMove = { model.moveSelection(it) }
                        onShortcut = model::shortcut
                        onAnalysisHit = model::analysisHit
                        onFirstReadyDraw = model::editorRendered
                    } }, update = { it.stylusDraw = state.stylusDraw; it.bind(workspace, state.sprites); it.bindAnalysis(state.analysis) }, modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds())
                    if (!short) RecentRow(panelState, model)
                    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    SelectionBar(panelState, model)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { sheet = "parts" }, modifier = Modifier.padding(end = 8.dp), contentPadding = PaddingValues(horizontal = 20.dp)) { Text("パーツ", fontWeight = FontWeight.Bold) }
                        TextButton(onClick = { model.analysis { it.copy(panel = true) }; if (!threePane) sheet = "analysis" }) { Text("解析") }
                        Tool.entries.forEach { tool ->
                            val label = when (tool) { Tool.DRAW -> "描く"; Tool.ERASE -> "消す"; Tool.PAN -> "パン"; Tool.PICK -> "取得"; Tool.RECTANGLE -> "矩形"; Tool.FILL -> "塗る"; Tool.SELECT -> "選択"; Tool.MOVE -> "範囲移動" }
                            if (tool == session.tool) FilledTonalButton(onClick = { model.tool(tool) }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(label) }
                            else TextButton(onClick = { model.tool(tool) }) { Text(label) }
                        }
                        TextButton(onClick = model::save) { Text("保存") }
                    }
                }
                if (threePane) Surface(Modifier.fillMaxHeight().weight(.26f).semantics { contentDescription = if (state.analysis.panel) "Analysisパネル" else "Inspectorパネル" }, tonalElevation = 2.dp) {
                    Column { Row { TextButton(onClick = { model.analysis { it.copy(panel = false) } }) { Text("Inspector") }; TextButton(onClick = { model.analysis { it.copy(panel = true) } }) { Text("Analysis") } }
                        if (state.analysis.panel) AnalysisPanel(panelState, model) else Inspector(panelState, model, openCatalog)
                    }
                }
            }
        }
    }
    if (playWarnings) AlertDialog(onDismissRequest = { playWarnings = false }, title = { Text("Test Play前の確認") },
        text = { Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            Validator.inspect(workspace.project, session.stage).forEach { Text("${it.severity}: ${it.message}") }
            ConstructionParameters.issues(workspace.project).forEach { Text(it.message) }
        } }, dismissButton = { TextButton(onClick = { playWarnings = false }) { Text("編集に戻る") } },
        confirmButton = { TextButton(onClick = { playWarnings = false; model.play() }) { Text("それでも実行") } })
    // A layout change can recreate the sheet after a full dialog. Keep that dialog foremost.
    if (state.runtime == null && !state.analysisArchive.visible && !state.publish.visible && !state.remoteImport.visible &&
        (sheet != null || state.inspected != null)) ModalBottomSheet(
        modifier = Modifier.avoidDialogHinge(),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = sheet == "analysis"),
        onDismissRequest = { sheet = null; model.inspect(null); model.analysis { it.copy(panel = false) } }) {
        Box(Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(bottom = 24.dp)) {
            if (sheet == "parts") PartsPanel(panelState, model) { sheet = null }
            else if (sheet == "analysis") AnalysisPanel(panelState, model)
            else Inspector(panelState, model, openCatalog)
        }
    }
    if (catalogOpen) ConstructionSettingsScreen(state, model, catalogInitialKey) {
        catalogOpen = false; catalogInitialKey = null; model.clearFocusedParameter()
    }
    }
}

@Composable private fun RecentRow(state: AppState, model: EditorViewModel) {
    val workspace = state.workspace ?: return
    val kind = workspace.project.stages[workspace.session.stage].layers[workspace.session.layer].kind
    val parts = remember(workspace.project.runtimeFamily, workspace.project.advancedExtra, kind) { Parts.forLayer(workspace.project, kind) }
    LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        item { Text("最近", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelMedium) }
        items(workspace.session.recent.filter { tile -> parts.any { it.tile == tile } }) { tile ->
            val part = parts.first { it.tile == tile }
            PartButton(part, state, Modifier.padding(2.dp)) { model.select(tile) }
        }
    }
}

@Composable private fun SelectionBar(state: AppState, model: EditorViewModel) {
    val rect = state.workspace?.session?.selection
    if (rect == null && state.clipboard == null) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).semantics { contentDescription = "選択範囲の操作" }, verticalAlignment = Alignment.CenterVertically) {
        if (rect != null) {
            Text("${rect.width}×${rect.height}", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelSmall)
            TextButton(onClick = { model.copySelection() }, enabled = !state.busy) { Text("コピー") }
            TextButton(onClick = { model.copySelection(true) }, enabled = !state.busy) { Text("切り取り") }
            TextButton(onClick = { model.tool(Tool.MOVE) }, enabled = !state.busy) { Text("ドラッグ移動") }
            TextButton(onClick = { model.moveSelection(Cell(rect.right, rect.top), true) }, enabled = !state.busy) { Text("右へ複製") }
            TextButton(onClick = model::deleteSelection, enabled = !state.busy) { Text("範囲削除") }
            TextButton(onClick = { model.flipSelection(true) }, enabled = !state.busy) { Text("左右反転") }
            TextButton(onClick = { model.flipSelection(false) }, enabled = !state.busy) { Text("上下反転") }
            TextButton(onClick = { model.selection(null) }) { Text("選択解除") }
        }
        TextButton(onClick = { model.paste() }, enabled = state.clipboard != null && !state.busy) { Text("貼り付け") }
    }
}

@Composable private fun PartsPanel(state: AppState, model: EditorViewModel, close: (() -> Unit)? = null) {
    SideEffect { if (EditorDiagnostics.enabled) EditorDiagnostics.partsCompositions++ }
    val w = state.workspace ?: return; val kind = w.project.stages[w.session.stage].layers[w.session.layer].kind
    val parts = remember(w.project.runtimeFamily, kind, w.project.advancedExtra) { Parts.forLayer(w.project, kind) }
    var category by remember(kind) { mutableStateOf("すべて") }
    var search by remember { mutableStateOf("") }
    val categories = listOf("すべて", "最近", "お気に入り") + parts.map { it.category }.distinct()
    Column(Modifier.fillMaxSize().padding(10.dp)) {
        Text("パーツライブラリ", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(top = 8.dp), placeholder = { Text("パーツを検索") }, singleLine = true)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(categories) { item -> FilterChip(selected = category == item, onClick = { category = item }, label = { Text(item) }) }
        }
        val filtered = parts.filter { part -> (category == "すべて" || category == part.category || category == "最近" && part.tile in w.session.recent || category == "お気に入り" && Parts.key(part.tile) in state.favorites) &&
            (search.isBlank() || part.matches(search)) }
        LazyVerticalGrid(columns = GridCells.Adaptive(76.dp), modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(filtered) { part -> PartButton(part, state, Modifier.fillMaxWidth()) { model.select(part.tile); close?.invoke() } }
        }
        TextButton(onClick = { model.favorite(w.session.selected) }) { Text(if (Parts.key(w.session.selected) in state.favorites) "★ 選択パーツのお気に入りを解除" else "☆ 選択パーツをお気に入りへ") }
        Text(if ("${w.session.stage}-${w.session.layer}" in state.sprites) "素材を使用" else "このレイヤーの素材未読込 · 元のコードで表示",
            style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable private fun PartButton(part: Part, state: AppState, modifier: Modifier = Modifier, mirrorOverride: Boolean? = null, onClick: () -> Unit) {
    val w = state.workspace ?: return
    val image = state.sprites["${w.session.stage}-${w.session.layer}"]
    val spriteRenderer = remember { EditorSpriteRenderer() }
    val selected = w.session.selected == part.tile
    val kind = w.project.stages[w.session.stage].layers[w.session.layer].kind
    Surface(modifier.widthIn(min = 64.dp).heightIn(min = 64.dp).semantics { contentDescription = part.name + if (selected) " 選択中" else "" }
        .clickable(onClick = onClick), color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(10.dp), border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null) {
        Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val preview = if (kind == LayerKind.MAIN) remember(w.project.runtimeFamily, w.project.parameters, w.session.stage, w.project.stages.size, part.tile) { (part.tile as? TileCode.Number)?.value?.let { SpritePreviews.catalog(w.project, w.session.stage).getOrNull(it) } } else null
            val frame = if (kind == LayerKind.MAIN) preview?.frame ?: Parts.sprite(w.project, part.tile) else part.sprite
            Canvas(Modifier.size(32.dp)) {
                drawIntoCanvas { target -> spriteRenderer.draw(target.nativeCanvas, image, part.tile, kind, preview, frame,
                    0f, 0f, size.width, mirrorOverride = mirrorOverride, fitInCell = true) }
            }
            Text(part.name, maxLines = 2, fontSize = 10.sp, lineHeight = 12.sp, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable private fun Inspector(state: AppState, model: EditorViewModel, openCatalog: (String?) -> Unit) {
    SideEffect { if (EditorDiagnostics.enabled) EditorDiagnostics.inspectorCompositions++ }
    val w = state.workspace ?: return; val s = w.session; val stage = w.project.stages[s.stage]
    var key by remember { mutableStateOf("") }; var value by remember { mutableStateOf("") }
    var deleteLayer by remember { mutableStateOf(false) }
    val rawRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(state.focusedParameter) { if (state.focusedParameter?.let { ConstructionParameters.find(it) == null } == true) { kotlinx.coroutines.delay(150); rawRequester.bringIntoView() } }
    val validation = remember(w.project, s.stage) { Validator.inspect(w.project, s.stage) }
    val parameterIssues = remember(w.project.parameters) { ConstructionParameters.issues(w.project) }
    LaunchedEffect(key, w.project.parameters[key]) { value = w.project.parameters[key].orEmpty() }
    LaunchedEffect(state.focusedParameter) { state.focusedParameter?.takeIf { ConstructionParameters.find(it) == null }?.let { key = it; value = w.project.parameters[it].orEmpty() } }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("ステージ・レイヤー・設定", style = MaterialTheme.typography.titleLarge)
        Text("作品形式：${w.project.runtimeFamily.label}", style = MaterialTheme.typography.labelLarge)
        if (w.project.runtimeProfile.feature(RuntimeFeature.Prediction) != Capability.Supported) Text("2.8の物理予測・Reachabilityは未検証です。実測の位置Traceは記録できます。Exact / 比較Replayは未対応です。", style = MaterialTheme.typography.bodySmall)
        ImportSourceInfo(w.project)
        TextButton(onClick = { model.previewPublish(w.project.id) }) { Text("素材の検査・修復 / Web公開Package") }
        state.inspected?.let { cell ->
            Text("座標 ${cell.x}, ${cell.y} · コード ${stage.layers[s.layer][cell]?.let(Parts::label) ?: "範囲外"}")
            stage.layers[s.layer][cell]?.let { tile -> TextButton(onClick = { model.select(tile); model.inspect(null) }, enabled = w.project.runtimeProfile.tile(tile, stage.layers[s.layer].kind) == Capability.Supported) { Text("このパーツを選ぶ") } }
            val support = remember(w.project, s.stage, cell) { PlayFromHere.support(w.project, s.stage, cell) }
            Button(onClick = { model.playFromHere(cell) }, enabled = support.supported && !state.busy) { Text("Test from ${cell.x},${cell.y}") }
            support.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        val selectedTile = state.inspected?.let { stage.layers[s.layer][it] } ?: s.selected
        Text("${w.project.runtimeFamily.label}: ${w.project.runtimeProfile.tile(selectedTile, stage.layers[s.layer].kind)}", style = MaterialTheme.typography.labelMedium)
        val definition = Parts.forLayer(w.project, stage.layers[s.layer].kind).firstOrNull { it.tile == selectedTile }
        var mirrored by remember(selectedTile) { mutableStateOf<Boolean?>(null) }
        definition?.let { part ->
            PartButton(part, state, Modifier.width(96.dp), mirrorOverride = mirrored) { model.select(part.tile) }
            TextButton(onClick = { val base = (selectedTile as? TileCode.Number)?.value?.let { SpritePreviews.catalog(w.project, w.session.stage).getOrNull(it)?.mirror } ?: false; mirrored = !(mirrored ?: base) }) { Text("表示方向を反転（プレビューのみ）") }
        }
        Text(definition?.name ?: "コード ${Parts.label(selectedTile)}", style = MaterialTheme.typography.titleMedium)
        definition?.let { Text(it.description, style = MaterialTheme.typography.bodySmall)
            if (it.parameters.isNotEmpty()) Text("関連param（プロジェクト共通）: ${it.parameters.joinToString()}", style = MaterialTheme.typography.bodySmall) }
        Row(Modifier.horizontalScroll(rememberScrollState())) { w.project.stages.indices.forEach { i ->
            FilterChip(i == s.stage, { model.switchStage(i) }, { Text("Stage ${i + 1}") }, Modifier.padding(end = 8.dp))
        } }
        stage.layers.forEachIndexed { i, layer ->
            FilterChip(i == s.layer, { model.switchLayer(i) }, { Text("${i + 1} · ${if (layer.kind == LayerKind.MAIN) "メイン" else "背景"}") })
        }
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(s.layerKey !in s.hidden, model::visibility); Text("表示", Modifier.padding(start = 8.dp)) }
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(s.layerKey in s.locked, model::lock); Text("編集をロック", Modifier.padding(start = 8.dp)) }
        Text("編集表示の濃度 ${(100 * (s.opacity[s.layerKey] ?: 1f)).toInt()}%", style = MaterialTheme.typography.labelMedium)
        Slider(s.opacity[s.layerKey] ?: 1f, model::opacity, modifier = Modifier.semantics { contentDescription = "レイヤーの編集表示の濃度" })
        Row {
            TextButton(onClick = model::addBackgroundLayer, enabled = !state.busy && w.project.runtimeProfile.feature(RuntimeFeature.BackgroundLayer) == Capability.Supported) { Text("背景を追加") }
            if (stage.layers[s.layer].kind == LayerKind.MAPCHIP) TextButton(onClick = { deleteLayer = true }, enabled = !state.busy) { Text("背景を削除") }
        }
        validation.forEach { issue -> TextButton(onClick = { model.navigate(issue) }) { Text("${issue.severity}: ${issue.message}", style = MaterialTheme.typography.bodySmall) } }
        parameterIssues.forEach { issue -> TextButton(onClick = { openCatalog(issue.key) }) {
            Text(issue.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        } }
        HorizontalDivider(); Text("画像素材", style = MaterialTheme.typography.titleMedium)
        Text("配置を残して標準画像に戻します。元に戻す（Undo）で読込画像も復元できます。", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = model::resetLayerSprite, enabled = !state.busy && ImageResets.layer(w.project, s.stage, s.layer) != null, modifier = Modifier.fillMaxWidth()) {
            Text("このレイヤーの画像を標準に戻す")
        }
        OutlinedButton(onClick = model::resetBackgroundImages, enabled = !state.busy && ImageResets.background(w.project) != null, modifier = Modifier.fillMaxWidth()) {
            Text("背景・タイトル用の画像をリセット")
        }
        HorizontalDivider(); Text("まさおコンストラクションの設定", style = MaterialTheme.typography.titleMedium)
        var showFamilyAnalysis by remember { mutableStateOf(false) }
        TextButton(onClick = { showFamilyAnalysis = !showFamilyAnalysis }) { Text("他の作品形式との互換性を調べる") }
        if (showFamilyAnalysis) {
            val target = RuntimeFamily.entries.first { it != w.project.runtimeFamily }
            val result = remember(w.project, target) { FamilyConversion.analyze(w.project, target) }
            Text("${target.label}への互換性解析 · ${if (result.losslessCandidate) "Lossless candidate" else "未対応／未検証の要素あり"}")
            Text("原作品は変更しません。変換コピーの作成は未実装です。", style = MaterialTheme.typography.bodySmall)
            result.findings.forEach { Text(it.message, style = MaterialTheme.typography.bodySmall) }
        }
        Text("ゲームの標準設定は設定項目一覧で変更できます。", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { openCatalog(null) }, modifier = Modifier.fillMaxWidth()) { Text("設定項目一覧（${w.project.runtimeProfile.parameterCatalog.size}対応項目）") }
        HorizontalDivider(); Text("エディタの操作・表示", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(state.stylusDraw, model::stylusMode); Text("ペンで描画・指でパン") }
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(state.telemetryEnabled, model::telemetry); Text("Test Playのプレイ記録（標準は無効）") }
        if (w.project.localAssets.isNotEmpty()) { Text("プロジェクト画像（filename_* paramから参照）", style = MaterialTheme.typography.labelMedium); w.project.localAssets.keys.forEach { Text(it, style = MaterialTheme.typography.bodySmall) } }
        HorizontalDivider(); Text("拡張設定（Raw Parameter）", style = MaterialTheme.typography.titleMedium)
        Text("設定項目一覧にない拡張paramを編集できます。標準項目は設定項目一覧で編集します。", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(key, { key = it; value = w.project.parameters[it].orEmpty() }, label = { Text("param名") }, modifier = Modifier.fillMaxWidth().bringIntoViewRequester(rawRequester), singleLine = true)
        val standardField = ConstructionParameters.find(key.trim())
        if (standardField != null) {
            Text("${standardField.key} はまさおコンストラクションの標準設定です。", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { openCatalog(standardField.key) }, modifier = Modifier.fillMaxWidth()) { Text("この項目を設定一覧で開く") }
        } else {
            OutlinedTextField(value, { value = it }, label = { Text("値") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { model.parameter(key.trim(), value) }, enabled = key.isNotBlank() && !MasaoAdapter.isMapParameter(key.trim())) { Text("適用（Undo可能）") }
        }
        w.project.parameters.filterKeys { !MasaoAdapter.isMapParameter(it) && ConstructionParameters.find(it) == null }.entries.take(100).forEach { (k, v) ->
            TextButton(onClick = { key = k; value = v }) { Text("$k = $v", maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
    if (deleteLayer) AlertDialog(onDismissRequest = { deleteLayer = false }, title = { Text("背景レイヤーを削除") }, text = { Text("この背景を削除します。Undoで復元できます。") },
        dismissButton = { TextButton(onClick = { deleteLayer = false }) { Text("キャンセル") } }, confirmButton = { TextButton(onClick = { deleteLayer = false; model.deleteLayer() }) { Text("削除") } })
}

@Composable private fun SymbolButton(symbol: String, description: String, click: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = click, enabled = enabled, modifier = Modifier.semantics { contentDescription = description }) { Text(symbol, fontSize = 28.sp) }
}
@Composable private fun NameDialog(initial: String, dismiss: () -> Unit, confirm: (String) -> Unit) {
    var title by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = dismiss, title = { Text("名前を変更") }, text = { OutlinedTextField(title, { title = it.take(160) }, label = { Text("ステージ名") }) },
        dismissButton = { TextButton(onClick = dismiss) { Text("キャンセル") } },
        confirmButton = { TextButton(onClick = { confirm(title.trim()) }, enabled = title.isNotBlank()) { Text("変更") } })
}
@Composable private fun NewProjectDialog(dismiss: () -> Unit, confirm: (String, Int, Int, RuntimeFamily) -> Unit) {
    var title by remember { mutableStateOf("新しいステージ") }; var width by remember { mutableStateOf("180") }; var height by remember { mutableStateOf("30") }
    var family by remember { mutableStateOf(RuntimeFamily.FX) }
    val profile = RuntimeProfiles.get(family)
    val w = width.toIntOrNull(); val h = height.toIntOrNull()
    val valid = w != null && h != null && w in 1..4096 && h in 1..4096 && w.toLong() * h <= 1_000_000 && title.isNotBlank()
    AlertDialog(onDismissRequest = dismiss, title = { Text("新しいステージ") }, text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(title, { title = it.take(160) }, label = { Text("ステージ名") })
            Text("作品形式", style = MaterialTheme.typography.titleMedium)
            RuntimeFamily.entries.forEach { candidate ->
                Row(Modifier.clickable { family = candidate; profileForNewSize(candidate)?.let { width = it.first.toString(); height = it.second.toString() } }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(family == candidate, { family = candidate; profileForNewSize(candidate)?.let { width = it.first.toString(); height = it.second.toString() } })
                    Column { Text(candidate.label); Text("${candidate.label}系Canvasまさお作品を作成", style = MaterialTheme.typography.bodySmall) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(width, { width = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), label = { Text("横マス") }, singleLine = true, enabled = profile.fixedSize == null)
                OutlinedTextField(height, { height = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), label = { Text("縦マス") }, singleLine = true, enabled = profile.fixedSize == null)
            }
            Text(if (profile.fixedSize == null) "標準は180×30。合計100万セルまで。" else "Version 2.8は180×30固定・4ステージまでです。", style = MaterialTheme.typography.bodySmall)
        }
    }, dismissButton = { TextButton(onClick = dismiss) { Text("キャンセル") } }, confirmButton = { TextButton(onClick = { confirm(title.trim(), w!!, h!!, family) }, enabled = valid) { Text("作成") } })
}
private fun profileForNewSize(family: RuntimeFamily) = RuntimeProfiles.get(family).fixedSize


