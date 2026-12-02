package jp.masaomaker

import android.webkit.WebView
import jp.masaomaker.core.*
import kotlinx.serialization.json.*

data class CounterfactualConfig(val eligibility: CounterfactualEligibility, val policy: CounterfactualPolicy = CounterfactualPolicy.Stop, val takeoverAtTarget: Boolean = false)
data class ReplayRequest(val source: TraceSession, val timeline: TraceSession, val target: ReplayTarget, val sourceTarget: ReplayTarget = target, val counterfactual: CounterfactualConfig? = null)
enum class ReplayPhase { Preparing, Replaying, HandedOff, Diverged, Cancelled }
data class ReplayState(val phase: ReplayPhase = ReplayPhase.Preparing, val elapsedMs: Long = 0,
    val targetMs: Long = 0, val fidelity: FidelityResult = FidelityResult.Unknown, val errorCells: Float? = null,
    val diagnostic: String = "", val checks: Int = 0, val comparison: String = "", val counterfactual: CounterfactualResult? = null)

/** One controller per WebView. Dispatch runs in our callback, after the original engine update.
 * No Android timer, runtime method replacement, internal state writes or player teleport. */
class ReplayController(private val request: ReplayRequest) {
    fun script(): String {
        if (request.counterfactual != null) return CounterfactualController.script(request)
        val s = request.timeline.samples
        val target = request.target
        val config = buildJsonObject {
            put("target", target.timestamp); put("targetFrame", target.frame)
            put("inputs", JsonArray(request.timeline.inputs!!.events.filter { it.frame <= target.frame }.map {
                JsonArray(listOf(JsonPrimitive(it.t), JsonPrimitive(it.frame), JsonPrimitive(it.keyCode), JsonPrimitive(it.action == InputAction.Press), JsonPrimitive(it.sequence)))
            }))
            put("samples", JsonArray((0..target.sampleIndex).map { i -> JsonArray(listOf(
                JsonPrimitive(s.times[i]), JsonPrimitive(s.frames[i]), JsonPrimitive(s.stages[i] + 1), JsonPrimitive(s.xs[i]), JsonPrimitive(s.ys[i]),
                JsonPrimitive(s.modes[i]), JsonPrimitive(s.conditions[i]), JsonPrimitive(s.grounds[i]), JsonPrimitive(s.runtimeTimes[i]),
                JsonPrimitive(s.lives[i]), JsonPrimitive(s.abilities[i]), JsonPrimitive(s.deathCounts[i]))) }))
        }.toString().replace("<", "\\u003c")
        return """<script>
window.RuntimeReplay={config:$config,status:'Replaying',input:0,sample:0,lastInput:null,elapsed:0,checks:0,fidelity:'Unknown',worst:'Exact',error:null,diagnostic:null,comparison:null,
 step:function(ap,mode){if(this.status!=='Replaying')return;const a=RuntimeTelemetry.lastState;if(!a)return;
  const cfg=this.config;this.elapsed=Math.floor(a.t);
  while(this.sample<cfg.samples.length&&cfg.samples[this.sample][1]<=a.frame){const e=cfg.samples[this.sample++];
   if(e[1]!==a.frame){this.abort('Diverged','observed frame skipped');return}
   const err=Math.hypot(e[3]-a.x,e[4]-a.y)/32,reason=[];
   if(e[2]!==a.stage)reason.push('stage');if(e[5]!==a.mode)reason.push('mode');if(e[6]!==a.c)reason.push('condition');if(e[7]!==a.ground)reason.push('ground');
   if(e[8]>=0&&e[8]!==a.time)reason.push('runtime time');if(e[9]>=0&&e[9]!==a.lives)reason.push('life boundary');if(e[10]>=0&&e[10]!==a.abilities)reason.push('known abilities');if(e[11]>=0&&e[11]!==a.deaths)reason.push('death count');if(err>0.25)reason.push('position');
   this.comparison={timestamp:e[0],expected:e,actual:a,lastInput:this.lastInput};this.checks++;this.error=err;const result=reason.length?'Diverged':(e.slice(8).some(v=>v<0)?'Unknown':(err<0.0001?'Exact':'Close'));
   if(result==='Diverged'||result==='Unknown'||(result==='Close'&&this.worst==='Exact'))this.worst=result;this.fidelity=this.worst;
   if(reason.length){this.diagnostic={timestamp:e[0],expected:e,actual:a,lastInput:this.lastInput,reasons:reason};this.abort('Diverged');return}
  }
  if(a.frame>=cfg.targetFrame){if(this.fidelity==='Unknown'){this.abort('Diverged','target fidelity unknown');return}this.status='HandedOff';window.__masaoStatus.ready=true;RuntimeInput.clear('Replay');RuntimeTelemetry.reset();RuntimeTelemetry.sample(ap,mode);return}
  while(this.input<cfg.inputs.length&&cfg.inputs[this.input][1]<=a.frame){const e=cfg.inputs[this.input++];this.lastInput=e;RuntimeInput.dispatch(e[2],e[3],'Replay')}
 },abort:function(status,reason){if(this.status==='HandedOff'||this.status==='Cancelled'||this.status==='Diverged')return;this.status=status||'Cancelled';if(reason&&!this.diagnostic)this.diagnostic={reason:reason};RuntimeInput.clear('Replay');if(window.game&&!window.__masaoKilled){window.__masaoKilled=true;game.kill()}},
 summary:function(){return {phase:this.status,elapsedMs:this.elapsed,targetMs:this.config.target,fidelity:this.fidelity,errorCells:this.error,checks:this.checks,diagnostic:this.diagnostic,comparison:this.comparison}}};
</script>"""
    }
    fun abort(view: WebView, reason: String = "Cancelled") {
        require(reason in setOf("Cancelled", "Stopped", "Background", "Recreated"))
        view.evaluateJavascript("window.RuntimeReplay&&RuntimeReplay.abort('$reason')", null)
    }
    companion object {
        // This section measures bridge-result decoding, not JavaScript comparison CPU.
        fun decode(batch: String): ReplayState? = PerformanceSections.span("ReplaySummaryDecode") {
            val encoded = MasaoAdapter.json.parseToJsonElement(batch).jsonPrimitive.contentOrNull ?: return@span null
            if (encoded == "null") return@span null
            val r = MasaoAdapter.json.parseToJsonElement(encoded).jsonObject["replay"]?.takeUnless { it == JsonNull }?.jsonObject ?: return@span null
            val phase = when (r.getValue("phase").jsonPrimitive.content) {
                "Replaying" -> ReplayPhase.Replaying; "HandedOff" -> ReplayPhase.HandedOff; "Diverged" -> ReplayPhase.Diverged; else -> ReplayPhase.Cancelled
            }
            return@span ReplayState(phase, r.getValue("elapsedMs").jsonPrimitive.long, r.getValue("targetMs").jsonPrimitive.long,
                FidelityResult.valueOf(r.getValue("fidelity").jsonPrimitive.content), r["errorCells"]?.jsonPrimitive?.floatOrNull,
                r["diagnostic"]?.takeUnless { it == JsonNull }?.toString()?.take(3000).orEmpty(), r.getValue("checks").jsonPrimitive.int,
                r["comparison"]?.takeUnless { it == JsonNull }?.toString()?.take(3000).orEmpty(),
                r["counterfactual"]?.takeUnless { it == JsonNull }?.jsonObject?.let(CounterfactualComparison::decode))
        }
    }
}
