package jp.masaomaker

import android.content.res.Configuration
import android.view.ViewGroup.LayoutParams
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import jp.masaomaker.core.TraceEnd
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun TestPlayScreen(state: RuntimeState, model: EditorViewModel) {
    val context = LocalContext.current
    val gateway = remember { RuntimeGateway(context.applicationContext) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val stream = remember(state.plan) { UUID.randomUUID().toString() }
    val controller = remember(state.plan) { state.plan?.replay?.let(::ReplayController) }
    var comparisonDetails by remember(state.plan) { mutableStateOf(false) }
    val comparing = state.plan?.replay?.counterfactual != null
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, webView) {
        val observer = LifecycleEventObserver { _, event -> when (event) {
            Lifecycle.Event.ON_PAUSE -> {
                if (controller != null && state.replay?.phase != ReplayPhase.HandedOff) {
                    webView?.let { controller.abort(it, "Background") }; model.stopPlay(TraceEnd.Background)
                }
                webView?.onPause()
            }
            Lifecycle.Event.ON_RESUME -> webView?.onResume()
            Lifecycle.Event.ON_STOP -> if ((context as? android.app.Activity)?.isChangingConfigurations != true) {
                model.stopPlay(TraceEnd.Background)
                val plan = model.state.value.runtime?.plan
                if (plan != null) webView?.let { view -> gateway.finish(view, { model.ingestTrace(plan, stream, it) }) { model.completeStop(plan) } }
            }
            else -> Unit
        } }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.stopping, webView) {
        val plan = state.plan
        if (state.stopping != null && plan != null) {
            val view = webView
            if (view == null) model.completeStop(plan)
            else gateway.finish(view, { model.ingestTrace(plan, stream, it) }) { model.completeStop(plan) }
        }
    }
    BackHandler { model.stopPlay() }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val status = when {
        state.ready -> "プレイ中 · 起動 ${state.launchMs}ms"
        !state.preparing && state.plan == null && state.failures.isNotEmpty() -> "起動できませんでした"
        else -> "起動中…"
    }
    Scaffold(topBar = { TopAppBar(
        expandedHeight = if (landscape) 48.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
        title = {
            Column {
                Text(state.start?.let { "Test from ${it.x},${it.y}" } ?: "Test Play",
                    style = if (landscape) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    maxLines = 1)
                if (landscape && !comparing) Text(status, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }, navigationIcon = {
        TextButton(onClick = model::stopPlay) { Text("停止") }
    }, actions = {
        if (state.replay?.phase == ReplayPhase.Replaying || state.replay?.phase == ReplayPhase.Preparing)
            TextButton(onClick = { webView?.let { controller?.abort(it) }; model.stopPlay() }) { Text("Replay中止") }
        if (state.plan?.replay?.counterfactual != null && state.replay?.phase == ReplayPhase.Replaying)
            TextButton(onClick = { webView?.evaluateJavascript("window.RuntimeReplay&&(RuntimeReplay.requestTakeover=true)",null) }) { Text("今すぐ操作") }
        if (state.start != null) TextButton(onClick = { model.stopPlay(); model.play() }) { Text("通常開始") }
        if (state.replay == null || state.replay.phase == ReplayPhase.HandedOff) TextButton(onClick = model::restartPlay) { Text("再起動") }
    }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!landscape && !comparing) Text(status, Modifier.padding(12.dp))
            state.replay?.let { replay ->
                val counterfactual = state.plan?.replay?.counterfactual != null
                fun clock(ms: Long) = "%02d:%02d".format(ms / 60000, ms / 1000 % 60)
                Text(when (replay.phase) {
                    ReplayPhase.HandedOff -> if (counterfactual) "現在の地形でここから操作できます" else "ここから操作できます · ${replay.fidelity}"
                    ReplayPhase.Diverged -> if (counterfactual) "比較停止 · 停止直前の描画 · 停止ボタンで解析へ" else "再現に差があるため停止しました · Diverged · ${replay.errorCells} cell"
                    ReplayPhase.Cancelled -> "Replayを中止しました"
                    else -> "${if(counterfactual)"比較Replay" else "Replay"} 1x · ${clock(replay.elapsedMs)} / ${clock(replay.targetMs)} · 入力は完了まで無効"
                }, Modifier.padding(horizontal = 12.dp))
                if (!counterfactual&&replay.diagnostic.isNotEmpty()) Text(replay.diagnostic, Modifier.heightIn(max = 110.dp).verticalScroll(rememberScrollState()).padding(12.dp), style = MaterialTheme.typography.bodySmall)
                replay.counterfactual?.let { result -> Row(Modifier.padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(result.firstDivergence?.let{"frame ${it.frame} · ${it.type} · %.2f cell".format(it.errorCells)} ?: "比較 ${result.checks}観測",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={comparisonDetails=true}){Text("差の詳細")}
                } }
            }
            if (state.replay != null) Text(if(state.plan?.replay?.counterfactual!=null) "旧入力と現在の地形の観測比較です。敵・弾・乱数を含むため、差の原因は断定できません。" else "Fidelityは観測した位置・Stage・主人公状態等の比較です。敵・乱数の全状態の一致保証ではありません。",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp))
            if (state.plan?.telemetry == true) Text("記録 ${state.recorded} samples · ${state.plan.trace?.intervalMs}ms${if (state.recordingStopped) " · 上限に到達（プレイは継続）" else ""}", Modifier.padding(horizontal = 12.dp))
            if (state.failures.isNotEmpty()) Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()).padding(12.dp)) {
                state.failures.forEach { Text("${it.kind}: ${it.detail}", color = MaterialTheme.colorScheme.error) }
            }
            state.plan?.let { plan -> key(plan) {
                AndroidView(factory = { WebView(it).apply {
                    // WebView can resolve viewport heights to zero with WRAP_CONTENT.
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                    webView = this; model.attachTrace(plan, stream)
                    gateway.attach(this, plan, { value -> model.ingestTrace(plan, stream, value) }) { ready, ms, failure -> model.runtimeUpdate(plan, ready, ms, failure) }
                } }, modifier = Modifier.fillMaxWidth().weight(1f), onRelease = { released ->
                    if (controller != null && (context as? android.app.Activity)?.isChangingConfigurations == true) {
                        controller.abort(released, "Recreated"); model.stopPlay(TraceEnd.Interrupted)
                    }
                    if (webView === released) webView = null
                    gateway.finish(released, { model.ingestTrace(plan, stream, it) }) {
                        if ((context as? android.app.Activity)?.isChangingConfigurations != true && model.state.value.runtime?.plan === plan) {
                            model.stopPlay(TraceEnd.Interrupted); model.completeStop(plan)
                        }
                        gateway.dispose(released)
                    }
                })
            } }
        }
    }
    if(comparisonDetails)state.replay?.counterfactual?.let{result->AlertDialog(onDismissRequest={comparisonDetails=false},title={Text("比較Replayの観測結果")},text={Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState())){CounterfactualSummary(result)}},confirmButton={TextButton(onClick={comparisonDetails=false}){Text("閉じる")}})}
}
