package jp.masaomaker

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import jp.masaomaker.core.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable fun AnalysisPanel(state: AppState, model: EditorViewModel) {
    val a = state.analysis
    var deleteAll by remember { mutableStateOf(false) }
    val date = remember { SimpleDateFormat("MM/dd HH:mm:ss", Locale.JAPAN) }
    val matching = a.sessions.filter { a.filter.accepts(it.launchMode) }
    val shown = matching.filter { it.id in a.overlay.sessionIds }
    val jumps = a.overlay.stages.values.flatMap { it.jumps }
    val deaths = a.overlay.stages.values.flatMap { it.deaths }.sortedBy { it.event.t }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp).semantics { contentDescription = "解析リスト" }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { Text("Analysis", style = MaterialTheme.typography.titleLarge) }
        item { TextButton(onClick = { state.workspace?.project?.id?.let(model::openAnalysisArchive) }) { Text("解析Archive · 出力 / 読込") } }
        a.counterfactual?.let { comparison -> item {
            HorizontalDivider();Text("現在の地形で比較した記録",style=MaterialTheme.typography.titleMedium)
            CounterfactualSummary(comparison.result)
            Toggle("比較の軌跡：旧は破線・現在は実線",a.comparisonPaths){value->model.analysis{it.copy(comparisonPaths=value)}}
            if(comparison.source==null)Text("元Traceは削除されています。新しい実測記録と保存済みの最初の差だけを表示します。",style=MaterialTheme.typography.bodySmall)
            if(comparison.source!=null&&comparison.result.firstDivergence!=null)TextButton(onClick=model::retryBeforeDivergence){Text("最初の差の直前から操作（開始から1xで再実行）")}
            Text("変更領域付近の差は関連の目安です。地形が原因という確証ではありません。",style=MaterialTheme.typography.bodySmall)
        } }
        item { Toggle("次の Test Play を記録（初期OFF）", state.telemetryEnabled, model::telemetry) }
        item { Toggle("停止後に最新の軌跡を表示", a.automatic) { value -> model.analysis { it.copy(automatic = value) } } }
        item { Toggle("解析操作：タップで詳細・ドラッグで移動", a.inspectMode) { value -> model.analysis { it.copy(inspectMode = value) } } }
        item { Text(if (a.inspectMode) "解析操作中はタイルを配置しません" else "編集操作中", style = MaterialTheme.typography.labelMedium) }
        item { Row(Modifier.horizontalScroll(rememberScrollState())) {
            listOf("軌跡" to a.paths, "死亡" to a.deaths, "Heatmap" to a.heat, "Jump" to a.jumps).forEachIndexed { index, pair ->
                FilterChip(pair.second, onClick = { model.analysis { when (index) { 0 -> it.copy(paths = !it.paths); 1 -> it.copy(deaths = !it.deaths); 2 -> it.copy(heat = !it.heat); else -> it.copy(jumps = !it.jumps) } } }, label = { Text(pair.first) })
            }
        } }
        item { Text("○ 通常開始 · ◇ PFH開始 · × 死亡と回数\nHeatmap：数字は死亡回数、濃さは表示中の最大回数に対する割合。場外死亡は端のセルに集計。Jump：○出発、□到着。", style = MaterialTheme.typography.bodySmall) }
        item { Row(Modifier.horizontalScroll(rememberScrollState())) {
            TraceFilter.entries.forEach { filter -> FilterChip(a.filter == filter, { model.analysis { it.copy(filter = filter, selection = "Latest") } }, label = { Text(when (filter) { TraceFilter.All -> "すべて"; TraceFilter.Normal -> "通常"; TraceFilter.PlayFromHere -> "PFH" }) }) }
        } }
        item { Row(Modifier.horizontalScroll(rememberScrollState())) {
            RevisionFilter.entries.forEach { filter -> FilterChip(a.revisionFilter == filter, { model.analysis { it.copy(revisionFilter = filter) } },
                label = { Text(if (filter == RevisionFilter.CurrentOnly) "Currentのみ" else "Historicalを含む") }) }
        } }
        if (shown.any { a.statuses[it.id] == RevisionStatus.Historical }) item {
            Text("この解析は現在とは異なるステージ構成で記録されています。", color = MaterialTheme.colorScheme.error)
        }
        if (shown.any { a.statuses[it.id] == RevisionStatus.Unknown }) item { Text("Unknown：旧記録の地形・Physics Contextは比較できません。") }
        item { HorizontalDivider(); Text("Physics Lab", style = MaterialTheme.typography.titleMedium)
            Text("予測結果はEditorによる制作支援です。OBSERVED＝実測位置、INFERRED＝区間推定、PREDICTED＝モデル、UNKNOWN＝根拠不足。", style = MaterialTheme.typography.bodySmall) }
        item { Toggle("Physics Labを開く", a.lab) { value -> model.analysis { it.copy(lab = value) } } }
        item { Toggle("Predicted Jump（破線）", a.predicted) { value -> model.analysis { it.copy(predicted = value, inspectMode = it.inspectMode || value) } } }
        item { Toggle("Reachability", a.reachability) { value -> model.analysis { it.copy(reachability = value, inspectMode = it.inspectMode || value) } } }
        item { Toggle("Danger（実測補助情報）", a.danger) { value -> model.analysis { it.copy(danger = value, inspectMode = it.inspectMode || value) } } }
        if (a.deriving) item { LinearProgressIndicator(Modifier.fillMaxWidth()); TextButton(onClick = model::cancelAnalysis) { Text("解析を中止") } }
        if (a.physicsEnabled) {
            item {
                Text("入力条件：通常地面から離陸。Canvas上の足場をタップして選択できます。", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.horizontalScroll(rememberScrollState())) { JumpInput.entries.forEach { input ->
                    FilterChip((a.request?.input ?: JumpInput.Walking) == input, { model.analysis { old ->
                        val launch = old.request?.launch ?: old.physics?.prediction?.request?.launch ?: state.workspace?.let { Reachability.start(it.project.stages[it.session.stage]) }
                        old.copy(request = launch?.let { (old.request ?: JumpRequest(it)).copy(input = input) })
                    } }, label = { Text(input.label) })
                } }
                Row {
                    listOf(-1, 1).forEach { direction -> FilterChip((a.request?.direction ?: 1) == direction, { model.analysis { old ->
                        val launch = old.request?.launch ?: old.physics?.prediction?.request?.launch
                        old.copy(request = launch?.let { (old.request ?: JumpRequest(it)).copy(direction = direction) })
                    } }, label = { Text(if (direction < 0) "左" else "右") }) }
                    TextButton(onClick = { model.analysis { it.copy(request = null) } }) { Text("Startから") }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) { listOf(0, 5, 120).forEach { frames -> FilterChip((a.request?.holdFrames ?: 120) == frames, { model.analysis { old ->
                    val launch = old.request?.launch ?: old.physics?.prediction?.request?.launch
                    old.copy(request = launch?.let { (old.request ?: JumpRequest(it)).copy(holdFrames = frames) })
                } }, label = { Text(when (frames) { 0 -> "方向を離す"; 5 -> "5 frame保持"; else -> "着地まで保持" }) }) } }
                Text("歩行：離陸前6px/frame、走行：12px/frameの助走が必要。Jumpは1 frame入力。方向を離しても空中の慣性は残ります。", style = MaterialTheme.typography.bodySmall)
            }
            a.physics?.let { physics ->
                item {
                    Text("${if (physics.context.supported) "Standard Movement Profile" else "UNKNOWN / Unsupported"} · ${PhysicsLab.MODEL_VERSION}")
                    Text("Context ${physics.context.hash.take(12)} · ${physics.context.parameters.entries.joinToString { "${it.key}=${it.value}" }}", style = MaterialTheme.typography.bodySmall)
                    Text("Observed dataset ${physics.dataset.jumps.size}件・対象環境 ${physics.dataset.eligible}・除外 ${physics.dataset.excluded}。入力付きfit候補 ${physics.dataset.fitEligible}件。旧Traceは可視化のみでfitへ入れません。", style = MaterialTheme.typography.bodySmall)
                    PhysicsProfiles.profiles.forEach { profile -> Text("${profile.id} · ${if (profile.predictive) "PREDICTED" else "Research / UNKNOWN"} · ${profile.version}", style = MaterialTheme.typography.bodySmall) }
                    Text("元Runtime実験：calibration ${ModelValidation.calibrationCount} / held-out validation ${ModelValidation.validationCount}\n${ModelValidation.reason}", style = MaterialTheme.typography.bodySmall)
                    Text("計算 ${physics.elapsedMs}ms。派生キャッシュはメモリ内の最大2件。", style = MaterialTheme.typography.labelSmall)
                    physics.context.reasons.forEach { Text("UNKNOWN：$it", color = MaterialTheme.colorScheme.error) }
                    Text("対象外：水中・はしご・坂・滑る床・動く床・敵踏み・boss・特殊能力・JSS・壁/ceiling応答。", style = MaterialTheme.typography.bodySmall)
                    if (physics.unsupportedTiles.isNotEmpty()) Text("このStageの未対応tile：${physics.unsupportedTiles.joinToString()}", style = MaterialTheme.typography.bodySmall)
                }
                item {
                    physics.prediction?.let { p ->
                        Text("PREDICTED · ${p.confidence} · ${p.request.input.label} · ${if (p.request.direction > 0) "右" else "左"}")
                        Text("高さ %.3f cell / %.1f px · 時間目安 ${p.durationMs}ms".format(p.maximumHeight, p.maximumHeight * 32))
                        p.landing?.let { Text("着地 %.3f, %.3f cells".format(it.x, it.y)) }
                        p.envelope?.let { Text("Landing Envelope %.3f〜%.3f cell：${it.assumptions}".format(it.minimum, it.maximum), style = MaterialTheme.typography.bodySmall) }
                        p.reasons.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                    } ?: Text("UNKNOWN：Start locationを確認できません。通常地面を選択してください。")
                }
                physics.graph?.let { graph ->
                    item {
                        Text("PREDICTED Reachability ${graph.reachable.size}/${graph.platforms.size} surfaces · ${graph.edges.size} edges")
                        Text("Validated ${physics.runtimeEdges.size} edges：入力付き実測と離陸位置・速度区分・着地点が一致した記録。その他はPredictedです。", style = MaterialTheme.typography.bodySmall)
                        Text("静止から方向入力・歩行・走行の両方向、着地まで保持する候補を探索します。", style = MaterialTheme.typography.bodySmall)
                        Text("解析区間 x${graph.region.left}..${graph.region.right}, y${graph.region.top}..${graph.region.bottom} · ${graph.probes} probes${if (graph.truncated) " · 上限到達 / UNKNOWN" else ""}", style = MaterialTheme.typography.bodySmall)
                        Text("${Reachability.NO_ROUTE}：斜線の足場。破線で到達予測を表示。区間外はUNKNOWN。", style = MaterialTheme.typography.bodySmall)
                        Text("Margin＝±1 frameのLanding Envelopeと足場端の距離。0.75 cell以上＝余裕あり、0.25以上＝狭い、未満＝非常に狭い。難易度の断定ではありません。", style = MaterialTheme.typography.bodySmall)
                        graph.unknownReasons.forEach { Text("UNKNOWN：$it", style = MaterialTheme.typography.bodySmall) }
                    }
                    items(graph.edges.filter { it.source == graph.source }.take(12), key = { "edge:${it.source}:${it.target}" }) { edge ->
                        TextButton(onClick = { model.analysisNavigate(state.workspace!!.session.stage, edge.landing, "PREDICTED ${edge.input.label} · ${edge.margin.label} · margin ${edge.marginCells} cell · ${edge.confidence}") }) {
                            Text("${physics.runtimeEdges["${edge.source}->${edge.target}"]?.status ?: EdgeEvidence.Predicted} → ${edge.target} · ${edge.margin.label} %.2f cell".format(edge.marginCells))
                        }
                    }
                }
                items(physics.dataset.jumps.filter { !it.eligible }.take(5), key = { "excluded:${it.segment.sessionId}:${it.segment.first}" }) {
                    Text("Dataset除外 ${it.segment.sessionId.take(8)}：${it.exclusion.joinToString()}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (a.danger) {
            item { HorizontalDivider(); Text("実測難易度補助情報", style = MaterialTheme.typography.titleMedium)
                Text("16×16セル区間。Estimated attempts＝session/run単位の訪問数。通過は成功を意味しません。Retry・Failed JumpはINFERRED候補。通常とPFHを分けて集計します。", style = MaterialTheme.typography.bodySmall) }
            items(a.dangerAreas.filter { it.deaths > 0 || it.retryCandidates > 0 }.take(30), key = { "danger:${it.stage}:${it.x}:${it.y}:${it.mode}" }) { area ->
                TextButton(onClick = { model.analysisNavigate(area.stage, area.center, "OBSERVED 死亡 ${area.deaths} · ${area.confidence}") }) {
                    Text("${area.mode} · Stage ${area.stage + 1} [${area.x * 16},${area.y * 16}]\nOBSERVED 死亡 ${area.deaths} / Estimated attempts ${area.estimatedAttempts} = ${area.estimatedRatio?.let { "%.1f%%".format(it * 100) } ?: "UNKNOWN"}\n${area.sessions} sessions · entry ${area.entries} / exit ${area.exits} · dwell ${area.dwellMs}ms\n死亡集中 %.1f%% · retry候補 ${area.retryCandidates} · failed jump候補 ${area.failedJumpCandidates}（入力付き ${area.inputBackedFailedJumpCandidates}）\n${area.confidence}".format(area.deathConcentration * 100))
                }
            }
            if (a.dangerAreas.none { it.deaths > 0 }) item { Text("死亡の観測データがありません。") }
        }
        if (a.comparisons.isNotEmpty()) {
            item { HorizontalDivider(); Text("Revision比較", style = MaterialTheme.typography.titleMedium)
                Text("選択にかかわらず、launch filter内の全Revisionを比較。回数・時間が異なるため絶対死亡数だけでは改善を判断しません。", style = MaterialTheme.typography.bodySmall) }
            items(a.comparisons, key = { "revision:${it.hash}:${it.mode}" }) { comparison ->
                Text("${comparison.status} ${comparison.hash?.take(12) ?: "Unknown"} · ${comparison.mode}\n${comparison.sessions} sessions · ${comparison.recordedMs}ms · deaths ${comparison.deaths} / Stage訪問run ${comparison.estimatedExposure} = ${comparison.estimatedRate?.let { "%.1f%%".format(it * 100) } ?: "UNKNOWN"}\ndwell ${comparison.dwellMs}ms · inferred jumps ${comparison.jumps}", style = MaterialTheme.typography.bodySmall)
                comparison.difference?.let { Text("変更領域 ${it.changedRegions}/16 · 配置数差 ${it.occupiedDelta} · 通常地面差 ${it.solidDelta} · param変更 ${it.parametersChanged} · サイズ変更 ${it.dimensionsChanged}（セル数の差分ではありません）", style = MaterialTheme.typography.bodySmall) }
                comparison.difference?.changedBounds?.forEach { region ->
                    TextButton(onClick = { model.analysisNavigate(state.workspace!!.session.stage,
                        TracePoint(region.left + region.width / 2f, region.top + region.height / 2f),
                        "この周辺の地形が変更されています：${region.left},${region.top}〜${region.right - 1},${region.bottom - 1}。16分割領域の比較であり、領域内の全セルが変更された意味ではありません。") }) {
                        Text("変更のある範囲 ${region.left},${region.top}〜${region.right - 1},${region.bottom - 1}")
                    }
                }
                comparison.graphSummary?.let { Text("PREDICTED ${it.reachable}/${it.nodes} · min margin ${it.minimumMargin ?: "UNKNOWN"} cell · ${it.modelVersion} · scope ${it.region}", style = MaterialTheme.typography.bodySmall) }
                    ?: Text("Reachability / margin：UNKNOWN。このRevisionの地形は複製せず、同じ起動中に解析した集計のみ比較します。", style = MaterialTheme.typography.bodySmall)
            }
        }
        item { Row {
            FilterChip(a.selection == "Latest", { model.analysis { it.copy(selection = "Latest") } }, label = { Text("最新") })
            FilterChip(a.selection == "All", { model.analysis { it.copy(selection = "All") } }, label = { Text("全セッション比較") })
        } }
        item { Text("${a.sessions.size}/10 sessions · ${a.bytes / 1024} KiB · 表示 ${a.overlay.sampleCount} samples${if (a.deriving) " · 計算中" else ""}") }
        item { Text("最大10分・40,000 samples/回・4 MiB/回・32 MiB/Project・全体128 MiB。古い記録から削除。解析はバックアップに含まれません。", style = MaterialTheme.typography.bodySmall) }
        a.errors.forEach { error -> item { Text(error, color = MaterialTheme.colorScheme.error) } }
        items(matching, key = { it.id }) { session ->
            Column {
                TextButton(onClick = { model.analysis { it.copy(selection = session.id) } }) {
                    Text("${if (session.id in a.overlay.sessionIds) "● " else ""}${date.format(Date(session.startedAt))} · ${session.launchMode}\nStage ${session.stage + 1} · ${session.durationMs / 1000f}s · ${session.samples.size} samples · 死亡 ${session.deaths}\n${session.end} · ${a.statuses[session.id] ?: RevisionStatus.Unknown}")
                }
                TextButton(onClick = { model.deleteTrace(session.id) }) { Text("この記録を削除") }
                Text("Replay ${session.replayCapability} · 入力 ${session.inputs?.events?.size ?: 0}件", style = MaterialTheme.typography.bodySmall)
                if (a.selection == session.id || a.selection == "Latest" && session.id == matching.firstOrNull()?.id) {
                    val target = (a.replayTargets[session.id] ?: session.durationMs).coerceIn(0, session.durationMs).toFloat()
                    Text("Timeline %02d:%02d / %02d:%02d".format(target.toLong() / 60000, target.toLong() / 1000 % 60, session.durationMs / 60000, session.durationMs / 1000 % 60))
                    if (session.durationMs > 0) Slider(target, { model.setReplayTarget(session.id, it.toLong()) }, valueRange = 0f..session.durationMs.toFloat(),
                        modifier = Modifier.semantics { contentDescription = "Replay到達時刻" })
                    TextButton(onClick = { model.replayTrace(session.id, target.toLong()) },
                        enabled = session.replayCapability == ReplayCapability.FullInput && a.statuses[session.id] == RevisionStatus.Current) { Text("この地点から再テスト") }
                    TextButton(onClick = { model.previewCounterfactual(session.id,target.toLong()) }, enabled=session.replayCapability==ReplayCapability.FullInput&&a.statuses[session.id]==RevisionStatus.Historical) { Text("現在の地形で再生") }
                    Text("Replayは開始から実際の入力で進行します。Play From Hereは場所を合わせる一時開始です。", style = MaterialTheme.typography.bodySmall)
                    session.replayParent?.let { Text("親記録 ${it.sessionId.take(8)} · ${it.timestamp}msから操作", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        if (matching.isEmpty()) item { Text("記録はありません。記録を有効にして Test Play を開始してください。") }
        a.detail?.let { detail -> item { Text(detail, style = MaterialTheme.typography.bodySmall) } }
        item { HorizontalDivider(); Text("記録されたジャンプ ${jumps.size}", style = MaterialTheme.typography.titleMedium)
            Text("一覧で1件を選ぶと、その実測軌跡を表示します。", style = MaterialTheme.typography.bodySmall)
            Text("INFERRED：接地→上向きの実測移動→着地。移動床等では接地APIが0を返すため、すべてのジャンプを認識できません。予測曲線ではありません。", style = MaterialTheme.typography.bodySmall) }
        items(jumps, key = { "jump:${it.sessionId}:${it.first}" }) { j ->
            TextButton(onClick = {
                model.analysis { it.copy(jumps = true) }
                model.analysisNavigate(j.stage, j.start, "Jump ${j.sessionId.take(8)} · Stage ${j.stage + 1}\n${j.durationMs} ms · ΔX %.2f · ΔY %.2f · 高さ %.2f cells\n${if (j.complete) "着地まで記録" else "途中まで記録"} · INFERRED".format(j.distance, j.verticalDifference, j.maximumHeight), j)
            }) { Text("Stage ${j.stage + 1} · ${j.durationMs}ms · 高さ %.2f · ${if (j.complete) "着地" else "途中"}".format(j.maximumHeight)) }
        }
        item { HorizontalDivider(); Text("死亡一覧 ${deaths.size}", style = MaterialTheme.typography.titleMedium) }
        items(deaths, key = { "death:${it.sessionId}:${it.eventIndex}" }) { marker ->
            TextButton(onClick = { model.analysisNavigate(marker.event.stage, marker.event.point,
                "Death ${marker.event.t / 1000f}s · ${marker.sessionId.take(8)}\nStage ${marker.event.stage + 1} raw(${marker.event.rawX},${marker.event.rawY})\n${marker.event.detail}") }) {
                Text("× Stage ${marker.event.stage + 1} · ${marker.event.t / 1000f}s · セル ${marker.cell.x},${marker.cell.y}")
            }
            val session = a.sessions.firstOrNull { it.id == marker.sessionId }
            if (session?.replayCapability == ReplayCapability.FullInput) TextButton(onClick = { model.replayTrace(marker.sessionId, (marker.event.t - 5000).coerceAtLeast(0)) },
                enabled = a.statuses[marker.sessionId] == RevisionStatus.Current) { Text("死亡の5秒前から再テスト") }
        }
        item { Text("表示中：${shown.joinToString { it.id.take(8) }}", style = MaterialTheme.typography.labelSmall) }
        item { TextButton(onClick = { deleteAll = true }, enabled = a.sessions.isNotEmpty() || a.errors.isNotEmpty()) { Text("解析データをすべて削除") }; Spacer(Modifier.height(24.dp)) }
    }
    if (deleteAll) AlertDialog(onDismissRequest = { deleteAll = false }, title = { Text("解析データを削除") }, text = { Text("このProjectのプレイ記録をすべて削除します。") },
        confirmButton = { TextButton(onClick = { deleteAll = false; model.deleteTrace() }) { Text("削除") } }, dismissButton = { TextButton(onClick = { deleteAll = false }) { Text("キャンセル") } })
}
@Composable private fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) { Switch(checked, change); Text(label, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall) }
}
