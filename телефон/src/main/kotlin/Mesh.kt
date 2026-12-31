package work.maister.artifacts

import android.opengl.Matrix
import android.util.Base64
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

internal data class Mesh(val vertexData: FloatArray, val triangles: Int)
internal object Gltf {
    fun load(a: Artifact, source: (String)->File?): Mesh {
        require(a.entry.length() <= 128L*1024*1024) { "Модель больше 128 МиБ" }
        val raw = a.entry.readBytes()
        var bin: ByteArray? = null
        val j = if(a.entry.extension.equals("glb",true)) {
            val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            require(b.int==0x46546c67 && b.int==2 && b.int==raw.size) { "Неверный GLB v2" }
            var json: JSONObject? = null
            while(b.remaining()>=8) {
                val len=b.int; val kind=b.int; require(len>=0 && len<=b.remaining())
                val bytes=ByteArray(len); b.get(bytes)
                when(kind) { 0x4e4f534a -> json=JSONObject(bytes.toString(Charsets.UTF_8).trimEnd('\u0000',' ')); 0x004e4942 -> bin=bytes }
            }
            requireNotNull(json) { "Нет JSON в GLB" }
        } else JSONObject(raw.toString(Charsets.UTF_8))
        require(j.getJSONObject("asset").getString("version").startsWith("2")) {"Требуется glTF 2.0"}
        require((j.optJSONArray("extensionsRequired")?.length() ?: 0) == 0) {"Не поддерживаются обязательные расширения glTF"}
        val buffers = j.getJSONArray("buffers")
        var total = 0L
        val data = (0 until buffers.length()).map { i ->
            val spec=buffers.getJSONObject(i); val uri=spec.optString("uri")
            val bytes=when {
                uri.isEmpty() -> requireNotNull(bin) {"Отсутствует бинарный буфер"}
                uri.startsWith("data:") -> { require(uri.substringBefore(',').endsWith(";base64")); Base64.decode(uri.substringAfter(','),Base64.DEFAULT) }
                else -> {
                    val f=requireNotNull(source(android.net.Uri.decode(uri))) {"Не найден $uri; импортируйте папку"}
                    require(f.length()<=128*1024*1024L); f.readBytes()
                }
            }
            total+=bytes.size; require(total<=128L*1024*1024 && bytes.size>=spec.getInt("byteLength")) {"Буфер слишком велик или повреждён"}
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        }
        val views=j.getJSONArray("bufferViews"); val access=j.getJSONArray("accessors")
        fun accessor(id:Int, type:String, allowed:Set<Int>): Triple<ByteBuffer,Int,Int> {
            val ac=access.getJSONObject(id); require(!ac.has("sparse") && ac.getString("type")==type && ac.getInt("componentType") in allowed)
            val v=views.getJSONObject(ac.getInt("bufferView"))
            val component=ac.getInt("componentType")
            val width=when(component){5121->1;5123->2;else->4}
            val elem=width*if(type=="VEC3")3 else 1
            val stride=v.optInt("byteStride",elem)
            val count=ac.getInt("count")
            val start=v.optInt("byteOffset"); val off=ac.optInt("byteOffset")
            val viewLen=v.getInt("byteLength")
            val sourceBuffer=data[v.getInt("buffer")]
            val end=off.toLong()+(count-1L)*stride+elem
            require(count in 1..1_500_000 && stride>=elem && start>=0 && off>=0 && end<=viewLen &&
                start.toLong()+viewLen<=sourceBuffer.capacity()) {"Некорректный accessor"}
            val dup=sourceBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN); dup.position(start+off);dup.limit(start+viewLen)
            return Triple(dup.slice().order(ByteOrder.LITTLE_ENDIAN),count,stride)
        }
        val meshes=j.getJSONArray("meshes")
        val output=ArrayList<FloatArray>()
        var ntri=0
        val boundsMin=floatArrayOf(Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY)
        val boundsMax=floatArrayOf(Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY)
        fun emit(mid:Int, matrix:FloatArray) {
            val prim=meshes.getJSONObject(mid).getJSONArray("primitives")
            for(k in 0 until prim.length()) {
                val p=prim.getJSONObject(k); require(p.optInt("mode",4)==4) {"Поддерживаются треугольники"}
                val posId=p.getJSONObject("attributes").getInt("POSITION")
                val (pos,count,stride)=accessor(posId,"VEC3",setOf(5126))
                val indexed=p.has("indices")
                val ia=if(indexed) access.getJSONObject(p.getInt("indices")) else null
                val idx=if(indexed) accessor(p.getInt("indices"),"SCALAR",setOf(5121,5123,5125)) else null
                val ni=idx?.second ?: count
                require(ni%3==0 && ntri+ni/3<=300_000) {"Не более 300 000 треугольников"}
                ntri+=ni/3
                fun index(i:Int):Int {
                    val b=idx?.first ?: return i
                    val o=i*idx.third
                    return when(ia!!.getInt("componentType")){5121->b.get(o).toInt() and 255;5123->b.getShort(o).toInt() and 65535;else->b.getInt(o)}
                }
                val color = if(p.has("material")) j.getJSONArray("materials").getJSONObject(p.getInt("material")).optJSONObject("pbrMetallicRoughness")?.optJSONArray("baseColorFactor") else null
                val rgb=FloatArray(3){ c -> color?.optDouble(c,1.0)?.toFloat() ?: floatArrayOf(.65f,.53f,.92f)[c] }
                val out = FloatArray(ni*9)
                val points=Array(3){FloatArray(4)}
                val src=FloatArray(4)
                for(i in 0 until ni step 3) {
                    for(v in 0..2) {
                        val id=index(i+v); require(id in 0 until count)
                        for(c in 0..2) src[c]=pos.getFloat(id*stride+c*4)
                        src[3]=1f
                        Matrix.multiplyMV(points[v],0,matrix,0,src,0)
                        for(c in 0..2) {
                            val value=points[v][c]; require(value.isFinite())
                            boundsMin[c]=min(boundsMin[c],value); boundsMax[c]=max(boundsMax[c],value)
                        }
                    }
                    val ax=points[1][0]-points[0][0]; val ay=points[1][1]-points[0][1]; val az=points[1][2]-points[0][2]
                    val bx=points[2][0]-points[0][0]; val by=points[2][1]-points[0][1]; val bz=points[2][2]-points[0][2]
                    val nx=ay*bz-az*by;val ny=az*bx-ax*bz;val nz=ax*by-ay*bx
                    val len=sqrt(nx*nx+ny*ny+nz*nz).coerceAtLeast(1e-12f)
                    for(v in 0..2) {
                        val o=(i+v)*9
                        for(c in 0..2) {out[o+c]=points[v][c];out[o+6+c]=rgb[c]}
                        out[o+3]=nx/len;out[o+4]=ny/len;out[o+5]=nz/len
                    }
                }
                output.add(out)
            }
        }
        fun identity()=FloatArray(16).apply { Matrix.setIdentityM(this,0) }
        val nodes=j.optJSONArray("nodes")
        fun walk(id:Int,parent:FloatArray,active:Set<Int>) {
            require(active.size<64 && id !in active) {"Циклические узлы"}
            val n=nodes!!.getJSONObject(id)
            val m=identity()
            n.optJSONArray("matrix")?.let { a -> for(i in 0..15)m[i]=a.getDouble(i).toFloat() } ?: run {
                val t=n.optJSONArray("translation"); if(t!=null) Matrix.translateM(m,0,t.getDouble(0).toFloat(),t.getDouble(1).toFloat(),t.getDouble(2).toFloat())
                val q=n.optJSONArray("rotation")
                if(q!=null) {
                    val w=q.getDouble(3).coerceIn(-1.0,1.0)
                    val s=sqrt(max(0.0,1.0-w*w))
                    if(s>1e-6) Matrix.rotateM(m,0,Math.toDegrees(2*acos(w)).toFloat(),(q.getDouble(0)/s).toFloat(),(q.getDouble(1)/s).toFloat(),(q.getDouble(2)/s).toFloat())
                }
                val s=n.optJSONArray("scale"); if(s!=null) Matrix.scaleM(m,0,s.getDouble(0).toFloat(),s.getDouble(1).toFloat(),s.getDouble(2).toFloat())
            }
            val world=identity(); Matrix.multiplyMM(world,0,parent,0,m,0)
            if(n.has("mesh"))emit(n.getInt("mesh"),world)
            val children=n.optJSONArray("children")
            if(children!=null)for(i in 0 until children.length())walk(children.getInt(i),world,active+id)
        }
        val scenes=j.optJSONArray("scenes")
        if(scenes!=null && nodes!=null) {
            val roots=scenes.getJSONObject(j.optInt("scene",0)).getJSONArray("nodes")
            for(i in 0 until roots.length())walk(roots.getInt(i),identity(),emptySet())
        } else for(i in 0 until meshes.length())emit(i,identity())
        require(ntri>0) {"Нет геометрии"}
        val center=FloatArray(3){(boundsMin[it]+boundsMax[it])/2}
        val scale=(0..2).maxOf { boundsMax[it]-boundsMin[it] }.coerceAtLeast(1e-6f)
        val merged=FloatArray(ntri*27); var offset=0
        for(aData in output) { for(i in aData.indices step 9)for(c in 0..2)aData[i+c]=(aData[i+c]-center[c])/scale*2
            aData.copyInto(merged,offset);offset+=aData.size }
        return Mesh(merged,ntri)
    }
}
