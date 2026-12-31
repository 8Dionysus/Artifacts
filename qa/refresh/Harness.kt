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
        // glTF geometry and image dependencies remain part of package hash without pretending native texture support.
        val gltf=assets.open("refresh-fixtures/ScenePackage/Wedge.gltf").use{JSONObject(it.readBytes().toString(Charsets.UTF_8))}
        gltf.put("images",org.json.JSONArray().put(JSONObject().put("uri","texture.png")))
        val bin=assets.open("refresh-fixtures/ScenePackage/mesh.bin").use{it.readBytes()}
        val model=MemorySource("QA glTF",mapOf("Wedge.gltf" to gltf.toString().toByteArray(),"mesh.bin" to bin,"texture.png" to png(Color.RED)))
        val mid=lib.ingest(model,null,false,true).id
        fun m()=lib.list().single{it.id==mid}
        val old=m()
        model.edit("texture.png",png(Color.BLUE));check(lib.ingest(model,m(),false,false).changed)
        check(m().sha256==old.sha256&&m().packageHash!=old.packageHash&&m().version==null)
        val stable=m().packageHash
        model.bytes.remove("mesh.bin")
        check(runCatching{lib.ingest(model,m(),false,true)}.isFailure&&m().packageHash==stable)
        Log.i("ArtifactRefreshQA","PASS glTF texture dependency changes package hash; missing binary buffer rejected")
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
