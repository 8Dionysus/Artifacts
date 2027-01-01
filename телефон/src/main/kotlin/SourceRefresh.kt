package work.maister.artifacts

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as DC
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.FilterInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val PACKAGE_LIMIT=512L*1024*1024
internal const val FILE_LIMIT=2000
internal const val PASSPORT_FILE_LIMIT=4L*1024*1024
internal fun passportNames(subject:String)=listOf("$subject.passport.json","$subject.provenance.json")
internal fun boundedPassport(input:InputStream):InputStream=object:FilterInputStream(input){
    private var left=PASSPORT_FILE_LIMIT
    private fun eofOrFail():Int{
        if(super.read()!=-1)throw IOException("Паспорт больше 4 МиБ")
        return -1
    }
    override fun read():Int{
        if(left==0L)return eofOrFail()
        val n=super.read();if(n>=0)left--;return n
    }
    override fun read(b:ByteArray,off:Int,len:Int):Int{
        if(len==0)return 0
        if(left==0L)return eofOrFail()
        val n=super.read(b,off,minOf(left,len.toLong()).toInt());if(n>0)left-=n
        return n
    }
}

internal data class SourceFile(val path:String,val key:String,val size:Long?,val modified:Long?,val uri:Uri)
internal interface ArtifactSource {
    val label:String
    val binding:Binding?
    suspend fun files():List<SourceFile>
    fun open(file:SourceFile):InputStream
}
internal data class Binding(val uri:String,val tree:Boolean,val auto:Boolean=false,val persisted:Boolean=false,val companions:Boolean=false) {
    fun json()=JSONObject().put("uri",uri).put("tree",tree).put("auto",auto).put("persisted",persisted).put("companions",companions)
    companion object {
        fun from(j:JSONObject?)=j?.let { Binding(it.getString("uri"),it.optBoolean("tree"),it.optBoolean("auto"),it.optBoolean("persisted"),it.optBoolean("companions")) }
    }
}
internal data class Fingerprint(val key:String,val size:Long?,val modified:Long?,val sha:String,val bytes:Long) {
    fun matches(f:SourceFile)=key==f.key&&size!=null&&modified!=null&&modified>0&&size==f.size&&modified==f.modified
    fun json()=JSONObject().put("key",key).put("size",size?:JSONObject.NULL).put("modified",modified?:JSONObject.NULL).put("sha256",sha).put("bytes",bytes)
    companion object {
        fun from(j:JSONObject)=Fingerprint(j.getString("key"),if(j.isNull("size"))null else j.getLong("size"),
            if(j.isNull("modified"))null else j.getLong("modified"),j.getString("sha256"),j.getLong("bytes"))
    }
}
internal fun safePart(name:String):String {
    require(name.isNotBlank()&&name.length<=255&&name !in setOf(".","..")&&'/' !in name&&'\\' !in name&&'\u0000' !in name){"Недопустимое имя файла"}
    return name
}
internal fun safeFile(root:File,path:String):File {
    require(path.length<=4096&&path.isNotEmpty()&&!path.startsWith("/")&&path.split('/').all{safePart(it)==it}){"Некорректный путь"}
    val f=File(root,path).canonicalFile
    require(f.path.startsWith(root.canonicalPath+"/")){"Путь вне пакета"}
    return f
}
internal class SafSource(ctx:Context, private val uri:Uri, private val tree:Boolean, persist:Boolean,auto:Boolean=false,private val includePassports:Boolean=false):ArtifactSource {
    private val resolver=ctx.contentResolver
    private fun hasGrant()=resolver.persistedUriPermissions.any{grant->
        grant.isReadPermission&&(grant.uri==uri||runCatching{
            DC.isTreeUri(uri)&&DC.isTreeUri(grant.uri)&&uri.authority==grant.uri.authority&&DC.getTreeDocumentId(uri)==DC.getTreeDocumentId(grant.uri)
        }.getOrDefault(false))
    }
    private val held=if(persist&&!hasGrant()) {
        runCatching{resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)}
        hasGrant()
    } else hasGrant()
    override val binding=Binding(uri.toString(),tree,auto&&held,held,includePassports&&!tree)
    private fun inspect(u:Uri,path:String?, key:String):Pair<String,SourceFile>{
        // Providers may omit SIZE/LAST_MODIFIED: do not treat unknown metadata as unchanged.
        val columns=arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE,DC.Document.COLUMN_LAST_MODIFIED)
        val c=runCatching{resolver.query(u,columns,null,null,null)}.getOrNull()
            ?: resolver.query(u,arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE),null,null,null)
            ?: error("Источник недоступен")
        return c.use{
            require(it.moveToFirst()){ "Источник отсутствует" }
            fun long(k:String):Long?=it.getColumnIndex(k).takeIf{i->i>=0&&!it.isNull(i)}?.let{i->it.getLong(i).takeIf{n->n>=0}}
            val name=safePart(it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
            name to SourceFile(path?:name,key,long(OpenableColumns.SIZE),long(DC.Document.COLUMN_LAST_MODIFIED),u)
        }
    }
    override val label:String get()=if(tree)inspect(DC.buildDocumentUriUsingTree(uri,DC.getTreeDocumentId(uri)),null,DC.getTreeDocumentId(uri)).first else inspect(uri,null,uri.toString()).first
    override suspend fun files():List<SourceFile>{
        if(!tree){
            val main=inspect(uri,null,uri.toString()).second
            return listOf(main)+adjacentPassports(main)
        }
        val out=ArrayList<SourceFile>();var count=0
        val seen=HashSet<String>()
        suspend fun walk(id:String,prefix:String,depth:Int){
            currentCoroutineContext().ensureActive()
            require(depth<=20&&seen.add(id)){"Циклическая или слишком глубокая папка"}
            val u=DC.buildChildDocumentsUriUsingTree(uri,id)
            val cols=arrayOf(DC.Document.COLUMN_DOCUMENT_ID,DC.Document.COLUMN_DISPLAY_NAME,DC.Document.COLUMN_MIME_TYPE,DC.Document.COLUMN_SIZE,DC.Document.COLUMN_LAST_MODIFIED)
            resolver.query(u,cols,null,null,null)?.use{c->
                val idCol=c.getColumnIndexOrThrow(DC.Document.COLUMN_DOCUMENT_ID);val nameCol=c.getColumnIndexOrThrow(DC.Document.COLUMN_DISPLAY_NAME);val mimeCol=c.getColumnIndexOrThrow(DC.Document.COLUMN_MIME_TYPE)
                fun long(k:String):Long?=c.getColumnIndex(k).takeIf{i->i>=0&&!c.isNull(i)}?.let{i->c.getLong(i).takeIf{n->n>=0}}
                while(c.moveToNext()){
                    currentCoroutineContext().ensureActive()
                    require(++count<=FILE_LIMIT){"Не более 2000 объектов в пакете"}
                    val child=c.getString(idCol)
                    val path=prefix+safePart(c.getString(nameCol))
                    require(path.length<=4096){"Слишком длинный путь"}
                    if(c.getString(mimeCol)==DC.Document.MIME_TYPE_DIR)walk(child,path+"/",depth+1)
                    else out+=SourceFile(path,child,long(DC.Document.COLUMN_SIZE),long(DC.Document.COLUMN_LAST_MODIFIED),DC.buildDocumentUriUsingTree(uri,child))
                }
            }?:error("Папка недоступна")
        }
        walk(DC.getTreeDocumentId(uri),"",0)
        require(out.map{it.path}.distinct().size==out.size){"Повторяющиеся имена в пакете"}
        return out.sortedBy{it.path}
    }
    /** Only exact same-parent metadata when a local external-storage tree grant already covers it.
     * No derived guesses for opaque-provider IDs or ordinary single-document grants. */
    private fun passportUris(subject:String):List<Uri>{
        if(tree||!includePassports||!held||uri.authority!="com.android.externalstorage.documents"||!DC.isTreeUri(uri))return emptyList()
        return runCatching{
            val id=DC.getDocumentId(uri);val root=DC.getTreeDocumentId(uri)
            val parent=if('/' in id)id.substringBeforeLast('/') else id.substringBefore(':')+":"
            require(parent==root||if(root.endsWith(':'))parent.startsWith(root)else parent.startsWith(root+"/"))
            require(id.substringAfterLast('/').substringAfter(':')==subject)
            val stem=if(parent.endsWith(':'))parent else "$parent/"
            passportNames(subject).map{DC.buildDocumentUriUsingTree(uri,stem+it)}
        }.getOrDefault(emptyList())
    }
    private fun adjacentPassports(main:SourceFile):List<SourceFile> = passportUris(main.path).mapNotNull{candidate->
        runCatching{
            val cols=arrayOf(DC.Document.COLUMN_DISPLAY_NAME,DC.Document.COLUMN_SIZE,DC.Document.COLUMN_LAST_MODIFIED,DC.Document.COLUMN_MIME_TYPE)
            resolver.query(candidate,cols,null,null,null)?.use{c->
                if(!c.moveToFirst()||c.getString(3)==DC.Document.MIME_TYPE_DIR||c.isNull(1))return@use null
                val name=c.getString(0);val size=c.getLong(1)
                if(name !in passportNames(main.path)||size !in 1..PASSPORT_FILE_LIMIT)return@use null
                SourceFile(safePart(name),candidate.toString(),size,if(c.isNull(2))null else c.getLong(2),candidate)
            }
        }.getOrNull()
    }
    override fun open(file:SourceFile):InputStream {
        if(!tree&&file.uri!=uri){
            val main=inspect(uri,null,uri.toString()).second
            require(file.uri in passportUris(main.path)&&file.path in passportNames(main.path)){"Паспорт вне выбранного источника"}
            return boundedPassport(resolver.openInputStream(file.uri)?:error("Паспорт недоступен"))
        }
        return resolver.openInputStream(file.uri)?:error("Файл недоступен")
    }

}
internal data class Staged(val fingerprints:Map<String,Fingerprint>,val changed:Set<String>,val removed:Set<String>,val total:Long)
internal object IncrementalStage {
    internal suspend fun digest(input:InputStream,limit:Long,copy:File?=null):Pair<String,Long>{
        val d=MessageDigest.getInstance("SHA-256");var count=0L
        input.use{src->
            val out=copy?.outputStream()
            try {
                val buf=ByteArray(65536)
                while(true){
                    currentCoroutineContext().ensureActive()
                    val n=src.read(buf);if(n<0)break
                    if(n==0)continue
                    count+=n;require(count<=limit){"Пакет больше 512 МиБ"}
                    d.update(buf,0,n);out?.write(buf,0,n)
                }
                out?.fdSync()
            }finally{out?.close()}
        }
        return d.digest().joinToString(""){"%02x".format(it)} to count
    }
    private fun java.io.FileOutputStream.fdSync(){fd.sync()}
    private fun share(old:File,next:File){
        require(old.isFile){"Сохранённая копия недоступна"}
        next.parentFile?.mkdirs()
        try { Os.link(old.absolutePath,next.absolutePath) }
        catch(_:Exception){old.copyTo(next,overwrite=false);next.outputStreamAppendSync()}
    }
    private fun File.outputStreamAppendSync(){java.io.FileOutputStream(this,true).use{it.fd.sync()}}
    suspend fun localIndex(root:File):Map<String,Fingerprint>{
        val result=linkedMapOf<String,Fingerprint>();var total=0L;var count=0
        for(f in root.walkTopDown()){
            currentCoroutineContext().ensureActive();require(++count<=FILE_LIMIT+1)
            if(!f.isFile)continue
            val p=f.relativeTo(root).invariantSeparatorsPath
            val (sha,bytes)=digest(f.inputStream(),PACKAGE_LIMIT-total)
            total+=bytes;result[p]=Fingerprint("",null,null,sha,bytes)
        }
        return result
    }
    fun syncDirectories(root:File){
        // Stage data has already been fsynced; sync directory entries where supported.
        for(d in root.walkBottomUp().filter{it.isDirectory})runCatching{
            val fd=Os.open(d.absolutePath,OsConstants.O_RDONLY,0)
            try{Os.fsync(fd)}finally{Os.close(fd)}
        }
    }
    suspend fun stage(source:ArtifactSource,oldRoot:File?,prior:Map<String,Fingerprint>,dest:File,verify:Boolean):Staged{
        val docs=source.files().sortedBy{it.path}
        require(docs.isNotEmpty()&&docs.size<=FILE_LIMIT&&docs.map{it.path}.distinct().size==docs.size){"Пустой или слишком большой пакет"}
        val result=linkedMapOf<String,Fingerprint>();val changed=linkedSetOf<String>();var total=0L
        for(f in docs){
            currentCoroutineContext().ensureActive()
            val target=safeFile(dest,f.path);val before=prior[f.path]
            val priorFile=oldRoot?.let{safeFile(it,f.path)}?.takeIf{it.isFile}
            val remaining=PACKAGE_LIMIT-total
            require(f.size==null||f.size<=remaining){"Пакет больше 512 МиБ"}
            // Initial/new path copy streams once; existing paths hash first and only changed bytes are written.
            val initial=before==null||priorFile==null
            if(initial)target.parentFile?.mkdirs()
            val hashed=when{
                initial->digest(source.open(f),remaining,target)
                !verify&&before!!.matches(f)&&priorFile!!.length()==before.bytes -> before.sha to before.bytes
                else -> digest(source.open(f),remaining)
            }
            require(f.size==null||f.size==hashed.second){"Источник изменился во время чтения"}
            require(hashed.second<=remaining){"Пакет больше 512 МиБ"}
            total+=hashed.second
            if(initial)changed+=f.path
            else if(before?.sha==hashed.first&&priorFile!!.length()==hashed.second)share(priorFile,target)
            else {
                target.parentFile?.mkdirs()
                val written=digest(source.open(f),remaining,target)
                require(written==hashed){"Источник изменился во время копирования; повторите"}
                changed+=f.path
            }
            result[f.path]=Fingerprint(f.key,f.size,f.modified,hashed.first,hashed.second)
        }
        // Compare complete, bounded tree metadata again before commit; no mixed tree if provider reports edits.
        val final=source.files().sortedBy{it.path}
        require(final==docs){"Состав источника изменился во время обновления; повторите"}
        return Staged(result,changed,prior.keys-result.keys,total)
    }
}
