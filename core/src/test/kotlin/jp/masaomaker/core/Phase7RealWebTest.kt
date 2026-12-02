package jp.masaomaker.core

import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.File

/** Opt-in public Internet observation, never part of deterministic fixture tests. No source is executed or archived. */
class Phase7RealWebTest {
    @Test fun observePublicMasaoPagesWithProductionTransport() {
        assumeTrue(System.getProperty("phase7.webCheck") == "true")
        val urls=listOf("https://ryo-9399.github.io/Samples/game01.html", "https://ryo-9399.github.io/Samples/game25.html", "https://uhyohyo.net/masao/game_custom_pikachie.html", "https://uhyohyo.net/masao/game_inputplayer.html")
        val root=File(System.getProperty("masao.projectRoot"))
        val hashes=File(root,"app/src/main/assets/masao").listFiles().orEmpty().filter{it.extension in ImportedAssetFormats.mimeTypes}.associate{it.name to it.inputStream().use(ProjectArchive::sha256)}
        val records=urls.map{url->
            try{val r=RemoteImportCoordinator(PublicImportTransport(),hashes).analyze(url)
                buildJsonObject{put("url",url);put("finalUrl",r.finalUrl);put("charset",r.charset);put("bytes",r.fetchedBytes);put("timings",JsonObject(r.timingsMs.mapValues{JsonPrimitive(it.value)}));put("warnings",JsonArray(r.warnings.map(::JsonPrimitive)));put("engines",r.engines)
                    put("candidates",JsonArray(r.candidates.map{c->buildJsonObject{put("label",c.game.label);put("type",c.game.type);put("confidence",c.game.confidence.name);put("status",c.game.status.name);put("importable",c.importable);put("stages",c.project?.stages?.size?:0);put("assets",JsonArray(c.assets.map{a->buildJsonObject{put("reference",a.reference);put("status",a.status.name);put("sha256",a.sha256?:"");put("error",a.error?:"")}}));put("warnings",JsonArray(c.warnings.map(::JsonPrimitive)))}}))}
            }catch(e:Exception){buildJsonObject{put("url",url);put("error",e.message?:e.toString())}}
        }
        val output=File(System.getProperty("masao.evidence"), "phase7/real-web.json").apply { parentFile.mkdirs() };output.parentFile.mkdirs();output.writeText(JsonArray(records).toString())
        records.forEach{println("PHASE7_REAL_WEB $it")}
    }
}
