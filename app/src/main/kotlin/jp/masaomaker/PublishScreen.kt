package jp.masaomaker

import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import java.io.File

data class PublishState(val visible: Boolean = false, val working: Boolean = false, val plan: PublishPlan? = null,
    val result: PublishResult? = null, val error: String? = null)
data class AssetRepairState(val visible: Boolean = false, val reference: String = "", val url: String = "",
    val working: Boolean = false, val error: String? = null, val notice: String? = null)

internal class AndroidPublish(private val context: Context) {
    fun tool(project: MasaoProject): WebPublish {
        val bundled = context.assets.list(project.runtimeProfile.assetDirectory).orEmpty().filter { it in project.runtimeProfile.bundledAssets }.associateWith { name ->
            val path = project.runtimeProfile.assetPath(name)
            PublishSource(name, context.assets.open(path).use { it.available().toLong() }) { context.assets.open(path) }
        }
        val keys = (project.localAssets.values + project.stages.flatMap { it.layers.mapNotNull { layer -> layer.editorAsset } }).toSet().mapNotNull { key ->
            val file = SpriteFiles.asset(context, project, key); if (!file.isFile) null else key to PublishSource.file(project.assetFilename(key), file)
        }.toMap()
        return WebPublish(bundled, project.localAssets.mapNotNull { (name,key) -> keys[key]?.let { name to it } }.toMap(), keys)
    }
    fun share(file: File) {
        require(file.isFile && file.canonicalFile.parentFile == File(context.cacheDir,"web-publish").canonicalFile)
        val uri = FileProvider.getUriForFile(context,"${context.packageName}.files",file)
        val intent = Intent(Intent.ACTION_SEND).apply { type="application/zip";putExtra(Intent.EXTRA_STREAM,uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);clipData=android.content.ClipData.newRawUri("Canvasまさお Web Package",uri) }
        context.startActivity(Intent.createChooser(intent,"Web公開ZIPを共有").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable fun PublishDialog(state: PublishState, model: EditorViewModel, save: () -> Unit) {
    var acknowledged by remember(state.plan) { mutableStateOf(false) }
    val context=LocalContext.current
    Dialog(onDismissRequest=model::dismissPublish,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxWidth().fillMaxHeight(.94f).avoidDialogHinge().padding(12.dp),shape=MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("Web公開Package",style=MaterialTheme.typography.titleLarge)
                Text("選択したFamilyの無改造Runtimeと素材をZIPへまとめます。公開用の名前変更は編集中の作品へ適用しません。",style=MaterialTheme.typography.bodySmall)
                if(state.working)LinearProgressIndicator(Modifier.fillMaxWidth())
                state.error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    state.plan?.let { plan ->
                        Text("${plan.derived.runtimeFamily.label} · ${plan.status} · ${plan.compatibility.status}")
                        Text("${plan.derived.stages.size} Stage · ${plan.files.size+1} files · 未圧縮見積 ${plan.estimatedBytes/1024} KiB",style=MaterialTheme.typography.bodySmall)
                        Text("ZIP容量の保守的目安 ${plan.estimatedZipBytes/1024} KiB · 圧縮率未測定、生成後に実容量を表示",style=MaterialTheme.typography.bodySmall)
                        if(plan.status==PublishStatus.SelfContained)Text("既知のRuntimeと参照素材を同梱します。JS拡張の実行結果・通信は静的には保証しません。")
                        plan.compatibility.findings.forEach { finding -> Text("${finding.severity}: ${finding.message}",style=MaterialTheme.typography.bodySmall) }
                        plan.findings.forEach { finding ->
                            Text("${if(finding.error)"停止" else "注意"}: ${finding.message}",color=if(finding.error)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,style=MaterialTheme.typography.bodySmall)
                            val reference=finding.reference
                            if(reference!=null&&finding.code in setOf("missing","case","missing-audio","missing-layer","unsafe-reference","unsupported"))TextButton(onClick={model.openAssetRepair(reference)}){Text("素材を修復: $reference")}
                        }
                        plan.renamed.forEach { Text("名前変更: ${it.original} → ${it.destination}",style=MaterialTheme.typography.bodySmall) }
                        if(plan.dependencyAudit.isNotEmpty()) Text("外部依存の確認（通信での検査は行いません）", style=MaterialTheme.typography.titleMedium)
                        plan.dependencyAudit.forEach { dependency ->
                            Text("${dependency.type} · 必須 ${dependency.required?.let { if(it) "はい" else "いいえ" } ?: "不明"}\n${dependency.sourceField}\n${dependency.url}\n出力先: ${dependency.destination} · ${if(dependency.included) "同梱" else "外部参照"}\n${dependency.warning}", style=MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("依存URL", dependency.url)) }) { Text("URLをコピー") }
                        }
                        Text("出力ファイル",style=MaterialTheme.typography.titleMedium)
                        plan.files.forEach { Text("${it.path} · ${it.origin} · ${it.source.bytes} bytes",style=MaterialTheme.typography.bodySmall) }
                        Text("manifest.json · ファイルhashを生成後に再検査",style=MaterialTheme.typography.bodySmall)
                    }
                    state.result?.let { result -> Text("ZIP検査済み · ${result.bytes/1024} KiB\nSHA-256 ${result.sha256}",style=MaterialTheme.typography.bodySmall) }
                }
                val warning=state.plan?.let{it.findings.any{f->!f.error}||it.compatibility.findings.isNotEmpty()}==true
                if(warning)Row { Checkbox(acknowledged,{acknowledged=it},enabled=!state.working,modifier=Modifier.semantics{contentDescription="公開の注意を確認"});Text("第三者素材の再配布条件・外部依存・拡張JSの注意を確認しました",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick=model::dismissPublish){Text(if(state.working)"中止" else "閉じる")}
                    if(state.result==null)Button(enabled=!state.working&&state.plan?.canPublish==true&&(!warning||acknowledged),onClick=model::generatePublish){Text("ZIPを生成")}
                    else { Button(enabled=!state.working,onClick=save){Text("ZIPを保存")};TextButton(enabled=!state.working,onClick={state.result?.file?.let{AndroidPublish(context).share(it)}}){Text("共有")} }
                }
            }
        }
    }
}

@Composable fun AssetRepairDialog(state: AssetRepairState, model: EditorViewModel, localFile: () -> Unit) {
    AlertDialog(onDismissRequest=model::closeAssetRepair,title={Text("素材を修復")},text={Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState())) {
        Text(state.reference);Text("素材管理の操作はUndo対象外です。元の素材を残し、参照と変更履歴を保存します。",style=MaterialTheme.typography.bodySmall)
        OutlinedTextField(state.url,model::repairUrl,label={Text("取得元・代替URL")},enabled=!state.working,modifier=Modifier.fillMaxWidth().semantics{contentDescription="代替素材URL"})
        if(state.working)LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let{Text(it,color=MaterialTheme.colorScheme.error)};state.notice?.let{Text(it)}
        TextButton(enabled=!state.working&&state.url.isNotBlank(),onClick=model::retryAsset){Text("このURLから再取得")}
        TextButton(enabled=!state.working,onClick=localFile){Text("端末内の素材で置き換える")}
        val standard=model.repairStandardName();if(standard!=null)TextButton(enabled=!state.working,onClick=model::repairWithStandard){Text("標準素材を使う: $standard")}
        Text("標準や代替素材への置換は、元作品の見た目・音を変える場合があります。",style=MaterialTheme.typography.bodySmall)
    }},confirmButton={TextButton(onClick=model::closeAssetRepair){Text("閉じる")}})
}
