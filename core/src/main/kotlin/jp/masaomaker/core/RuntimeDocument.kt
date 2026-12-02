package jp.masaomaker.core

import kotlinx.serialization.json.*

object RuntimeDocument {
    fun data(project: MasaoProject, stage: Int): JsonObject {
        return project.runtimeProfile.adapter.testData(project, stage)
    }
    internal fun fxData(project: MasaoProject, stage: Int): JsonObject {
        require(stage in project.stages.indices)
        require(project.provenance?.get("extraction")?.jsonPrimitive?.content != "Partial") { "URL取込の未解決optionsがあります。Android Test Playでは元の挙動を確認できません。取込元・素材の状態を確認してください。" }
        require(project.stages.size <= 4) { "Test Playはランタイムの4ステージまでに対応します" }
        require(project.runtimeExtra.keys.none { it in OriginalRuntimeCompatibilityValidator.extensionKeys }) {
            "元Runtimeで利用できる標準拡張JavaScriptです。Android内Test Playでは未信頼の拡張JSを実行できません。HTMLで確認してください。"
        }
        val params = project.parameters + mapOf("stage_max" to project.stages.size.toString(), "stage_kaishi" to (stage + 1).toString(),
            "stage_select" to "1", "fx_bgm_switch" to "0")
        return MasaoAdapter.exportObject(project.copy(parameters = params))
    }

    fun html(data: JsonObject, telemetry: Boolean = false, intervalMs: Int = 33, replayScript: String = ""): String {
        val safe = data.toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        val probe = if (telemetry) "RuntimeTelemetry.sample(ap,mode);" else ""
        val probeScript = if (telemetry) RuntimeObserver.script(intervalMs) else ""
        return """<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; media-src 'self'"><meta name="viewport" content="width=device-width,initial-scale=1,user-scalable=no">
<style>html,body{margin:0;overflow:hidden;background:#10232b;color:white;font:16px sans-serif;touch-action:none}html,body,button{-webkit-user-select:none;user-select:none;-webkit-touch-callout:none}#game{display:flex;align-items:center;justify-content:center}#game>canvas{display:block;image-rendering:pixelated}#game>div{display:none}#controls{display:flex;gap:8px;position:fixed;bottom:8px;left:8px;right:8px}button{flex:1;min-height:64px;background:#244d55;color:white;border:1px solid #7ae4cf;border-radius:10px;font-size:22px}</style>
<script>window.__masaoKilled=false;window.__masaoStatus={ready:false,frames:0,mode:0,errors:[]};function fail(e){let t=String(e&&e.message||e);window.__masaoStatus.errors.push(t);console.error('MASAO_ERROR:'+t)}window.addEventListener('error',e=>fail(e.error||e.message));window.addEventListener('unhandledrejection',e=>fail(e.reason));</script>
<script src="CanvasMasao.js"></script>$probeScript${RuntimeInput.script(telemetry)}$replayScript</head><body><div id="game"></div><div id="controls"><button data-key="37">←</button><button data-key="39">→</button><button data-key="38">↑</button><button data-key="40">↓</button><button data-key="90">Z</button><button data-key="88">X</button><button data-key="32">跳ぶ</button></div>
<script id="data" type="application/json">$safe</script><script>
let fitSize='';function fitGame(){let c=document.querySelector('#game>canvas');if(!c)return;let w=innerWidth,h=Math.max(1,innerHeight-document.getElementById('controls').offsetHeight-16),size=[w,h,c.width,c.height].join(':');if(size===fitSize)return;fitSize=size;let scale=Math.min(w/c.width,h/c.height);c.style.width=Math.floor(c.width*scale)+'px';c.style.height=Math.floor(c.height*scale)+'px';document.getElementById('game').style.height=h+'px'}window.addEventListener('resize',fitGame);
try{let data=JSON.parse(document.getElementById('data').textContent);let focused=false,playFrames=0;window.game=new CanvasMasao.Game(data.params,'game',Object.assign(Object.keys(data).filter(k=>k.startsWith('bc-')).reduce((o,k)=>(o[k]=data[k],o),{}),{'advanced-map':data['advanced-map'],userJSCallback:function(g,mode,x,y,ap){fitGame();$probe window.__masaoStatus.frames++;window.__masaoStatus.mode=mode;if(!window.__masaoStatus.ready)ap.setModeWait(2,0);if(!focused){let c=document.querySelector('#game>canvas');c.dispatchEvent(new MouseEvent('mousedown',{bubbles:true}));c.dispatchEvent(new MouseEvent('mouseup',{bubbles:true}));focused=true}if(mode<100)ap.startGame();if(mode>=100&&mode<200&&window.game&&game.__mc.mp.ml_mode===100&&++playFrames>=2){window.__masaoStatus.ready=true}if(window.RuntimeReplay)RuntimeReplay.step(ap,mode)}}));
// Test Play controls must keep pointer input without text selection or long-press menus.
document.addEventListener('contextmenu',e=>e.preventDefault());document.addEventListener('selectstart',e=>e.preventDefault());
function key(code,down){RuntimeInput.dispatch(code,down,'Touch')}document.querySelectorAll('button[data-key]').forEach(b=>{b.addEventListener('pointerdown',e=>{e.preventDefault();b.setPointerCapture(e.pointerId);key(Number(b.dataset.key),true)});['pointerup','pointercancel','lostpointercapture'].forEach(n=>b.addEventListener(n,()=>key(Number(b.dataset.key),false)))});window.stopMasao=function(){if(window.RuntimeReplay)RuntimeReplay.abort('Stopped');RuntimeInput.clear();if(window.game){if(!window.__masaoKilled){window.__masaoKilled=true;game.kill()}window.game=null}window.__masaoStatus.ready=false};window.addEventListener('pagehide',window.stopMasao);
}catch(e){fail(e)}</script></body></html>"""
    }
}


