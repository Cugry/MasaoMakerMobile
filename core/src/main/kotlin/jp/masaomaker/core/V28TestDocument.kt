package jp.masaomaker.core

import kotlinx.serialization.json.JsonObject

/** Wrapper-owned controls and a bounded read-only observer. No game method is replaced. */
object V28TestDocument {
    fun html(data: JsonObject, telemetry: Boolean, intervalMs: Int, replayScript: String): String {
        require(replayScript.isEmpty()) { "Version 2.8 Exact / Counterfactual Replayは未対応です" }
        require(intervalMs in 16..200)
        val safe = data.toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        return """<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; media-src 'self'"><meta name="viewport" content="width=device-width,initial-scale=1,user-scalable=no">${TestPlayControls.style}
<script>window.__masaoKilled=false;window.__masaoStatus={ready:false,frames:0,mode:0,errors:[]};function fail(e){let t=String(e&&e.message||e);__masaoStatus.errors.push(t);console.error('MASAO_ERROR:'+t)}window.addEventListener('error',e=>fail(e.error||e.message));window.addEventListener('unhandledrejection',e=>fail(e.reason));</script><script src="CanvasMasao_v28.js"></script>${RuntimeInput.script(false)}${if (telemetry) observer(intervalMs) else ""}</head><body>${TestPlayControls.layout}<script id="data" type="application/json">$safe</script><script>
try{const data=JSON.parse(document.getElementById('data').textContent),options={};Object.keys(data).filter(k=>k.startsWith('bc-')).forEach(k=>options[k]=data[k]);window.game=new CanvasMasao.Game(data.params,'game',options);
let started=false,mouseTimer=null;const tick=setInterval(()=>{if(!window.game)return;const c=document.querySelector('#game>canvas'),mc=game.__mc,mp=mc&&mc.mp;if(!c||!mp)return;fitGame();__masaoStatus.mode=mp.ml_mode;if(!started&&mc.th_jm<=1&&mp.ml_mode===60){started=true;c.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));mouseTimer=setTimeout(()=>c.dispatchEvent(new MouseEvent('mouseup',{bubbles:true})),250)}if(mp.ml_mode===100)__masaoStatus.ready=true;__masaoStatus.frames++;${if (telemetry) "RuntimeTelemetry.sample(mp);" else ""}},$intervalMs);
window.stopMasao=function(){clearInterval(tick);clearTimeout(mouseTimer);RuntimeInput.clear();if(window.game){if(!window.__masaoKilled){window.__masaoKilled=true;game.kill()}window.game=null}__masaoStatus.ready=false};window.addEventListener('pagehide',window.stopMasao);
}catch(e){fail(e)}</script></body></html>"""
    }
    private fun observer(interval: Int) = """<script>
window.RuntimeTelemetry={born:null,lastSample:-1,previous:null,lastPlayedStage:0,run:0,total:0,dropped:0,halt:false,q:[],events:[],recent:[],frames:0,cpuMs:0,maxCpuMs:0,
event:function(t,type,s,detail){if(this.events.length>=512){this.halt=true;this.dropped++;return}this.events.push([t,type,s.stage,s.x,s.y,this.run,detail||''])},
sample:function(mp){if(this.halt||!mp.co_j)return;const now=performance.now(),playing=mp.ml_mode===100&&mp.co_j.c>=100&&mp.co_j.c<200;if(this.born===null){if(!playing)return;this.born=now}let t=Math.floor(now-this.born),s={stage:mp.stage,x:mp.co_j.x,y:mp.co_j.y,c:mp.co_j.c,mode:mp.ml_mode,playing:playing},p=this.previous;if(!Number.isFinite(s.x)||!Number.isFinite(s.y)||s.stage<1||s.stage>4)return;if(t>=600000||this.total>=40000){this.halt=true;this.event(Math.min(t,600000),'Limit',s,'bounded V28 position observer');return}
if(playing&&(!p||!p.playing||p.stage!==s.stage)){this.run++;this.event(t,this.lastPlayedStage===0?'PlayStart':this.lastPlayedStage!==s.stage?'StageChange':'Respawn',s);this.event(t,'StageStart',s);this.lastPlayedStage=s.stage}
if(p&&p.playing&&!playing&&[200,210,220,230,240,250].indexOf(s.c)>=0)this.event(t,'Death',s,'V28 observed condition '+s.c);
if(p&&mp.stage_cc>0&&!p.clear)this.event(t,'StageClear',s);s.clear=mp.stage_cc>0;if(p&&[400,410].indexOf(s.mode)>=0&&[400,410].indexOf(p.mode)<0)this.event(t,'GameClear',s);
if(t>this.lastSample&&t-this.lastSample>=$interval){if(this.q.length>=2048*8){this.halt=true;this.dropped++;return}let row=[t,s.stage,s.x,s.y,s.mode,s.c,-1,this.run];this.q.push.apply(this.q,row);this.recent.push.apply(this.recent,row);if(this.recent.length>128*8)this.recent.splice(0,8);this.total++;this.lastSample=t}this.previous=s},
drain:function(){let result={columns:8,samples:this.q,events:this.events,total:this.total,frames:0,cpuMs:0,maxCpuMs:0,dropped:this.dropped,halt:this.halt,inputComplete:false,time:this.born===null?0:Math.floor(performance.now()-this.born)};this.q=[];this.events=[];return result}};
Object.defineProperty(RuntimeTelemetry,'samples',{get:function(){let a=[];for(let i=0;i<this.recent.length;i+=8)a.push({t:this.recent[i],stage:this.recent[i+1],x:(this.recent[i+2]-32+16)/32,y:(this.recent[i+3]-320+16)/32,mode:this.recent[i+4],condition:this.recent[i+5]});return a}});</script>"""
}
