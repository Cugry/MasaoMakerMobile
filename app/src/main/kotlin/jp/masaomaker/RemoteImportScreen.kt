package jp.masaomaker

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import jp.masaomaker.core.*
import kotlinx.serialization.json.*

/** Kept in the ViewModel: an activity recreation does not restart a download or lose a preview. */
data class RemoteImportState(val visible: Boolean = false, val url: String = "", val working: Boolean = false,
    val progress: String = "", val error: String? = null, val result: RemoteImportResult? = null, val selected: Int = 0,
    val frameParent: String? = null, val frameDepth: Int = 0, val resumedIdentity: String? = null)

@Composable fun RemoteImportDialog(state: RemoteImportState, model: EditorViewModel) {
    val context = LocalContext.current; val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val result = state.result; val selected = result?.candidates?.getOrNull(state.selected)
    var selectedFamily by remember(selected) { mutableStateOf(selected?.detection?.family) }
    val warning = selected?.needsWarningApproval == true || result?.warnings?.isNotEmpty() == true
    Dialog(onDismissRequest = { model.cancelRemoteImport(true) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().fillMaxHeight(.96f).avoidDialogHinge().padding(12.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp)) {
                Text("URLからまさおを取り込む", style = MaterialTheme.typography.titleLarge)
                Text("公開ページを静的解析します。取得したJavaScriptは実行しません。HTTP / HTTPSの公開ページに対応します。", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = state.url, onValueChange = model::remoteUrl, label = { Text("作品のURL") }, singleLine = true,
                        enabled = !state.working, modifier = Modifier.weight(1f).semantics { contentDescription = "URL入力" })
                    TextButton(enabled = !state.working, onClick = { clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.let(model::remoteUrl) }) { Text("貼り付け") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !state.working && state.url.isNotBlank(), onClick = model::analyzeRemoteImport) { Text("解析") }
                    TextButton(onClick = { model.cancelRemoteImport(false) }, enabled = state.working) { Text("中止") }
                    TextButton(onClick = { model.cancelRemoteImport(true) }) { Text("閉じる") }
                }
                if (state.working) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(state.progress, style = MaterialTheme.typography.bodySmall)
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (result != null) {
                        Text("${result.title} · ${result.candidates.size}件の候補", style = MaterialTheme.typography.titleMedium)
                        Text("取得先: ${result.finalUrl}\n文字コード: ${result.charset} · ${result.fetchedBytes / 1024} KiB · ${result.timingsMs["total"] ?: 0} ms", style = MaterialTheme.typography.bodySmall)
                        result.warnings.forEach { Text("注意: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        result.frames.forEach { url -> TextButton(onClick = { model.analyzeFrame(url) }, enabled = !state.working && state.frameDepth == 0) { Text("このフレームだけ解析: $url") } }
                        if (state.frameDepth > 0) Text("選択したフレームを1段だけ解析しました。入れ子のフレームは自動取得しません。", style = MaterialTheme.typography.bodySmall)
                        result.candidates.forEachIndexed { index, candidate ->
                            OutlinedCard(onClick = { model.selectRemoteCandidate(index) }, enabled = !state.working, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "取込候補 ${index + 1}" }) {
                                Row(Modifier.padding(10.dp)) {
                                    RadioButton(selected = state.selected == index, onClick = { model.selectRemoteCandidate(index) }, enabled = !state.working)
                                    Column(Modifier.weight(1f)) {
                                        Text("${index + 1}. ${candidate.game.label} · ${candidate.game.type}")
                                        Text("${candidate.game.confidence} / ${candidate.game.status} · ${candidate.game.source}:${candidate.game.line}:${candidate.game.column}", style = MaterialTheme.typography.bodySmall)
                                        candidate.project?.let { p -> Text("${p.stages.size}ステージ · ${p.stages[0].width} × ${p.stages[0].height} · ${p.stages.sumOf { it.layers.size }}レイヤー") }
                                    }
                                }
                            }
                        }
                        selected?.let { candidate ->
                            Text("Runtime Family: ${candidate.detection.status} · ${candidate.detection.confidence}")
                            Text(if (candidate.detection.original) "原本Runtime hash一致" else "取込元Runtimeの原本一致は未確認です。同梱原本で検証します。", style = MaterialTheme.typography.bodySmall)
                            candidate.detection.evidence.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                            if (candidate.detection.family == null) {
                                Text("作品形式を選択してください。取込元の挙動の再現を保証する選択ではありません。")
                                RuntimeFamily.entries.forEach { family -> Row { RadioButton(selectedFamily == family, { selectedFamily = family }); Text(family.label) } }
                            }
                            candidate.project?.let { project ->
                                val overview = remember(project) { Overviews.create(project.stages[0]) }
                                Canvas(Modifier.fillMaxWidth().height(112.dp).semantics { contentDescription = "取込マッププレビュー" }) {
                                    val cellWidth = size.width / overview.width; val cellHeight = size.height / overview.height
                                    overview.colors.forEachIndexed { index, color -> drawRect(Color(color), Offset(index % overview.width * cellWidth, index / overview.width * cellHeight), Size(cellWidth + .5f, cellHeight + .5f)) }
                                }
                                Text("互換性: ${candidate.compatibility?.status}。Android Test Playでは拡張JSを実行できません。")
                                Text("設定 ${project.parameters.size}項目 · 未知値・拡張値を保持します", style = MaterialTheme.typography.bodySmall)
                                project.parameters.filterKeys { !MasaoAdapter.isMapParameter(it) }.entries.take(16).forEach { Text("${it.key}: ${it.value.take(160)}", style = MaterialTheme.typography.bodySmall) }
                                if (project.runtimeExtra.isNotEmpty()) Text("Runtime拡張: ${project.runtimeExtra.keys.joinToString()}", style = MaterialTheme.typography.bodySmall)
                            }
                            candidate.game.sourceExcerpt?.let { Text("未解決コード（実行しません）: ${it.take(3000)}", style = MaterialTheme.typography.bodySmall) }
                            candidate.warnings.forEach { Text("注意: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            Text("素材 ${candidate.assets.size}件 · 保存 ${candidate.assets.count { it.status == RemoteAssetStatus.Downloaded }} · 標準一致 ${candidate.assets.count { it.status == RemoteAssetStatus.BundledIdentical }}", style = MaterialTheme.typography.titleSmall)
                            candidate.assets.forEach { asset -> Text("${asset.status}: ${asset.reference}${asset.error?.let { " · $it" } ?: ""}", style = MaterialTheme.typography.bodySmall,
                                color = if (asset.status in setOf(RemoteAssetStatus.Missing, RemoteAssetStatus.Unsupported)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
                            candidate.compatibility?.findings?.forEach { Text(it.message, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                    Text("取得元作品・第三者素材の利用条件を確認してください。同梱標準素材の再頒布条件は第三者作品へ自動的に適用されません。", style = MaterialTheme.typography.bodySmall)
                }
                Button(enabled = !state.working && selected?.importable == true && selectedFamily != null, onClick = { model.commitRemoteImport(warning, selectedFamily) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (warning) "警告を承知して取り込む" else "新しい作品として取り込む")
                }
            }
        }
    }
}

@Composable fun ImportSourceInfo(project: MasaoProject) {
    var visible by remember { mutableStateOf(false) }
    val provenance = project.provenance ?: return
    TextButton(onClick = { visible = true }) { Text("取込元・素材の状態") }
    if (visible) AlertDialog(onDismissRequest = { visible = false }, title = { Text("URL取込の記録") }, text = {
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("sourceUrl", "finalUrl", "charset", "importedAt", "type", "confidence", "extraction", "rightsNotice", "unresolvedSource").forEach { key -> Text("$key: ${provenance[key]?.jsonPrimitive?.content.orEmpty()}", style = MaterialTheme.typography.bodySmall) }
            (provenance["assets"] as? JsonArray).orEmpty().forEach { Text(it.toString(), style = MaterialTheme.typography.bodySmall) }
            (provenance["warnings"] as? JsonArray).orEmpty().forEach { Text(it.jsonPrimitive.content, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = { TextButton(onClick = { visible = false }) { Text("閉じる") } })
}



