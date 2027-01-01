package work.maister.artifacts

import android.opengl.Matrix
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

internal data class ModelTexture(val bitmap:Bitmap,val mag:Int,val min:Int,val wrapS:Int,val wrapT:Int)
internal data class ModelMaterial(val color:FloatArray,val texture:Int?,val metallic:Float,val roughness:Float,
    val emissive:FloatArray,val alphaMode:String,val alphaCutoff:Float,val doubleSided:Boolean)
internal data class ModelPart(val first:Int,val count:Int,val material:ModelMaterial,val center:FloatArray,val mirrored:Boolean)
internal data class Mesh(val vertexData: FloatArray, val triangles: Int,
    val parts:List<ModelPart>,val textures:List<ModelTexture>,val limitations:List<String>) {
    fun close(){textures.map{it.bitmap}.distinct().forEach{it.recycle()}}
    companion object { const val STRIDE=12 } // position, normal, UV, RGBA
}
internal object Gltf {
    fun load(a: Artifact, source: (String)->File?): Mesh {
        require(a.entry.length() <= 128L*1024*1024) { "Модель больше 128 МиБ" }
        var bin: ByteArray? = null
        val j = if(a.entry.extension.equals("glb",true)) {
            a.entry.inputStream().buffered().use { input->
                fun readInt():Int { val bytes=input.readNBytes(4);require(bytes.size==4){"Повреждён GLB"};return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).int }
                require(readInt()==0x46546c67&&readInt()==2&&readInt().toLong()==a.entry.length()){"Неверный GLB v2"}
                var remaining=a.entry.length()-12
                var json:JSONObject?=null
                while(remaining>=8){
                    val len=readInt();val kind=readInt();remaining-=8
                    require(len>=0&&len.toLong()<=remaining&&len%4==0){"Повреждён GLB"}
                    when(kind){
                        0x4e4f534a->{require(json==null&&bin==null&&len in 1..(16*1024*1024));json=JSONObject(input.readNBytes(len).also{require(it.size==len)}.toString(Charsets.UTF_8).trimEnd('\u0000',' '))}
                        0x004e4942->{require(json!=null&&bin==null);bin=input.readNBytes(len).also{require(it.size==len)}}
                        else->input.skipNBytes(len.toLong())
                    }
                    remaining-=len
                }
                require(remaining==0L){"Повреждён GLB"}
                requireNotNull(json){"Нет JSON в GLB"}
            }
        } else {
            require(a.entry.length()<=16L*1024*1024){"JSON glTF больше 16 МиБ"}
            JSONObject(a.entry.readText())
        }
        require(j.getJSONObject("asset").getString("version").startsWith("2")) {"Требуется glTF 2.0"}
        require((j.optJSONArray("extensionsRequired")?.length() ?: 0) == 0) {"Не поддерживаются обязательные расширения glTF"}
        // glTF URIs are relative to the entry document, not the package root. No network/file scheme.
        fun local(uri:String):File {
            val parsed=Uri.parse(uri)
            require(parsed.scheme==null&&parsed.authority==null&&!uri.startsWith("/")&&
                parsed.query==null&&parsed.fragment==null) {"Недопустимый адрес ресурса"}
            val relative=Uri.decode(uri)
            require(relative.isNotBlank()&&!relative.contains('\\')&&!relative.contains('\u0000')) {"Недопустимый путь"}
            val path=File(a.entry.parentFile,relative).canonicalFile
            require(path.path.startsWith(a.root.canonicalPath+"/")) {"Ресурс вне пакета"}
            return requireNotNull(source(path.relativeTo(a.root.canonicalFile).invariantSeparatorsPath)) {"Не найден ресурс; импортируйте папку"}
        }
        val limitations=linkedSetOf<String>()
        if((j.optJSONArray("animations")?.length()?:0)>0)limitations+="Анимации не воспроизводятся"
        if((j.optJSONArray("skins")?.length()?:0)>0)limitations+="Скелетная деформация не поддерживается"
        val buffers = j.getJSONArray("buffers")
        var total = 0L
        val data = (0 until buffers.length()).map { i ->
            val spec=buffers.getJSONObject(i); val uri=spec.optString("uri")
            val declared=spec.getLong("byteLength");require(declared in 1..128L*1024*1024&&total+declared<=128L*1024*1024){"Буфер слишком велик или повреждён"}
            val bytes=when {
                uri.isEmpty() -> {require(i==0);requireNotNull(bin) {"Отсутствует бинарный буфер"}}
                uri.startsWith("data:") -> { require(uri.substringBefore(',').endsWith(";base64")); Base64.decode(uri.substringAfter(','),Base64.DEFAULT) }
                else -> {
                    val f=local(uri)
                    require(f.length()<=128*1024*1024L&&total+f.length()<=128L*1024*1024); f.readBytes()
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
            val elem=width*when(type){"VEC2"->2;"VEC3"->3;"VEC4"->4;else->1}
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
        val parts=ArrayList<ModelPart>()
        val textures=ArrayList<ModelTexture>()
        val textureIds=mutableMapOf<Int,Int>()
        val images=mutableMapOf<Int,Bitmap>()
        var decodedBytes=0L;var uploadBytes=0L
        var ntri=0
        // Peak parse keeps primitive arrays and a merged copy, plus binary data and decoded textures.
        val memoryLimit=minOf(192L*1024*1024,(Runtime.getRuntime().maxMemory()*.72).toLong())
        fun budget(){require(total+decodedBytes+2L*ntri*3*Mesh.STRIDE*4<=memoryLimit){"Модель превышает безопасный бюджет памяти устройства"}}
        try {
        fun texture(id:Int):Int=textureIds.getOrPut(id) {
            require(textures.size<128) {"Не более 128 текстур"}
            val t=j.getJSONArray("textures").getJSONObject(id)
            val imageId=t.getInt("source")
            val bitmap=images.getOrPut(imageId) {
                val image=j.getJSONArray("images").getJSONObject(imageId)
                val uri=image.optString("uri")
                val bytes=when {
                    image.has("bufferView")->{
                        val bv=views.getJSONObject(image.getInt("bufferView"))
                        val b=data[bv.getInt("buffer")].duplicate()
                        val off=bv.optInt("byteOffset");val len=bv.getInt("byteLength")
                        require(off>=0&&len in 1..(32*1024*1024)&&off.toLong()+len<=b.capacity()) {"Повреждённое изображение"}
                        b.position(off);ByteArray(len).also{b.get(it)}
                    }
                    uri.startsWith("data:")->{
                        require(uri.length<=45*1024*1024&&uri.substringBefore(',').endsWith(";base64")) {"Слишком большое изображение"}
                        Base64.decode(uri.substringAfter(','),Base64.DEFAULT)
                    }
                    else->{val f=local(uri);require(f.length() in 1..(32L*1024*1024));f.readBytes()}
                }
                require(bytes.size in 1..(32*1024*1024))
                val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
                require(opts.outMimeType in setOf("image/png","image/jpeg","image/webp")&&
                    opts.outWidth in 1..4096&&opts.outHeight in 1..4096) {"Текстура должна быть PNG/JPEG/WebP до 4096 × 4096"}
                decodedBytes+=opts.outWidth.toLong()*opts.outHeight*4
                require(decodedBytes<=64L*1024*1024) {"Текстуры больше 64 МиБ"};budget()
                opts.inJustDecodeBounds=false;opts.inPreferredConfig=Bitmap.Config.ARGB_8888
                opts.inPremultiplied=false;opts.inScaled=false
                requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)) {"Не удалось декодировать текстуру"}
            }
            val sampler=if(t.has("sampler"))j.getJSONArray("samplers").getJSONObject(t.getInt("sampler")) else JSONObject()
            val mag=sampler.optInt("magFilter",9729); val min=sampler.optInt("minFilter",9987)
            val ws=sampler.optInt("wrapS",10497);val wt=sampler.optInt("wrapT",10497)
            require(mag in setOf(9728,9729)&&min in setOf(9728,9729,9984,9985,9986,9987)&&
                ws in setOf(33071,33648,10497)&&wt in setOf(33071,33648,10497)) {"Неизвестный sampler"}
            uploadBytes+=bitmap.width.toLong()*bitmap.height*4
            require(uploadBytes<=64L*1024*1024) {"Текстуры больше 64 МиБ"}
            textures.add(ModelTexture(bitmap,mag,min,ws,wt));textures.lastIndex
        }
        fun factors(a:JSONArray?,n:Int,default:Float):FloatArray=FloatArray(n){i->
            (a?.getDouble(i)?.toFloat()?:default).also{require(it.isFinite()&&it in 0f..1f)}
        }
        fun material(p:JSONObject):Pair<ModelMaterial,Int>{
            val m=if(p.has("material"))j.getJSONArray("materials").getJSONObject(p.getInt("material")) else JSONObject()
            val pbr=m.optJSONObject("pbrMetallicRoughness")?:JSONObject()
            if(pbr.has("metallicRoughnessTexture")||m.has("normalTexture")||m.has("occlusionTexture")||m.has("emissiveTexture"))
                limitations+="Используется только базовая цветовая текстура"
            val tex=pbr.optJSONObject("baseColorTexture")
            if(tex?.has("extensions")==true||m.has("extensions"))limitations+="Часть расширений материалов не поддерживается"
            val texId=tex?.let{texture(it.getInt("index"))}
            val alpha=m.optString("alphaMode","OPAQUE")
            require(alpha in setOf("OPAQUE","MASK","BLEND"))
            val cutoff=m.optDouble("alphaCutoff",.5).toFloat()
            val metal=pbr.optDouble("metallicFactor",1.0).toFloat();val rough=pbr.optDouble("roughnessFactor",1.0).toFloat()
            require(cutoff.isFinite()&&cutoff>=0&&metal in 0f..1f&&rough in 0f..1f)
            return ModelMaterial(factors(pbr.optJSONArray("baseColorFactor"),4,1f),texId,metal,rough,
                factors(m.optJSONArray("emissiveFactor"),3,0f),alpha,cutoff,m.optBoolean("doubleSided")) to (tex?.optInt("texCoord",0)?:0)
        }
        fun components(acId:Int,b:ByteBuffer,offset:Int):Float {
            val ac=access.getJSONObject(acId)
            return when(ac.getInt("componentType")){
                5126->b.getFloat(offset)
                5121->{require(ac.optBoolean("normalized"));(b.get(offset).toInt() and 255)/255f}
                5123->{require(ac.optBoolean("normalized"));(b.getShort(offset).toInt() and 65535)/65535f}
                else->error("Неизвестный формат атрибута")
            }.also{require(it.isFinite())}
        }
        fun width(acId:Int)=when(access.getJSONObject(acId).getInt("componentType")){5121->1;5123->2;else->4}
        val boundsMin=floatArrayOf(Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY,Float.POSITIVE_INFINITY)
        val boundsMax=floatArrayOf(Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY,Float.NEGATIVE_INFINITY)
        fun emit(mid:Int, matrix:FloatArray) {
            val prim=meshes.getJSONObject(mid).getJSONArray("primitives")
            for(k in 0 until prim.length()) {
                val p=prim.getJSONObject(k)
                require(parts.size<4096){"Не более 4096 примитивов"}
                if(p.has("targets"))limitations+="Морфинг не поддерживается"
                require(p.optInt("mode",4)==4) {"Поддерживаются треугольники"}
                val posId=p.getJSONObject("attributes").getInt("POSITION")
                val (pos,count,stride)=accessor(posId,"VEC3",setOf(5126))
                val indexed=p.has("indices")
                val ia=if(indexed) access.getJSONObject(p.getInt("indices")) else null
                val idx=if(indexed) accessor(p.getInt("indices"),"SCALAR",setOf(5121,5123,5125)) else null
                val ni=idx?.second ?: count
                require(ni%3==0 && ntri+ni/3<=300_000) {"Не более 300 000 треугольников"}
                ntri+=ni/3;budget()
                fun index(i:Int):Int {
                    val b=idx?.first ?: return i
                    val o=i*idx.third
                    return when(ia!!.getInt("componentType")){5121->b.get(o).toInt() and 255;5123->b.getShort(o).toInt() and 65535;else->b.getInt(o)}
                }
                val (mat,texCoord)=material(p)
                val attrs=p.getJSONObject("attributes")
                val uvId=attrs.optInt("TEXCOORD_"+texCoord,-1)
                require(mat.texture==null||uvId>=0) {"Нет координат текстуры"}
                val uv=if(uvId>=0)accessor(uvId,"VEC2",setOf(5126,5121,5123)).also{require(it.second==count)} else null
                val colId=attrs.optInt("COLOR_0",-1)
                val colorSize=if(colId>=0&&access.getJSONObject(colId).getString("type")=="VEC3")3 else 4
                val vc=if(colId>=0)accessor(colId,"VEC"+colorSize,setOf(5126,5121,5123)).also{require(it.second==count)} else null
                val normId=attrs.optInt("NORMAL",-1)
                val norms=if(normId>=0)accessor(normId,"VEC3",setOf(5126)).also{require(it.second==count)} else null
                val inverse=FloatArray(16)
                val normalMatrix=if(norms!=null&&Matrix.invertM(inverse,0,matrix,0))FloatArray(16).also{Matrix.transposeM(it,0,inverse,0)} else null
                val out=FloatArray(ni*Mesh.STRIDE)
                val partMin=FloatArray(3){Float.POSITIVE_INFINITY};val partMax=FloatArray(3){Float.NEGATIVE_INFINITY}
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
                            partMin[c]=min(partMin[c],value);partMax[c]=max(partMax[c],value)
                        }
                    }
                    val ax=points[1][0]-points[0][0]; val ay=points[1][1]-points[0][1]; val az=points[1][2]-points[0][2]
                    val bx=points[2][0]-points[0][0]; val by=points[2][1]-points[0][1]; val bz=points[2][2]-points[0][2]
                    val nx=ay*bz-az*by;val ny=az*bx-ax*bz;val nz=ax*by-ay*bx
                    val len=sqrt(nx*nx+ny*ny+nz*nz).coerceAtLeast(1e-12f)
                    for(v in 0..2) {
                        val o=(i+v)*Mesh.STRIDE;val id=index(i+v)
                        for(c in 0..2)out[o+c]=points[v][c]
                        out[o+3]=nx/len;out[o+4]=ny/len;out[o+5]=nz/len
                        if(norms!=null&&normalMatrix!=null){
                            for(c in 0..2)src[c]=norms.first.getFloat(id*norms.third+c*4).also{require(it.isFinite())}
                            src[3]=0f;Matrix.multiplyMV(points[v],0,normalMatrix,0,src,0)
                            val length=sqrt(points[v][0]*points[v][0]+points[v][1]*points[v][1]+points[v][2]*points[v][2])
                            if(length>1e-8f&&length.isFinite())for(c in 0..2)out[o+3+c]=points[v][c]/length
                        }
                        if(uv!=null)for(c in 0..1)out[o+6+c]=components(uvId,uv.first,id*uv.third+c*width(uvId))
                        for(c in 0..3)out[o+8+c]=if(vc!=null&&c<colorSize)
                            components(colId,vc.first,id*vc.third+c*width(colId)).also{require(it in 0f..1f)} else 1f
                    }
                }
                val det=matrix[0]*(matrix[5]*matrix[10]-matrix[9]*matrix[6])-matrix[4]*(matrix[1]*matrix[10]-matrix[9]*matrix[2])+matrix[8]*(matrix[1]*matrix[6]-matrix[5]*matrix[2])
                parts.add(ModelPart(ntri*3-ni,ni,mat,FloatArray(3){(partMin[it]+partMax[it])/2},det<0f))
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
        require(scale.isFinite()&&center.all{it.isFinite()}){"Некорректные размеры модели"}
        val merged=FloatArray(ntri*3*Mesh.STRIDE); var offset=0
        for(aData in output) { for(i in aData.indices step Mesh.STRIDE)for(c in 0..2)aData[i+c]=(aData[i+c]-center[c])/scale*2
            aData.copyInto(merged,offset);offset+=aData.size }
        for(part in parts)for(c in 0..2)part.center[c]=(part.center[c]-center[c])/scale*2
        return Mesh(merged,ntri,parts,textures,limitations.toList())
        } catch(e:Throwable){images.values.forEach{it.recycle()};throw e}
    }
}
