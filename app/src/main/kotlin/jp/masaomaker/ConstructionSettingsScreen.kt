package jp.masaomaker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import jp.masaomaker.core.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun ConstructionSettingsScreen(state: AppState, model: EditorViewModel, initialKey: String? = null, close: () -> Unit) {
    val workspace = state.workspace ?: return
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var configuredOnly by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable(initialKey) { mutableStateOf(initialKey?.takeIf { ConstructionParameters.find(it) != null }) }
    var categoryMenu by remember { mutableStateOf(false) }
    val field = selected?.let(ConstructionParameters::find)
    val back = { if (selected != null) selected = null else close() }
    val parameters = workspace.project.parameters
    val results = remember(workspace.project.runtimeFamily, query, category, configuredOnly, parameters) {
        ConstructionParameters.search(query, category, if (configuredOnly) parameters.keys else null, workspace.project.runtimeFamily, parameters.keys)
    }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        val dark = isSystemInDarkTheme()
        SideEffect { window?.let {
            WindowCompat.getInsetsController(it, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        } }
        Surface(Modifier.fillMaxSize()) {
            Scaffold(Modifier.fillMaxSize().imePadding(), topBar = {
                TopAppBar(title = { Text(field?.key ?: "設定項目一覧", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { TextButton(onClick = back, modifier = Modifier.semantics { contentDescription = if (field == null) "設定一覧を閉じる" else "設定一覧へ戻る" }) { Text("‹ 戻る") } },
                    actions = {
                        TextButton(onClick = model::undo, enabled = workspace.session.history.undo.isNotEmpty() && !state.busy) { Text("Undo") }
                        TextButton(onClick = model::redo, enabled = workspace.session.history.redo.isNotEmpty() && !state.busy) { Text("Redo") }
                    })
            }) { padding ->
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
                    if (field != null) ConstructionSettingDetail(field, parameters[field.key], state.busy, model, workspace.project.runtimeFamily)
                    else Column(Modifier.widthIn(max = 960.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                        Text(if (workspace.project.runtimeFamily == RuntimeFamily.FX) "まさおコンストラクション · 全306項目" else "${workspace.project.runtimeFamily.label} · ${workspace.project.runtimeProfile.parameterCatalog.size}対応項目", style = MaterialTheme.typography.titleMedium)
                        Text("元資料の説明・初期値・有効範囲を参照して、現在のProjectへ設定します。未設定の項目を開くだけでは値を書き込みません。", style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("名前・説明・初期値を検索") }, singleLine = true,
                            trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("クリア") } })
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                TextButton(onClick = { categoryMenu = true }) { Text("${category ?: "すべての分類"} ▾") }
                                DropdownMenu(categoryMenu, onDismissRequest = { categoryMenu = false }) {
                                    DropdownMenuItem({ Text("すべての分類") }, { category = null; categoryMenu = false })
                                    ConstructionParameters.categories.forEach { name -> DropdownMenuItem({ Text(name) }, { category = name; categoryMenu = false }) }
                                }
                            }
                            Checkbox(configuredOnly, { configuredOnly = it }, Modifier.semantics { contentDescription = "設定済みだけ表示" })
                            Text("設定済み", style = MaterialTheme.typography.labelMedium)
                        }
                        Text("${results.size}件 · ${state.saveStatus}", style = MaterialTheme.typography.labelMedium)
                        LazyColumn(Modifier.weight(1f).semantics { contentDescription = "設定項目リスト" }, verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                            if (results.isEmpty()) item { Text("一致する設定項目はありません。") }
                            items(results, key = { it.key }) { entry ->
                                OutlinedCard(Modifier.fillMaxWidth().clickable { selected = entry.key }) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(entry.key, style = MaterialTheme.typography.titleSmall)
                                        Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(entry.category, style = MaterialTheme.typography.labelSmall)
                                        Text("${workspace.project.runtimeFamily.label}: ${entry.applicability(workspace.project.runtimeFamily)}", style = MaterialTheme.typography.labelSmall)
                                        Text("${entry.typeLabel} · 初期値「${entry.defaultValue}」", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(parameters[entry.key]?.let { "現在「$it」" } ?: "未設定", style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            item { Text(ConstructionParameters.notice, style = MaterialTheme.typography.bodySmall)
                                Text("出典：Documents/_設定項目初期値.html・InitialValue.js", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ConstructionSettingDetail(field: ConstructionParameter, current: String?, busy: Boolean, model: EditorViewModel, family: RuntimeFamily) {
    val support = field.applicability(family)
    val suggested = if (family == RuntimeFamily.FX) field.defaultValue else RuntimeCatalog.v28Creation[field.key]
    var value by rememberSaveable(field.key, current) { mutableStateOf(current ?: suggested.orEmpty()) }
    var fullDescription by rememberSaveable(field.key) { mutableStateOf(false) }
    val hasChoices = field.choices.isNotEmpty()
    var manualInput by rememberSaveable(field.key) { mutableStateOf(hasChoices && current != null && field.choice(current) == null) }
    var choiceDialog by rememberSaveable(field.key) { mutableStateOf(false) }
    LaunchedEffect(field.key, current) {
        if (hasChoices && current != null && field.choice(current) == null) manualInput = true
    }
    val option = field.choice(value)
    val error = if (hasChoices && !manualInput && option == null) "リストから選択してください。" else field.validationError(value, family, manualInput)
    Column(Modifier.widthIn(max = 840.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(field.name, style = MaterialTheme.typography.titleLarge)
        Text(field.category, style = MaterialTheme.typography.labelLarge)
        Text("${family.label}: $support")
        if (support != Capability.Supported) Text("未対応値は保存で保持します。通常設定として新規追加できません。", color = MaterialTheme.colorScheme.error)
        if (hasChoices) {
            if (field.choiceNotes.isNotBlank()) Text(field.choiceNotes)
        } else {
            Text(field.description.ifEmpty { "元資料に説明の記載はありません。" }, maxLines = if (fullDescription) Int.MAX_VALUE else 8, overflow = TextOverflow.Ellipsis)
            if (field.description.lineSequence().count() > 8) TextButton(onClick = { fullDescription = !fullDescription }) { Text(if (fullDescription) "説明を折りたたむ" else "説明全文を表示") }
            if (field.sharedWith.isNotEmpty()) Text("${field.sharedWith}と共通の説明・有効範囲です。", style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider()
        Text("${if (family == RuntimeFamily.FX) "型・有効範囲" else "FX資料の型・範囲（参考）"}：${field.typeLabel}")
        if (family == RuntimeFamily.V28) Text("2.8で確認済みの範囲だけを検査します。その他の範囲は未確認です。", style = MaterialTheme.typography.bodySmall)
        Text("${if (family == RuntimeFamily.FX) "資料" else "FX資料"}の初期値：${if (field.defaultValue.isEmpty()) "空文字" else "「${field.defaultValue}」"}")
        if (family == RuntimeFamily.V28) Text(suggested?.let { "2.8同梱サンプルの値：$it" } ?: "2.8の初期値は未確認です。FX資料の値を自動適用しません。")
        Text(current?.let { "現在の設定：${if (it.isEmpty()) "空文字" else "「$it」"}" } ?: "現在の設定：未設定")
        if (hasChoices) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("数値を手動入力", Modifier.weight(1f))
                Switch(manualInput, { manualInput = it }, Modifier.semantics { contentDescription = "数値を手動入力" })
            }
            if (manualInput) Text("リストにない整数も指定できます。", style = MaterialTheme.typography.bodySmall)
        }
        if (hasChoices && !manualInput) {
            OutlinedButton(onClick = { choiceDialog = true }, enabled = !busy && support == Capability.Supported,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "設定値を選択" }) {
                Text(option?.let { "$value  ${it.label}" } ?: if (value.isEmpty()) "選択してください" else "$value（リスト外）", Modifier.weight(1f))
                Text("▾")
            }
            Text(error ?: "選択後、「この値を適用」で設定します。", style = MaterialTheme.typography.bodySmall)
        } else OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), label = { Text("設定値") }, isError = error != null,
            singleLine = field.integer, maxLines = if (field.integer) 1 else 6,
            keyboardOptions = KeyboardOptions(keyboardType = if (field.integer) KeyboardType.Number else KeyboardType.Text),
            supportingText = { Text(error ?: "適用すると保存・Undoの対象になります。") })
        Button(onClick = { model.constructionParameter(field.key, value, manualInput) }, enabled = support == Capability.Supported && error == null && current != value && !busy, modifier = Modifier.fillMaxWidth()) { Text("この値を適用") }
        TextButton(onClick = { value = suggested.orEmpty() }, enabled = suggested != null && support == Capability.Supported) { Text(if (family == RuntimeFamily.FX) "初期値を入力" else "サンプル値を入力") }
        TextButton(onClick = { model.constructionParameter(field.key, null) }, enabled = current != null && !busy) { Text("設定解除（未設定に戻す）") }
        Text("初期値の入力は編集欄だけを変更します。「この値を適用」で設定してください。設定解除はparam自体を取り除きます。", style = MaterialTheme.typography.bodySmall)
        when (field.key) {
            "stage_max" -> Text("ステージの追加・削除はEditorのステージ編集で行ってください。この設定だけではマップの数を変更しません。", style = MaterialTheme.typography.bodySmall)
            "stage_kaishi", "stage_select" -> Text("Android Test Playでは編集中のステージから開始します。公開作品へは設定したparamを書き出します。", style = MaterialTheme.typography.bodySmall)
            "layer_mode" -> Text("背景マップの追加・削除はInspectorで行えます。設定済みの値は背景追加やAndroid Test Playでも優先します。未設定で背景を追加した場合は2を設定します。", style = MaterialTheme.typography.bodySmall)
            "se_switch" -> Text("Android Test Playにも反映されます。端末のメディア音量を確認してください。", style = MaterialTheme.typography.bodySmall)
            "fx_bgm_switch" -> Text("Android Test PlayのBGMは現在無効です。公開作品へは設定したparamを書き出します。", style = MaterialTheme.typography.bodySmall)
        }
        if (field.key.startsWith("filename_se_") || field.key.startsWith("audio_se_switch_")) Text("標準効果音16種類をWAV／MP3／Oggで同梱しています。拡張子は元Runtimeが選びます。独自音声の読み込みには未対応です。", style = MaterialTheme.typography.bodySmall)
        Text(ConstructionParameters.notice, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
    }
    if (choiceDialog) ConstructionChoiceDialog(field, value, { value = it; choiceDialog = false }, { choiceDialog = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun ConstructionChoiceDialog(field: ConstructionParameter, value: String, choose: (String) -> Unit, close: () -> Unit) {
    var query by rememberSaveable(field.key) { mutableStateOf("") }
    val options = remember(field.key, query) { field.choices.filter { it.display.contains(query.trim(), ignoreCase = true) } }
    val selected = field.choice(value)?.value
    val listState = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = field.choices.indexOfFirst { it.value == selected }.coerceAtLeast(0))
    LaunchedEffect(query) { if (query.isNotEmpty()) listState.scrollToItem(0) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
            Scaffold(topBar = {
                TopAppBar(title = { Text("設定値を選択") }, navigationIcon = { TextButton(onClick = close) { Text("キャンセル") } })
            }) { padding ->
                Column(Modifier.fillMaxSize().padding(padding).imePadding().padding(horizontal = 16.dp)) {
                    Text(field.name, style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        label = { Text("番号・選択肢を検索") }, singleLine = true)
                    Text("${options.size}件", style = MaterialTheme.typography.labelMedium)
                    LazyColumn(Modifier.weight(1f).semantics { contentDescription = "設定値の選択肢" }, state = listState, contentPadding = PaddingValues(vertical = 8.dp)) {
                        if (options.isEmpty()) item { Text("一致する選択肢はありません。") }
                        items(options, key = { it.value }) { option ->
                            Row(Modifier.fillMaxWidth().clickable { choose(option.value) }.padding(vertical = 8.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                RadioButton(option.value == selected, onClick = null)
                                Text(option.display, Modifier.weight(1f).padding(start = 8.dp))
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}
