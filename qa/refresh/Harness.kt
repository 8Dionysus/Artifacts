package work.maister.artifacts

import android.net.Uri
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File
import org.json.JSONObject
import java.util.UUID

private class MemorySource(override val label:String, initial:Map<String,ByteArray>,tree:Boolean=true):ArtifactSource{
    val bytes=initial.toMutableMap()
    val time=initial.keys.associateWith{100L}.toMutableMap()
    val reads=mutableMapOf<String,Int>()
    override val binding=Binding("content://qa/"+label,tree,false,false)
    var denied=false
    var breakOn:String?=null
    fun edit(path:String,b:ByteArray,changeStamp:Boolean=true){bytes[path]=b;if(changeStamp)time[path]=(time[path]?:100)+1}
    override suspend fun files():List<SourceFile>{
        check(!denied){"provider denied"}
        return bytes.entries.sortedBy{it.key}.map{SourceFile(it.key,it.key,it.value.size.toLong(),time[it.key],Uri.parse("content://qa/"+it.key))}
    }
    override fun open(file:SourceFile):InputStream{
        reads[file.path]=(reads[file.path]?:0)+1
        if(file.path==breakOn)throw CancellationException("injected interruption")
        return ByteArrayInputStream(bytes.getValue(file.path))
    }
}
private fun png(c:Int):ByteArray=ByteArrayOutputStream().use{out->Bitmap.createBitmap(12,12,Bitmap.Config.ARGB_8888).apply{eraseColor(c);compress(Bitmap.CompressFormat.PNG,100,out);recycle()};out.toByteArray()}
class RefreshHarness:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);setContent{Look{
        var status by remember{mutableStateOf("RUNNING")}
        LaunchedEffect(Unit){
            status=withContext(Dispatchers.IO){runCatching{runTests(); "QA PASS"}.getOrElse{Log.e("ArtifactRefreshQA","FAIL",it);"QA FAIL: "+it.message}}
        }
        Text(status)
    }}}
    private suspend fun runTests(){
        val lib=Library(applicationContext)
        fun html(id:String="qa-html-refresh")="""<!doctype html><head><meta name="abyss:artifact_id" content="$id"><meta name="abyss:version" content="7"><link rel="stylesheet" href="style.css"></head><body><script src="app.js"></script><p>safe</p></body>""".toByteArray()
        val src=MemorySource("QA HTML",mapOf("index.html" to html(),"style.css" to "p{color:red}".toByteArray(),"app.js" to "let x=1;".toByteArray()))
        val r=lib.ingest(src,null,false,true);val id=r.id
        fun get()=lib.list().single{it.id==id}
        val a=get();check(a.version=="7"&&a.historyCount==0)
        src.reads.clear();val unchanged=lib.ingest(src,a,false,false)
        check(!unchanged.changed&&src.reads.isEmpty()&&get().entry==a.entry)
        src.edit("app.js","let x=2;".toByteArray());src.reads.clear()
        val changed=lib.ingest(src,get(),false,false);val b=get()
        check(changed.changed&&b.sha256==a.sha256&&b.packageHash!=a.packageHash&&b.version=="7"&&b.historyCount==1)
        check(src.reads.keys==setOf("app.js")&&File(a.root,"app.js").readText()=="let x=1;"&&File(b.root,"app.js").readText()=="let x=2;")
        src.edit("app.js","let x=3;".toByteArray(),false)
        check(lib.ingest(src,get(),false,true).changed)
        val c=get();check(c.historyCount==2&&c.version=="7")
        val good=c.packageHash
        src.bytes.remove("style.css")
        check(runCatching{lib.ingest(src,get(),false,true)}.isFailure&&get().packageHash==good)
        src.edit("style.css","p{color:red}".toByteArray())
        src.denied=true
        check(runCatching{lib.ingest(src,get(),false,true)}.isFailure&&get().packageHash==good)
        src.denied=false;src.edit("app.js","let x=4;".toByteArray());src.breakOn="app.js"
        check(runCatching{lib.ingest(src,get(),false,true)}.isFailure&&get().packageHash==good)
        src.breakOn=null;src.edit("index.html",html("different-artifact"))
        check(runCatching{lib.ingest(src,get(),true,true)}.isFailure&&get().packageHash==good)
        val orphan=File(c.directory,"rev-"+UUID.randomUUID()).apply{mkdir();File(this,"temp").writeText("uncommitted")}
        lib.recover();check(!orphan.exists()&&get().packageHash==good&&a.entry.isFile)
        lib.restore(id);check(get().packageHash==b.packageHash&&get().version=="7"&&get().historyCount==2)
        Log.i("ArtifactRefreshQA","PASS unchanged zero file reads, dependency-only hash, equal-stat manual SHA, missing/denied/interrupted/conflicting source retained, orphan recovery, restore/no fake version")
        // Native base-color texture actually changes pixels on dependency refresh; old immutable revision remains.
        fun fixture(path:String)=assets.open("refresh-fixtures/"+path).use{it.readBytes()}
        val gltf=fixture("TexturedPackage/Textured.gltf")
        val bin=fixture("TexturedPackage/geometry.bin")
        val model=MemorySource("QA glTF",mapOf("Textured.gltf" to gltf,"geometry.bin" to bin,"texture.png" to png(Color.RED)))
        val mid=lib.ingest(model,null,false,true).id
        fun m()=lib.list().single{it.id==mid}
        fun parse(a:Artifact)=Gltf.load(a){path->lib.openSource(a,path)}
        val old=m()
        val mesh=parse(old)
        check(mesh.triangles==2&&mesh.parts.single().material.texture==0&&mesh.textures.size==1)
        check(mesh.textures[0].bitmap.getPixel(0,0)==Color.RED&&mesh.parts.single().material.roughness==1f)
        check(mesh.vertexData[6]==0f&&mesh.vertexData[7]==1f&&mesh.vertexData[5]==1f)
        mesh.close()
        model.edit("texture.png",png(Color.BLUE));check(lib.ingest(model,m(),false,false).changed)
        check(m().sha256==old.sha256&&m().packageHash!=old.packageHash&&m().version==null)
        parse(m()).also{check(it.textures[0].bitmap.getPixel(0,0)==Color.BLUE);it.close()}
        parse(old).also{check(it.textures[0].bitmap.getPixel(0,0)==Color.RED);it.close()}
        val stable=m().packageHash
        model.edit("texture.png",byteArrayOf(1,2,3))
        check(runCatching{lib.ingest(model,m(),false,true)}.isFailure&&m().packageHash==stable)
        model.edit("texture.png",png(Color.BLUE));model.bytes.remove("geometry.bin")
        check(runCatching{lib.ingest(model,m(),false,true)}.isFailure&&m().packageHash==stable)
        for(name in listOf("TexturedData.gltf","Textured.glb")){
            val gid=lib.ingest(MemorySource(name,mapOf(name to fixture(name)),false),null,false,true).id
            parse(lib.list().single{it.id==gid}).also{g->
                check(g.triangles==2&&g.textures[0].bitmap.width==32&&Color.red(g.textures[0].bitmap.getPixel(0,0))>200&&
                    Color.blue(g.textures[0].bitmap.getPixel(31,0))>200)
                g.close()
            }
        }
        Log.i("ArtifactRefreshQA","PASS external/data URI/GLB bufferView textures, native UV/normal, texture-only revision + old pixels, invalid image/buffer rollback")
        // Typed normalized attributes, alternate UV set, non-uniform transform and alpha properties.
        val variant=JSONObject(gltf.toString(Charsets.UTF_8))
        val extra=byteArrayOf(0,-1,-1,-1,-1,0,0,0, -1,0,0,-1, 0,-1,0,-1, 0,0,-1,-1, -1,-1,-1,-128)
        val geometry=bin+extra
        variant.getJSONArray("buffers").getJSONObject(0).put("byteLength",geometry.size)
        val views=variant.getJSONArray("bufferViews")
        views.put(JSONObject().put("buffer",0).put("byteOffset",bin.size).put("byteLength",8))
        views.put(JSONObject().put("buffer",0).put("byteOffset",bin.size+8).put("byteLength",16))
        val attrs=variant.getJSONArray("accessors")
        attrs.put(JSONObject().put("bufferView",4).put("componentType",5121).put("count",4).put("type","VEC2").put("normalized",true))
        attrs.put(JSONObject().put("bufferView",5).put("componentType",5121).put("count",4).put("type","VEC4").put("normalized",true))
        variant.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives").getJSONObject(0).getJSONObject("attributes")
            .put("TEXCOORD_1",4).put("COLOR_0",5)
        val mat=variant.getJSONArray("materials").getJSONObject(0)
        mat.getJSONObject("pbrMetallicRoughness").getJSONObject("baseColorTexture").put("texCoord",1)
        mat.put("alphaMode","MASK").put("alphaCutoff",.25)
        variant.getJSONArray("nodes").getJSONObject(0).put("scale",org.json.JSONArray().put(-2).put(1).put(3))
        val vid=lib.ingest(MemorySource("Variant",mapOf("Variant.gltf" to variant.toString().toByteArray(),"geometry.bin" to geometry,"texture.png" to png(Color.WHITE))),null,false,true).id
        parse(lib.list().single{it.id==vid}).also{g->
            check(g.parts.single().mirrored&&g.parts.single().material.alphaMode=="MASK"&&g.parts.single().material.alphaCutoff==.25f)
            check(g.vertexData[6]==0f&&g.vertexData[7]==1f&&g.vertexData[5]==1f&&g.vertexData[8]==1f&&g.vertexData[9]==0f&&g.vertexData[11]==1f)
            g.close()
        }
        Log.i("ArtifactRefreshQA","PASS normalized alternate UV + COLOR_0, mirrored normal, alpha cutoff")
        val glb=assets.open("refresh-fixtures/Wedge.glb").use{it.readBytes()}
        val standalone=MemorySource("QA GLB",mapOf("Wedge.glb" to glb),false)
        val gid=lib.ingest(standalone,null,false,true).id
        check(!lib.ingest(standalone,lib.list().single{it.id==gid},false,true).changed)
        Log.i("ArtifactRefreshQA","PASS standalone GLB unchanged")
        // Stream 87 MiB HTML with bounded static discovery; do not allocate the artifact in RAM.
        val big=87L*1024*1024
        val prefix="<!doctype html><head></head><body>large".toByteArray()
        val bigSrc=object:ArtifactSource{
            override val label="Large HTML"
            override val binding=Binding("content://qa/large",false,false,false)
            override suspend fun files()=listOf(SourceFile("Large.html","big",big,100,Uri.parse("content://qa/large")))
            override fun open(file:SourceFile)=object:InputStream(){
                var pos=0L
                override fun read():Int=if(pos>=big)-1 else (if(pos<prefix.size)prefix[pos.toInt()].toInt() else 32).also{pos++}
                override fun read(b:ByteArray,off:Int,len:Int):Int{
                    if(pos>=big)return -1
                    val n=minOf(len.toLong(),big-pos).toInt();java.util.Arrays.fill(b,off,off+n,32.toByte())
                    val p=minOf(n,(prefix.size-pos).coerceAtLeast(0).toInt());if(p>0)prefix.copyInto(b,off,pos.toInt(),pos.toInt()+p)
                    pos+=n;return n
                }
            }
        }
        val large=lib.ingest(bigSrc,null,false,true).id
        check(lib.list().single{it.id==large}.size==big)
        Log.i("ArtifactRefreshQA","PASS 87 MiB HTML streamed")
        // This harness runs only on a fresh isolated emulator; remove synthetic records for real SAF UI tests.
        for(a in lib.list())lib.remove(a)
    }
}
