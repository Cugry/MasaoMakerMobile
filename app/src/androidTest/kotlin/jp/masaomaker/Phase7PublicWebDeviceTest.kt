package jp.masaomaker

import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import jp.masaomaker.core.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Explicit public Internet acceptance suite, separate from deterministic offline fixtures. */
class Phase7PublicWebDeviceTest {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    private fun web(v:View):WebView?=if(v is WebView)v else if(v is ViewGroup)(0 until v.childCount).firstNotNullOfOrNull{web(v.getChildAt(it))}else null
    @Test fun publicHttpAndHttpsImportAndOriginalRuntimeOptionsWorkOnAndroid(){
        val model=ViewModelProvider(rule.activity)[EditorViewModel::class.java];val app=rule.activity.application as MakerApplication;var id:String?=null
        val records=mutableListOf<JsonElement>()
        rule.waitUntil(30_000){!model.state.value.loading};rule.runOnUiThread{model.dismissError();model.back()};rule.waitUntil(30_000){model.state.value.workspace==null}
        try{
            app.importTransportForTests=null
            for(scheme in listOf("http","https")){
                val url="$scheme://ryo-9399.github.io/Samples/game01.html"
                rule.runOnUiThread{model.openRemoteImport();model.remoteUrl(url);model.analyzeRemoteImport()};rule.waitUntil(120_000){!model.state.value.remoteImport.working};assertNull(model.state.value.remoteImport.error)
                val r=model.state.value.remoteImport.result!!;assertEquals(1,r.candidates.size);assertTrue(r.candidates.single().importable)
                assertTrue(r.sourceUrl.startsWith("$scheme://"));assertTrue(r.candidates.single().assets.none{it.status in setOf(RemoteAssetStatus.Missing,RemoteAssetStatus.Unsupported)})
                records+=buildJsonObject{put("sourceUrl",r.sourceUrl);put("finalUrl",r.finalUrl);put("bytes",r.fetchedBytes);put("charset",r.charset);put("timings",JsonObject(r.timingsMs.mapValues{JsonPrimitive(it.value)}));put("warnings",JsonArray(r.warnings.map(::JsonPrimitive)));put("engines",r.engines);put("assets",JsonArray(r.candidates.single().assets.map{a->buildJsonObject{put("reference",a.reference);put("status",a.status.name);put("sha256",a.sha256?:"")}}))}
                println("PHASE7_ANDROID_PUBLIC source=${r.sourceUrl} final=${r.finalUrl} timings=${r.timingsMs} assets=${r.candidates.single().assets.map{it.status}}")
                if(scheme=="http"){
                    rule.runOnUiThread{model.commitRemoteImport(true)};rule.waitUntil(30_000){model.state.value.workspace!=null||model.state.value.remoteImport.error!=null};assertNull(model.state.value.remoteImport.error);id=model.state.value.workspace!!.project.id
                    rule.runOnUiThread{model.telemetry(false);model.play()};rule.waitUntil(30_000){model.state.value.runtime?.ready==true||model.state.value.runtime?.failures?.isNotEmpty()==true};assertTrue(model.state.value.runtime.toString(),model.state.value.runtime!!.ready)
                    val latch=CountDownLatch(1);var value="";rule.runOnUiThread{web(rule.activity.window.decorView)!!.evaluateJavascript("game.__mc.options['bc-use-rounddown']"){value=it;latch.countDown()}};assertTrue(latch.await(5,TimeUnit.SECONDS));assertEquals("true",value)
                    val bitmap=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!;File(rule.activity.getExternalFilesDir(null),"phase7-public-http-play.png").outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()
                    rule.runOnUiThread{model.stopPlay()};rule.waitUntil(30_000){model.state.value.runtime==null};rule.runOnUiThread{model.back()}
                }else rule.runOnUiThread{model.cancelRemoteImport(true)}
            }
            File(rule.activity.getExternalFilesDir(null),"phase7-public-web.json").writeText(JsonArray(records).toString())
        }finally{
            app.importTransportForTests=null
            rule.runOnUiThread{model.cancelRemoteImport(true)}
            if(model.state.value.runtime!=null){rule.runOnUiThread{model.stopPlay()};rule.waitUntil(30_000){model.state.value.runtime==null}}
            id?.let{created->rule.runOnUiThread{model.back();model.delete(created)};rule.waitUntil(30_000){model.state.value.index.none{it.id==created}}}
        }
    }
}
