package jp.masaomaker.core

/** Android Test Play wrapper only. Observes the original public callback; never patches game methods. */
object RuntimeObserver {
    fun script(intervalMs: Int = 33): String {
        require(intervalMs in 16..200)
        return """<script>
window.RuntimeTelemetry={interval:$intervalMs,born:null,lastSample:-1,previous:null,lastPlayedStage:0,run:0,frames:0,cpuMs:0,maxCpuMs:0,total:0,dropped:0,halt:false,q:[],events:[],recent:[],dead:false,started:false,gameClear:false,deathCount:0,lastState:null,
event:function(t,type,stage,x,y,detail){if(this.events.length>=512){this.halt=true;this.dropped++;return}this.events.push([Math.min(600000,Math.floor(t)),type,stage,x,y,this.run,detail||''])},
push:function(s){if(this.total>=40000){this.halt=true;this.event(s.t,'Limit',s.stage,s.x,s.y,'40000 samples');return}if(s.t<=this.lastSample)return;let row=[Math.floor(s.t),s.stage,s.x,s.y,s.mode,s.c,s.ground,s.run];if(this.q.length>=2048*13){this.halt=true;this.dropped++;this.event(s.t,'Limit',s.stage,s.x,s.y,'observer buffer');return}this.q.push.apply(this.q,row.concat([s.frame,s.time,s.lives,s.abilities,s.deaths]));this.recent.push.apply(this.recent,row);if(this.recent.length>128*8)this.recent.splice(0,8);this.total++;this.lastSample=s.t},
sample:function(ap,mode){if(this.halt)return;let begin=performance.now(),mp=window.game&&game.__mc&&game.__mc.mp;if(!mp)return;let stage=mp.stage,c=ap.getMyObjectCondition(),ml=mp.ml_mode,cc=mp.stage_cc,playing=ml===100&&c>=100&&c<200,x=ap.getMyXReal(),y=ap.getMyYReal();if(this.born===null){if(!playing)return;this.born=begin}let t=begin-this.born;if(x===-1||y===-1){x=mp.co_j.x;y=mp.co_j.y}if(!Number.isFinite(x)||!Number.isFinite(y)||stage<1||stage>4)return;let ground=playing?ap.isRideGround():-1,abilities=(mp.j_fire_f?1:0)|(mp.j_jet_c>0?2:0)|(mp.j_helm_f?4:0)|(mp.j_tail_f?8:0)|(mp.j_drell_f?16:0)|(mp.j_v_c>0?32:0)|(mp.j_mizu_f?64:0)|(mp.j_hashigo_f?128:0),s={t:t,stage:stage,x:x,y:y,mode:mode,c:c,ground:ground,playing:playing,cc:cc,ml:ml,frame:this.frames,time:Number.isFinite(mp.time)?Math.max(0,mp.time):-1,lives:Number.isFinite(mp.j_left)?Math.max(0,mp.j_left):-1,abilities:abilities,deaths:this.deathCount,run:this.run},p=this.previous;
if(t>=600000){this.halt=true;this.event(t,'Limit',stage,x,y,'10 minute duration');return}
if(playing&&(!p||!p.playing)){this.run++;s.run=this.run;let nativeStart=!this.started||this.lastPlayedStage!==stage||this.dead||(p&&[90,91,96].indexOf(p.ml)>=0);if(!this.started){this.started=true;this.event(t,'PlayStart',stage,x,y)}else if(this.lastPlayedStage!==stage)this.event(t,'StageChange',stage,x,y);else if(this.dead)this.event(t,'Respawn',stage,x,y);else this.event(t,'Gap',stage,x,y,'alive observation resumed');if(nativeStart)this.event(t,'StageStart',stage,x,y);this.lastPlayedStage=stage;this.dead=false;this.push(s)}
let death=[200,210,220,230,240,250].indexOf(c)>=0;
let timeout=p&&p.playing&&!playing&&mp.time_max>0&&mp.time<=0&&cc===0;
if(!this.dead&&p&&p.playing&&(death||timeout)){this.dead=true;this.deathCount++;s.deaths=this.deathCount;this.event(t,'Death',stage,x,y,timeout?'timeout':'condition '+c)}
if(cc>0&&(!p||p.cc===0))this.event(t,'StageClear',stage,x,y,'MainProgram.stage_cc');
if((ml===400||ml===410)&&!this.gameClear){this.gameClear=true;this.event(t,'GameClear',stage,x,y,'MainProgram.ml_mode')}
if(playing){let boundary=p&&p.playing&&(p.ground!==ground||p.stage!==stage||p.c!==c),apex=p&&p.playing&&this.lastDy<0&&y-p.y>=0;
if(boundary&&p.stage===stage)this.push(p);if(boundary||apex||t-this.lastSample>=this.interval)this.push(s);if(p&&p.playing)this.lastDy=y-p.y}
if(!playing&&t-this.lastSample>=this.interval)this.push(s);this.lastState=s;this.previous=s;this.frames++;let used=performance.now()-begin;this.cpuMs+=used;this.maxCpuMs=Math.max(this.maxCpuMs,used)},
drain:function(){let result={columns:13,samples:this.q,events:this.events,total:this.total,frames:this.frames,cpuMs:this.cpuMs,maxCpuMs:this.maxCpuMs,dropped:this.dropped,halt:this.halt,inputs:window.RuntimeInput?RuntimeInput.drain():[],inputComplete:window.RuntimeInput?RuntimeInput.complete:false,time:this.born===null?0:Math.floor(performance.now()-this.born),replay:window.RuntimeReplay?RuntimeReplay.summary():null};this.q=[];this.events=[];return result},
reset:function(){this.born=performance.now();this.lastSample=-1;this.previous=null;this.lastPlayedStage=0;this.run=0;this.frames=0;this.total=0;this.q=[];this.events=[];this.recent=[];this.dead=false;this.started=false;this.gameClear=false;this.deathCount=0;this.halt=false;this.lastState=null;RuntimeInput.reset()}};
Object.defineProperty(RuntimeTelemetry,'samples',{get:function(){let a=[];for(let i=0;i<this.recent.length;i+=8)a.push({t:this.recent[i],stage:this.recent[i+1],x:(this.recent[i+2]-32+16)/32,y:(this.recent[i+3]-320+16)/32,mode:this.recent[i+4],condition:this.recent[i+5]});return a}});
</script>"""
    }
}
