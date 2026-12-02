package jp.masaomaker

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import jp.masaomaker.core.*

data class CounterfactualPrompt(val sourceId:String,val timestamp:Long,val eligibility:CounterfactualEligibility)
@Composable fun CounterfactualDialog(prompt:CounterfactualPrompt,model:EditorViewModel) {
    var policy by remember { mutableStateOf(CounterfactualPolicy.Stop) }
    AlertDialog(onDismissRequest=model::dismissCounterfactual,title={Text("現在の地形で比較Replay")},text={Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState())) {
        Text("旧入力を現在のStage Startから1xで再生します。旧マップは復元しません。最初の比較可能な観測差を示します。")
        Text("変更領域: ${prompt.eligibility.changedRegions.values.sumOf{it.size}}箇所")
        prompt.eligibility.warnings.forEach { Text(it,style=MaterialTheme.typography.bodySmall) }
        CounterfactualPolicy.entries.forEach { value -> Row { RadioButton(policy==value,{policy=value});Text(when(value){CounterfactualPolicy.Stop->"最初の意味ある差で停止";CounterfactualPolicy.Continue->"旧入力を終点まで継続";CounterfactualPolicy.TakeOver->"最初の意味ある差から操作"},Modifier.padding(top=12.dp)) } }
        Text("比較結果はExact Replayの一致判定とは別です。変更領域付近の差も、地形が原因と断定しません。",style=MaterialTheme.typography.bodySmall)
    }},confirmButton={TextButton(onClick={model.startCounterfactual(policy)}){Text("現在の地形で再生")}},dismissButton={TextButton(onClick=model::dismissCounterfactual){Text("閉じる")}})
}

@Composable fun CounterfactualSummary(result:CounterfactualResult) {
    Text("Counterfactual · ${result.currentOutcome} · 比較 ${result.checks}観測",style=MaterialTheme.typography.bodySmall)
    result.firstDivergence?.let { d ->
        Text("最初の意味ある差: frame ${d.frame} / ${d.timestamp}ms · ${d.type} / ${d.severity}\n位置差 %.3f cell · ${d.relation}\n旧: Stage ${d.expected.stage+1} (${d.expected.rawX},${d.expected.rawY}) ground ${d.expected.ground}, mode ${d.expected.mode}, condition ${d.expected.condition}, ability ${d.expected.abilities}, death ${d.expected.deathCount}\n現在: Stage ${d.actual.stage+1} (${d.actual.rawX},${d.actual.rawY}) ground ${d.actual.ground}, mode ${d.actual.mode}, condition ${d.actual.condition}, ability ${d.actual.abilities}, death ${d.actual.deathCount}".format(d.errorCells),style=MaterialTheme.typography.bodySmall)
    }
    Text("一致観測frame: ${result.matchedUntilFrame} · 比較CPU %.2f ms / max %.3f ms".format(result.comparisonCpuMs,result.maxComparisonMs),style=MaterialTheme.typography.bodySmall)
}
