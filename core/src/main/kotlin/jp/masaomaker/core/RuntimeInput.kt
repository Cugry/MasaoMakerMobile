package jp.masaomaker.core

/** Owns wrapper DOM controls only. The engine's keyboard handlers are left intact. */
object RuntimeInput {
    fun script(recordInputs: Boolean = false): String {
        val record = if (recordInputs) """if((!replay||(window.RuntimeReplay&&RuntimeReplay.config.counterfactual===true))&&window.RuntimeTelemetry&&RuntimeTelemetry.born!==null&&!RuntimeTelemetry.halt){
  if(this.total>=20000||this.events.length>=2048){this.complete=false;RuntimeTelemetry.halt=true;return}
  this.events.push([Math.min(600000,Math.floor(performance.now()-RuntimeTelemetry.born)),Math.max(0,RuntimeTelemetry.frames-1),code,down?0:1,this.source||(e.isTrusted?'Keyboard':'Synthetic'),this.sequence++]);this.total++}""" else ""
        return """<script>
window.RuntimeInput={held:new Set(),source:null,own:false,sequence:0,events:[],total:0,complete:true,
 dispatch:function(code,down,source){this.source=source||'Synthetic';this.own=this.source==='Replay';try{document.dispatchEvent(new KeyboardEvent(down?'keydown':'keyup',{keyCode:code,which:code,bubbles:true}))}finally{this.source=null;this.own=false}},
 clear:function(source){Array.from(this.held).forEach(code=>this.dispatch(code,false,source||'Synthetic'))},
 capture:function(e){const code=e.keyCode,down=e.type==='keydown';if(code<0||code>255)return;
 const replay=window.RuntimeReplay&&RuntimeReplay.status==='Replaying';
 if((replay&&!this.own)||(!replay&&!(window.__masaoStatus&&__masaoStatus.ready))){e.preventDefault();e.stopImmediatePropagation();return}
 if(this.held.has(code)===down){e.preventDefault();e.stopImmediatePropagation();return}
 if(down)this.held.add(code);else this.held.delete(code);
 $record
 },drain:function(){const e=this.events;this.events=[];return e},reset:function(){this.events=[];this.total=0;this.sequence=0;this.complete=true;this.held.clear()}};
window.addEventListener('keydown',e=>RuntimeInput.capture(e),true);window.addEventListener('keyup',e=>RuntimeInput.capture(e),true);
window.addEventListener('blur',()=>RuntimeInput.clear());
</script>"""
    }
}
