package jp.masaomaker

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import jp.masaomaker.core.*
import java.io.File

data class AnalysisArchiveState(val visible: Boolean = false, val working: Boolean = false, val projectId: String = "",
    val title: String = "", val sessions: List<TraceSession> = emptyList(), val selected: Set<String> = emptySet(),
    val includeDependencies: Boolean = true, val preview: AnalysisImportPreview? = null,
    val policy: AnalysisDuplicatePolicy = AnalysisDuplicatePolicy.SkipIdentical, val confirmedPossible: Boolean = false,
    val generated: File? = null, val error: String? = null, val notice: String? = null)

internal fun shareAnalysis(context: Context, file: File) {
    require(file.isFile && file.canonicalFile.parentFile == File(context.cacheDir, "analysis-export").canonicalFile && file.extension == "masao-analysis")
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newRawUri("Canvasまさお 解析Archive", uri)
    }
    context.startActivity(Intent.createChooser(intent, "解析Archiveを共有").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
@Composable fun AnalysisArchiveDialog(state: AnalysisArchiveState, model: EditorViewModel, read: () -> Unit, save: () -> Unit) {
    val context = LocalContext.current
    val preview = state.preview
    val budget = preview?.budget(state.selected, state.policy)
    val missing = state.sessions.filter { it.id in state.selected }.flatMap(AnalysisArchive::references).toSet() - state.selected
    Dialog(onDismissRequest = model::dismissAnalysisArchive, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().fillMaxHeight(.94f).avoidDialogHinge().padding(12.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("解析Archive · .masao-analysis", style = MaterialTheme.typography.titleLarge)
                Text("対象：${state.title}")
                if (state.working) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.working) TextButton(onClick = model::cancelAnalysisArchive) { Text("処理を中止") }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("ステージ・素材はProject Archiveで移します。解析Archiveは実測Traceと入力・親参照を別に持ち運びます。予測やHeatmapは再生成します。")
                    if (preview != null) {
                        Text("取込プレビュー：${when(preview.match) { AnalysisMatch.Exact -> "一致 / Exact"; AnalysisMatch.Historical -> "同じ系統の旧版 / Historical"; AnalysisMatch.Possible -> "要確認 / Possible"; AnalysisMatch.Incompatible -> "不一致 / Incompatible" }}", style = MaterialTheme.typography.titleMedium)
                        Text("元作品：${preview.bundle.identity.title}\n形式v1 · 作成アプリ ${preview.bundle.appVersion}\n${preview.bundle.sessions.size}回 · 展開 ${preview.bundle.bytes / 1024}KiB · 記録時間 ${preview.bundle.sessions.sumOf { it.durationMs } / 1000}秒")
                        Text("FullInput ${state.sessions.count { it.replayCapability == ReplayCapability.FullInput }} / PositionOnly ${state.sessions.count { it.replayCapability == ReplayCapability.PositionOnly }} / Unsupported ${state.sessions.count { it.replayCapability == ReplayCapability.Unsupported }}\nExact親参照 ${state.sessions.count { it.replayParent != null }} / 比較記録 ${state.sessions.count { it.counterfactual != null }}\nRevision ${state.sessions.flatMap { it.revisions.map { r -> r.hash } }.distinct().size}種類")
                        preview.reasons.forEach { Text(it) }; preview.bundle.warnings.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
                        Text("同一記録 ${preview.identical.size} / ID衝突 ${preview.conflicts.size}（既存記録は上書きしません）")
                        Text("記録Revision：" + RevisionStatus.entries.joinToString(" / ") { status -> "$status ${state.sessions.count { GeometryRevision.status(it, preview.target.revisions) == status }}" })
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(state.policy == AnalysisDuplicatePolicy.ImportAsCopy, { value -> model.updateAnalysisArchive { it.copy(policy = if(value) AnalysisDuplicatePolicy.ImportAsCopy else AnalysisDuplicatePolicy.SkipIdentical) } }, enabled = !state.working)
                            Text("同一記録もコピーとして追加（OFF：同一をスキップ）")
                        }
                        if (preview.match == AnalysisMatch.Possible) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(state.confirmedPossible, { value -> model.updateAnalysisArchive { it.copy(confirmedPossible = value) } }, enabled = !state.working)
                            Text("内容を確認し、同じ作品の解析であることを確認しました")
                        }
                        budget?.let { Text("取込後 ${it.sessionsAfter}/10回 · 作品 ${it.projectBytesAfter / 1024}KiB/32MiB · 全体 ${it.globalBytesAfter / 1024}KiB/128MiB\n${it.message}", color = if(it.allowed) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error) }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(state.includeDependencies, { value -> model.updateAnalysisArchive { it.copy(includeDependencies = value, generated = null) } }, enabled = !state.working)
                            Text("出力時に必要な親・比較元Traceも含める")
                        }
                    }
                    Row {
                        TextButton(enabled = !state.working, onClick = { model.updateAnalysisArchive { it.copy(selected = it.sessions.map { s -> s.id }.toSet(), generated = null) } }) { Text("すべて選択") }
                        TextButton(enabled = !state.working, onClick = { model.updateAnalysisArchive { it.copy(selected = emptySet(), generated = null) } }) { Text("選択解除") }
                    }
                    state.sessions.forEach { s -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(s.id in state.selected, { value -> model.updateAnalysisArchive { it.copy(selected = if(value) it.selected + s.id else it.selected - s.id, generated = null) } }, enabled = !state.working)
                        Column { Text("${s.launchMode} · ${s.durationMs / 1000}秒 · ${s.deaths}死亡 · ${s.replayCapability}"); Text("${s.id.take(12)} · ${s.samples.size} samples / ${s.inputs?.events?.size ?: 0} inputs", style = MaterialTheme.typography.bodySmall) }
                    } }
                    if (missing.isNotEmpty()) Text(if (preview == null && state.includeDependencies) "依存Traceも併せて出力します。保存されていない親は復元できません。" else "選択外の親・比較元が${missing.size}件あります。親がなければ必要なExact Replayは不可、比較元なしでは旧軌跡を表示できません。", color = MaterialTheme.colorScheme.error)
                    state.generated?.let { Text("検査済み ${it.length() / 1024}KiB。保存・共有できます。") }
                    state.notice?.let { Text(it) }; state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = !state.working, onClick = model::dismissAnalysisArchive) { Text("閉じる") }
                    TextButton(enabled = !state.working, onClick = read) { Text("解析Archiveを読込") }
                }
                if (preview != null) Button(enabled = !state.working && state.selected.isNotEmpty() && budget?.allowed == true && preview.match != AnalysisMatch.Incompatible && (preview.match != AnalysisMatch.Possible || state.confirmedPossible), onClick = model::commitAnalysisArchive) { Text("選択した解析を取り込む") }
                else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !state.working && state.selected.isNotEmpty(), onClick = model::generateAnalysisArchive) { Text("出力を準備") }
                    TextButton(enabled = !state.working && state.generated != null, onClick = save) { Text("保存") }
                    TextButton(enabled = !state.working && state.generated != null, onClick = { state.generated?.let { shareAnalysis(context, it) } }) { Text("共有") }
                }
            }
        }
    }
}
