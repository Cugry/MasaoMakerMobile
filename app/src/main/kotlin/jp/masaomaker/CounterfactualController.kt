package jp.masaomaker

import jp.masaomaker.core.*
import kotlinx.serialization.json.*

/** Uses the owned callback and input dispatcher. The original engine and its state are untouched. */
internal object CounterfactualController {
    fun script(request: ReplayRequest): String {
        val cf = request.counterfactual!!; val target = request.target; val session = request.timeline
        val historicalOutcome = if (session.events.any { it.t <= target.timestamp && it.type == TraceEventType.Death }) "HistoricalDeath" else if (session.events.any { it.t <= target.timestamp && it.type == TraceEventType.StageClear }) "HistoricalStageClear" else "HistoricalStopped"
        val config = buildJsonObject {
            put("counterfactual",true);put("policy",cf.policy.name);put("takeoverAtTarget",cf.takeoverAtTarget)
            put("target",target.timestamp);put("targetFrame",target.frame);put("historicalOutcome",historicalOutcome)
            put("inputs",JsonArray(session.inputs!!.events.filter{it.frame<=target.frame}.map{JsonArray(listOf(JsonPrimitive(it.t),JsonPrimitive(it.frame),JsonPrimitive(it.keyCode),JsonPrimitive(it.action==InputAction.Press),JsonPrimitive(it.sequence)))}))
            put("samples",JsonArray((0..target.sampleIndex).map{CounterfactualComparison.sample(session.samples[it])}))
            put("regions",buildJsonObject{cf.eligibility.changedRegions.forEach{(stage,rects)->put(stage.toString(),JsonArray(rects.map{JsonArray(listOf(JsonPrimitive(it.left),JsonPrimitive(it.top),JsonPrimitive(it.right),JsonPrimitive(it.bottom)))}))}})
        }.toString().replace("<","\\u003c")
        return """<script>
window.RuntimeReplay={config:$config,status:'Replaying',input:0,sample:0,elapsed:0,checks:0,matched:-1,first:null,error:null,diagnostic:null,cpu:0,maxCpu:0,takeover:null,requestTakeover:false,outcome:'Running',oldDeaths:0,currentDeaths:0,
 row:function(a){return [Math.floor(a.t),a.frame,a.stage-1,a.x,a.y,a.mode,a.c,a.ground,a.time,a.lives,a.abilities,a.deaths]},
 snapshot:function(){const c=document.querySelector('#game>canvas');if(!c)return null;const frozen=document.createElement('canvas');frozen.width=c.width;frozen.height=c.height;frozen.style.cssText=c.style.cssText;frozen.dataset.counterfactualFrozen='true';frozen.setAttribute('aria-label','停止直前のRuntime描画');frozen.getContext('2d').drawImage(c,0,0);return frozen},
 handoff:function(a){RuntimeInput.clear('Replay');this.status='HandedOff';this.takeover=a.frame;this.outcome='ManualTakeover';window.__masaoStatus.ready=true},
 step:function(ap,mode){const a=RuntimeTelemetry.lastState;if(!a)return;this.currentDeaths=a.deaths;if(this.status!=='Replaying')return;const began=performance.now(),cfg=this.config;this.elapsed=Math.floor(a.t);
 if(this.requestTakeover){this.handoff(a);return}
 while(this.sample<cfg.samples.length&&cfg.samples[this.sample][1]<=a.frame){const e=cfg.samples[this.sample++];if(e[1]!==a.frame){this.abort('Diverged','historical observation frame skipped');return}
 const actual=this.row(a),distance=Math.hypot(e[3]-a.x,e[4]-a.y)/32,reasons=[];let type='Position';
 if(e[2]!==actual[2])reasons.push('stage');if(e[11]!==a.deaths||e[9]!==a.lives)reasons.push('death');if(e[5]!==a.mode||e[6]!==a.c)reasons.push('condition');if(e[7]!==a.ground)reasons.push('ground');if(e[10]!==a.abilities)reasons.push('abilities');if(e[8]!==a.time)reasons.push('runtime time');if(distance>0.0001)reasons.push('position');
 type=reasons.indexOf('stage')>=0?'Stage':reasons.indexOf('death')>=0?'Death':reasons.indexOf('condition')>=0?'Condition':reasons.indexOf('ground')>=0?'Ground':reasons.indexOf('abilities')>=0?'Ability':reasons.indexOf('runtime time')>=0?'Timing':'Position';
 const severity=(type==='Stage'||type==='Death'||distance>1)?'Major':(type!=='Position'||distance>0.25)?'Meaningful':'Minor';this.checks++;this.error=distance;this.oldDeaths=e[11];
 if(!reasons.length||severity==='Minor'){if(!this.first)this.matched=a.frame}else if(!this.first){const rects=cfg.regions[String(actual[2])],points=[[e[3],e[4]],[a.x,a.y]],near=rects&&rects.some(r=>points.some(p=>{const x=(p[0]-16)/32,y=(p[1]-304)/32;return x>=r[0]-1&&x<=r[2]+1&&y>=r[1]-1&&y<=r[3]+1}));
 this.first={frame:a.frame,timestamp:e[0],expected:e,actual:actual,type:type,severity:severity,errorCells:distance,relation:!rects?'Unknown':near?'NearChangedRegion':'AwayFromChangedRegion',reasons:reasons};this.diagnostic=this.first;
 if(cfg.policy==='Stop'){this.outcome='StoppedAtDivergence';this.abort('Diverged');break}if(cfg.policy==='TakeOver'){this.handoff(a);break}}
 }
 if(this.status==='Replaying'&&a.frame>=cfg.targetFrame){if(cfg.takeoverAtTarget)this.handoff(a);else{this.outcome=this.currentDeaths>this.oldDeaths?'RegressionCandidate':this.oldDeaths>this.currentDeaths?'SurvivedPastHistoricalDeath':this.first?'DifferentObservedPath':'NoMeaningfulObservedDivergence';this.abort('Diverged')}}
 if(this.status==='Replaying')while(this.input<cfg.inputs.length&&cfg.inputs[this.input][1]<=a.frame){const e=cfg.inputs[this.input++];RuntimeInput.dispatch(e[2],e[3],'Replay')}
 const used=performance.now()-began;this.cpu+=used;this.maxCpu=Math.max(this.maxCpu,used)
 },abort:function(status,reason){if(this.status==='Cancelled'||this.status==='Diverged')return;const prior=this.status,frozen=status==='Diverged'?this.snapshot():null;RuntimeInput.clear('Replay');this.status=status==='Diverged'?'Diverged':'Cancelled';if(reason)this.diagnostic={reason:reason};if(this.status==='Cancelled')this.outcome=prior==='HandedOff'&&status==='Stopped'?'ManualStopped':'Cancelled';if(window.game&&!window.__masaoKilled){window.__masaoKilled=true;game.kill();if(frozen){document.getElementById('game').appendChild(frozen);fitGame()}}},
 summary:function(){return {phase:this.status,elapsedMs:this.elapsed,targetMs:this.config.target,fidelity:'Unknown',errorCells:this.error,checks:this.checks,diagnostic:this.diagnostic,comparison:null,counterfactual:{matchedUntilFrame:this.matched,checks:this.checks,firstDivergence:this.first,historicalOutcome:this.config.historicalOutcome,currentOutcome:this.outcome,takeoverFrame:this.takeover,comparisonCpuMs:this.cpu,maxComparisonMs:this.maxCpu}}}};
</script>"""
    }
}
