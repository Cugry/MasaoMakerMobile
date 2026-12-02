package jp.masaomaker.core

import kotlin.math.*

/** Per-placement guides. Terrain edits create a new resolver; pan/zoom reuse cached results. */
class FxAthleticMotionResolver(private val project: MasaoProject, stageIndex: Int, private val catalog: Array<SpritePreview?>) {
    private val stage=project.stages[stageIndex]
    private val layer=stage.layers.first { it.kind==LayerKind.MAIN }
    private val cache=mutableMapOf<Triple<Int,Int,Int>,SpritePreview>()
    private val types=FxAthleticPreviews.keys.mapValues { (_,key)->project.parameters[key]?.toIntOrNull() ?: 1 }
    private val nativeCodes=types.mapValues { (_,type)->FxAthleticPreviews.mapCode(type) }
    private fun code(x: Int,y: Int): Int {
        if(x !in 0 until stage.width)return 20 // Native padded side walls.
        if(y !in 0 until stage.height)return 0
        var sx=x;var inherited=false
        while(sx>=0) {
            val id=(layer.rows[y][sx] as? TileCode.Number)?.value ?: return 0
            val type=types[id]
            if(type in 100..118){inherited=true;sx--;continue}
            val result=if(type!=null && (type in 2..264 || type in 1001..1249))nativeCodes.getValue(id)
                else when(id){in 97..106->id-77;in 107..116,121->40;60->18;62->19;85,86->50;91->15;93->10;in 49..57->id-48;else->0}
            return if(inherited && result !in 20..29)0 else result
        }
        return 0
    }
    fun resolve(id: Int,x: Int,y: Int): SpritePreview? {
        val base=catalog.getOrNull(id) ?: return null
        if(project.runtimeFamily!=RuntimeFamily.FX)return base
        val type=base.athleticType ?: if(id==78)1 else return base
        return cache.getOrPut(Triple(id,x,y)){resolve(base,type,x,y)}
    }
    private fun resolve(base: SpritePreview,type: Int,x: Int,y: Int): SpritePreview {
        if(type in 100..118) {
            val frame=if(x>0)code(x-1,y).takeIf {it in 20..29} else null
            return if(frame==null)base else base.copy(drawings=listOf(SpriteDrawing("drawImage",frame=frame)))
        }
        // Collision sizes are native object sizes, independent of the imported artwork's transparency.
        var ox=if(type in setOf(1,8,9,10,11,12,13,14,15,16,17,53,54,55,146,147,148,149,150))-1f else 0f
        var oy=0f;var w=3f;var h=2f
        if(type==51){w=2f;h=3f}
        if(type in setOf(6,62)){w=2.5f;h=2f}
        fun blocked(cx: Float,cy: Float,vertical: Boolean,threshold: Int): Boolean {
            val a=if(vertical)floor(cx).toInt() else floor(cy).toInt()
            val b=if(vertical)floor(cx+w-1/32f).toInt() else floor(cy+h-1/32f).toInt()
            return (a..b).any { if(vertical)code(it,floor(cy).toInt())>=threshold else code(floor(cx).toInt(),it)>=threshold }
        }
        fun limit(vertical: Boolean,negative: Boolean,distance: Float,threshold: Int=18,clearance: Float=0f): Float {
            val start=if(vertical)oy else ox
            val origin=if(vertical)y else x
            val extent=if(vertical)h else w
            val cross=if(vertical)x+ox else y+oy
            val first=if(negative)ceil(origin+start-clearance).toInt()-1 else floor(origin+start+extent).toInt()
            val end=if(negative)floor(origin+start-distance-clearance).toInt() else ceil(origin+start+distance+extent).toInt()
            val rows=if(negative)first downTo end else first..end
            for(i in rows) {
                if(blocked(if(vertical)cross else i.toFloat(),if(vertical)i.toFloat() else cross,vertical,threshold)) {
                    val contact=if(negative)i+1+clearance-origin else i-extent-origin
                    return if(negative)max(start-distance,min(start,contact)) else min(start+distance,max(start,contact))
                }
            }
            return if(negative)start-distance else start+distance
        }
        fun line(a: Float,b: Float,vertical: Boolean=true,both: Boolean=true,label: String=""): SpriteMotion {
            val cx=(base.bounds.left+base.bounds.right)/2;val cy=(base.bounds.top+base.bounds.bottom)/2
            val points=if(vertical)listOf(SpriteOffset(cx,a+cy-oy),SpriteOffset(cx,b+cy-oy))
                else listOf(SpriteOffset(a+cx-ox,cy),SpriteOffset(b+cx-ox,cy))
            return SpriteMotion(points,bidirectional=both,absolute=true,caption=label)
        }
        val down=(stage.height-y).coerceAtLeast(0).toFloat()
        val up=y.toFloat().coerceAtLeast(0f)
        val left=(x+ox).coerceAtLeast(0f);val right=(stage.width-x-ox-w).coerceAtLeast(0f)
        val motions=when(type) {
            1->listOf(line(oy,limit(true,false,4f)))
            8->listOf(line(limit(true,true,4f),oy))
            9->listOf(line(limit(false,true,5f),ox,false))
            10->listOf(line(ox,limit(false,false,5f),false))
            15->listOf(line(limit(true,true,4f),limit(true,false,4f)))
            16->listOf(line(limit(false,true,5f),limit(false,false,5f),false))
            12,17,146,147->listOf(line(oy,limit(true,false,down),both=type==17,label=if(type==147)"重力で落下" else "近づくと落下"))
            13->listOf(line(oy,limit(true,true,(up-1).coerceAtLeast(0f),clearance=1f),label="乗ると動く"))
            14->listOf(line(oy,limit(true,false,(down-1).coerceAtLeast(0f)),label="乗ると動く"))
            51,53->listOf(line(limit(true,true,up),limit(true,false,down-(if(type==51)3f else 1f))))
            52->listOf(line(limit(false,true,left),limit(false,false,right),false))
            54,55->listOf(horizontalDossun(x,y,if(type==55)"乗ると動く" else ""))
            148->listOf(line(limit(false,true,left,20),limit(false,false,right,20),false,label="押す・地形で変化"),line(oy,limit(true,false,down),both=false,label="重力"))
            149->listOf(line(oy,limit(true,true,up),label="下から押す"))
            2,3->{
                ox=1f;w=1/32f;h=14/32f
                listOf(line(0f,limit(true,false,down,20),both=false,label="乗ると落下"))
            }
            6->listOf(line(ox,limit(false,false,right,20),false,false,"乗ると動く"))
            62->listOf(line(limit(false,true,left,20),limit(false,false,right,20),false,label="方向キー・地形で変化"),line(limit(true,true,up,20),limit(true,false,down,20),label="方向キー・地形で変化"))
            in 47..50,in 63..66->{
                val direction=if(type>=63)type-63 else type-47
                w=1f;h=1f;ox=if(direction==2)1f else 0f;oy=if(direction==0)1f else 0f
                val vertical=direction<=1;val negative=direction==0||direction==2
                val start=if(vertical)oy else ox
                // These are growing tips rather than moving rectangular sprites.
                val end=limit(vertical,negative,if(negative)6f else 5f,if(direction==0)18 else 20)+(if(negative)0f else 1f)
                listOf(SpriteMotion(if(vertical)listOf(SpriteOffset(.75f,start),SpriteOffset(.75f,end))else listOf(SpriteOffset(start,.75f),SpriteOffset(end,.75f)),absolute=true,caption="伸縮"))
            }
            84,85,86->{
                val top=if(type==85)0f else if(type==84)-4f else -2f
                val bottom=if(type==84)2f else if(type==85)6f else 4f
                listOf(SpriteMotion(listOf(SpriteOffset(-2f,top),SpriteOffset(4f,top),SpriteOffset(4f,bottom),SpriteOffset(-2f,bottom)),closed=true,absolute=true,caption="最大3倍に伸縮"))
            }
            138,139->listOf(SpriteMotion(listOf(SpriteOffset(0f,.5f),SpriteOffset(0f,down+4.5f)),bidirectional=type==139,absolute=true,caption="乗ると動く"))
            249,250->{w=1f;h=1f;listOf(line(0f,limit(true,false,down,20),both=false,label="落下"))}
            11,150,171,172->{
                // Bounce height follows the native discrete velocity integration, including integer rounding.
                val circle=type>=171
                ox=if(circle).5f else -1f;oy=if(circle).5f else 0f
                w=if(circle)1/32f else 3f;h=if(circle)(if(type==171)97f else 129f)/32 else 2f
                val ground=limit(true,false,down,20)
                var velocity=if(circle)-92 else -100;var rise=0
                while(velocity<0){velocity+=if(circle)4 else 5;rise+=if(circle&&velocity< -60)-6 else floor(velocity/10f).toInt()}
                val peak=min(oy,ground+rise/32f)
                val vertical=line(peak,ground,label=if(type==11)"跳ねて左右移動・地形で変化" else "地形に着地して跳ねる")
                if(type==11)listOf(vertical,line(limit(false,true,left),limit(false,false,right),false,label="地形で経路変化"))else listOf(vertical)
            }
            else->return base
        }
        return base.copy(motions=motions.filter { it.points.distinct().size>1 })
    }
    /** Native c410/c4=12 walks the slope under its centre, rather than treating it as a side wall. */
    private fun horizontalDossun(x: Int,y: Int,label: String): SpriteMotion {
        fun tile(px: Int,py: Int)=code(Math.floorDiv(px,32),Math.floorDiv(py,32))
        fun row(py: Int)=Math.floorDiv(py,32)*32
        fun slope(px: Int,py: Int)=row(py)-31+if(tile(px,py)==18)31-Math.floorMod(px,32)else Math.floorMod(px,32)
        fun walk(direction: Int): List<SpriteOffset> {
            var px=(x-1)*32;var py=y*32
            val points=mutableListOf<SpriteOffset>()
            fun add(){
                val p=SpriteOffset((px+48-x*32)/32f,(py+32-y*32)/32f)
                if(points.lastOrNull()==p)return
                if(points.size>=2){val a=points[points.size-2];val b=points.last();if(abs((b.x-a.x)*(p.y-b.y)-(b.y-a.y)*(p.x-b.x))<.0001f)points.removeAt(points.lastIndex)}
                points.add(p)
            }
            add()
            repeat(stage.width*8+32) {
                val under=tile(px+47,py+63)
                var stopped=false
                if(under==18 || under==19) {
                    val descending=(under==18 && direction<0)||(under==19 && direction>0)
                    if(Math.floorDiv(px+47,32)!=Math.floorDiv(px+47+direction*4,32))py=row(py+63)-if(descending)32 else 64
                    px+=direction*4
                    if(tile(px+47,py+63) in 18..19)py=slope(px+47,py+63)-32
                    if(descending && tile(px+47,py+64)==under)py=slope(px+47,py+64)-32
                }else {
                    px+=direction*4
                    val entering=if(direction<0)18 else 19
                    if(tile(px+47,py+64)==entering)py=slope(px+47,py+64)-32
                    val side=if(direction<0)px-1 else px+96
                    val reduced=if(direction<0)tile(px+16,py+63)==19 || tile(px+32,py+63)==19
                        else tile(px+80,py+63)==18 || tile(px+64,py+63)==18
                    if(tile(side,py)>=20 || !reduced && (tile(side,py+31)>=20 || tile(side,py+63)>=20)) {
                        px=if(direction<0)row(side)+32 else row(side)-96;stopped=true
                    }
                }
                add()
                if(stopped || px<0 || px>=stage.width*32 || py< -320 || py>stage.height*32)return points
            }
            return points
        }
        return SpriteMotion(walk(-1).reversed()+walk(1).drop(1),absolute=true,caption=label)
    }
}
