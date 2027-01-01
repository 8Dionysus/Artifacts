package work.maister.artifacts

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract as DC
import android.provider.MediaStore
import android.util.AtomicFile
import android.system.Os
import android.system.OsConstants
import android.os.ParcelFileDescriptor
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal fun artifactName(name:String)=name.substringAfterLast('.', "").lowercase() in setOf("html","htm","gltf","glb")
private fun visiblePart(name:String)=name.isNotBlank()&&!name.startsWith(".")&&runCatching{safePart(name)==name}.getOrDefault(false)
private fun publicParts(path:String)=path.trim('/').split('/').filter{it.isNotEmpty()}.let{p->
    p.all(::visiblePart)&&p.none{it.equals("Android",true)}
}
internal object SharedArtifacts {
    // No unrestricted root walk. Other locations can be explicitly linked through SAF.
    val roots=listOf("Download","Documents","Artifacts","Telegram","Bluetooth","Pictures","DCIM","Movies")
    private fun storage()=Environment.getExternalStorageDirectory().canonicalFile
    fun canScan()=Environment.isExternalStorageManager()
    fun root()=storage()
    fun allowed(file:File):File?=runCatching {
        val base=storage();val f=file.canonicalFile
        val rel=f.relativeTo(base).invariantSeparatorsPath
        require(f.path.startsWith(base.path+"/")&&publicParts(rel)&&
            (rel.indexOf('/')<0||rel.substringBefore('/') in roots))
        f
    }.getOrNull()
    fun selected(file:File):File {
        require(canScan()){"Доступ к общим файлам отключён"}
        val f=requireNotNull(allowed(file)){"Файл вне каталогов поиска"}
        require(f.isFile&&artifactName(f.name)){"Артефакт больше не доступен"}
        return f
    }
}
internal data class FoundArtifact(val uri:Uri,val name:String,val location:String,val size:Long?,val modified:Long?,val key:String){
    val kind get()=if(name.substringAfterLast('.').lowercase() in setOf("html","htm"))"HTML" else "3D"
    fun json()=JSONObject().put("uri",uri.toString()).put("name",name).put("location",location)
        .put("size",size?:JSONObject.NULL).put("modified",modified?:JSONObject.NULL).put("key",key)
    companion object{
        fun from(j:JSONObject)=FoundArtifact(Uri.parse(j.getString("uri")),j.getString("name"),j.getString("location"),
            j.optLong("size",-1).takeIf{it>=0},j.optLong("modified",-1).takeIf{it>=0},j.getString("key"))
    }
}
internal data class CatalogResult(val items:List<FoundArtifact>,val limited:Boolean,val visited:Int,val unreadable:Int)
internal class ArtifactDiscovery(private val ctx:Context) {
    private val resolver=ctx.contentResolver
    private val cache=AtomicFile(File(ctx.cacheDir,"artifact-discovery.json"))
    private val localAuthorities=setOf("com.android.externalstorage.documents","com.android.providers.downloads.documents")
    private val maxVisited=20_000
    private val maxMatches=2_000
    private val maxDepth=12
    fun localTree(uri:Uri):Boolean=runCatching {
        uri.authority in localAuthorities&&DC.isTreeUri(uri)&&
            publicParts(DC.getTreeDocumentId(uri).substringAfter(':',""))
    }.getOrDefault(false)
    fun trees():List<Uri> = resolver.persistedUriPermissions.filter{it.isReadPermission&&localTree(it.uri)}
        .map{it.uri}.distinct().sortedBy{it.toString()}
    fun addTree(uri:Uri){
        require(localTree(uri)){"Выберите обычную локальную папку, не облако или Android"}
        resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
        require(uri in trees()){"Папка не предоставила постоянный доступ"}
    }
    fun keysFor(a:Artifact):Set<String>{
        val b=a.binding?:return emptySet()
        val uri=Uri.parse(b.uri)
        val key=runCatching{
            if(uri.scheme=="file"){
                val f=File(requireNotNull(uri.path)).canonicalFile
                if(SharedArtifacts.allowed(f)!=null)"file:primary:"+f.relativeTo(SharedArtifacts.root()).invariantSeparatorsPath else null
            }else if(uri.authority=="com.android.externalstorage.documents"){
                val id=if(b.tree)DC.getTreeDocumentId(uri).trimEnd('/')+"/"+a.entry.name else DC.getDocumentId(uri)
                if(':' in id)"file:"+id.substringBefore(':')+":"+id.substringAfter(':').trim('/') else null
            }else null
        }.getOrNull()
        return listOfNotNull(uri.toString(),key).toSet()
    }
    private fun signature()=(if(SharedArtifacts.canScan())"shared" else "scoped")+"\n"+trees().joinToString("\n")
    fun cached():CatalogResult?=runCatching {
        val data=JSONObject(cache.readFully().toString(Charsets.UTF_8))
        if(data.getString("scope")!=signature())return null
        val a=data.getJSONArray("items")
        require(a.length()<=maxMatches)
        CatalogResult((0 until a.length()).map{FoundArtifact.from(a.getJSONObject(it))},data.optBoolean("limited"),data.optInt("visited"),data.optInt("unreadable"))
    }.getOrNull()
    private fun save(scope:String,result:CatalogResult){
        if(scope!=signature())return
        val data=JSONObject().put("scope",scope).put("items",JSONArray(result.items.map{it.json()}))
            .put("limited",result.limited).put("visited",result.visited).put("unreadable",result.unreadable)
        val out=cache.startWrite()
        try{out.write(data.toString().toByteArray(Charsets.UTF_8));cache.finishWrite(out)}catch(e:Exception){cache.failWrite(out)}
    }
    suspend fun scan(onBatch:suspend (CatalogResult)->Unit):CatalogResult {
        val scope=signature();val found=LinkedHashMap<String,FoundArtifact>()
        var visited=0;var limited=false;var unreadable=0;var lastBatch=0
        val broad=SharedArtifacts.canScan()
        fun result()=CatalogResult(found.values.sortedWith(compareByDescending<FoundArtifact>{it.modified?:0}.thenBy{it.name}),limited,visited,unreadable)
        suspend fun tick():Boolean{
            currentCoroutineContext().ensureActive()
            if(visited>=maxVisited||found.size>=maxMatches){limited=true;return false}
            visited++;return true
        }
        suspend fun offer(a:FoundArtifact){
            if(found.size>=maxMatches){limited=true;return}
            // Prefer an actual path (stable refresh while broad grant lives), then SAF, then MediaStore.
            val existing=found[a.key]
            if(existing==null||a.uri.scheme=="file"||(!DC.isTreeUri(existing.uri)&&DC.isTreeUri(a.uri)))found[a.key]=a
            if(found.size==1&&lastBatch==0||found.size-lastBatch>=24){onBatch(result());lastBatch=found.size}
        }
        fun externalKey(relative:String,volume:String="primary")="file:"+volume+":"+relative.trim('/')
        fun localCandidate(f:File):FoundArtifact?{
            val real=SharedArtifacts.allowed(f)?:return null
            if(real!=f.absoluteFile||!real.isFile||!artifactName(real.name))return null
            val rel=real.relativeTo(SharedArtifacts.root()).invariantSeparatorsPath
            return FoundArtifact(Uri.fromFile(real),real.name,rel.substringBeforeLast('/',""),real.length(),real.lastModified(),externalKey(rel))
        }
        if(broad) {
            val storage=SharedArtifacts.root()
            val queue=ArrayDeque<Pair<File,Int>>()
            SharedArtifacts.roots.forEach{n->File(storage,n).takeIf{it.isDirectory}?.let{queue.add(it to 0)}}
            // Include loose top-level artifacts, but do not enumerate other directories.
            for(f in storage.listFiles().orEmpty()){
                if(!tick())break
                if(f.isFile&&visiblePart(f.name))localCandidate(f)?.let{offer(it)}
            }
            while(queue.isNotEmpty()&&visited<maxVisited&&found.size<maxMatches){
                val (dir,depth)=queue.removeFirst()
                if(depth>maxDepth){limited=true;continue}
                if(SharedArtifacts.allowed(dir)!=dir.absoluteFile)continue
                val items=dir.listFiles()
                if(items==null){unreadable++;continue}
                for(f in items){
                    if(!tick())break
                    if(!visiblePart(f.name)||f.name.equals("Android",true))continue
                    val real=SharedArtifacts.allowed(f)?:continue
                    if(real!=f.absoluteFile)continue // no links/aliases outside the chosen directory
                    if(real.isDirectory){if(depth<maxDepth)queue.add(real to depth+1) else limited=true}
                    else localCandidate(real)?.let{offer(it)}
                }
            }
            onBatch(result());lastBatch=found.size
        }
        // Previously persisted, local SAF trees are available immediately, even without all-files access.
        for(tree in trees()){
            if(visited>=maxVisited||found.size>=maxMatches){limited=true;break}
            val rootId=DC.getTreeDocumentId(tree)
            val stack=ArrayDeque<Triple<String,String,Int>>();stack.add(Triple(rootId,"",0))
            val seen=HashSet<String>()
            while(stack.isNotEmpty()){
                currentCoroutineContext().ensureActive()
                val (id,prefix,depth)=stack.removeFirst()
                if(!seen.add(id))continue
                if(depth>maxDepth){limited=true;continue}
                try{
                    val u=DC.buildChildDocumentsUriUsingTree(tree,id)
                    val cols=arrayOf(DC.Document.COLUMN_DOCUMENT_ID,DC.Document.COLUMN_DISPLAY_NAME,DC.Document.COLUMN_MIME_TYPE,DC.Document.COLUMN_SIZE,DC.Document.COLUMN_LAST_MODIFIED)
                    resolver.query(u,cols,null,null,null)?.use{c->
                        val ci=c.getColumnIndexOrThrow(DC.Document.COLUMN_DOCUMENT_ID)
                        val cn=c.getColumnIndexOrThrow(DC.Document.COLUMN_DISPLAY_NAME)
                        val cm=c.getColumnIndexOrThrow(DC.Document.COLUMN_MIME_TYPE)
                        fun num(col:String)=c.getColumnIndex(col).takeIf{i->i>=0&&!c.isNull(i)}?.let{c.getLong(it).takeIf{v->v>=0}}
                        while(c.moveToNext()){
                            if(!tick())break
                            val name=c.getString(cn)?:continue
                            if(!visiblePart(name)||name.equals("Android",true))continue
                            val child=c.getString(ci)?:continue
                            if(!publicParts(child.substringAfter(':',"")))continue
                            if(c.getString(cm)==DC.Document.MIME_TYPE_DIR){if(depth<maxDepth)stack.add(Triple(child,prefix+name+"/",depth+1))else limited=true;continue}
                            if(!artifactName(name))continue
                            val uri=DC.buildDocumentUriUsingTree(tree,child)
                            val key=if(tree.authority=="com.android.externalstorage.documents"&&':' in child)
                                externalKey(child.substringAfter(':'),child.substringBefore(':')) else uri.toString()
                            val label=if(tree.authority=="com.android.externalstorage.documents")child.substringAfter(':').substringBeforeLast('/',"")
                                else rootId.substringAfter(':')+"/"+prefix.trimEnd('/')
                            offer(FoundArtifact(uri,name,label,num(DC.Document.COLUMN_SIZE),num(DC.Document.COLUMN_LAST_MODIFIED),key))
                        }
                    }?:run{unreadable++}
                }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){unreadable++}
                if(visited>=maxVisited||found.size>=maxMatches){limited=true;break}
            }
        }
        // MediaStore can return only rows permitted by the platform. Never request a media permission
        // for HTML; on scoped Android most foreign Downloads entries are intentionally invisible here.
        if(visited<maxVisited&&found.size<maxMatches)try{
            val collection=MediaStore.Files.getContentUri("external")
            val cols=arrayOf(android.provider.BaseColumns._ID,MediaStore.MediaColumns.DISPLAY_NAME,MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.SIZE,MediaStore.MediaColumns.DATE_MODIFIED,MediaStore.MediaColumns.VOLUME_NAME)
            val where= listOf("%.html","%.htm","%.gltf","%.glb").joinToString(" OR "){"${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"}
            resolver.query(collection,cols,where,arrayOf("%.html","%.htm","%.gltf","%.glb"),MediaStore.MediaColumns.DATE_MODIFIED+" DESC")?.use{c->
                while(c.moveToNext()){
                    if(!tick())break
                    val name=c.getString(1)?:continue;val path=c.getString(2)?.trim('/')?:continue
                    if(!visiblePart(name)||!artifactName(name)||!publicParts(path))continue
                    val volume=c.getString(5)?:continue
                    val rel=if(path.isEmpty())name else "$path/$name"
                    // If broad is enabled, only show supported local paths from the same bounded scan.
                    if(broad&&volume=="external_primary"&&SharedArtifacts.allowed(File(SharedArtifacts.root(),rel))==null)continue
                    val key=externalKey(rel,if(volume=="external_primary")"primary" else volume)
                    offer(FoundArtifact(ContentUris.withAppendedId(MediaStore.Files.getContentUri(volume),c.getLong(0)),name,path,
                        if(c.isNull(3))null else c.getLong(3),if(c.isNull(4))null else c.getLong(4)*1000,key))
                }
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){unreadable++}
        val final=result();runCatching{save(scope,final)};onBatch(final);return final
    }
}

/** Stage the selected file and only its exact canonical portable sidecar names, not a sibling scan. */
internal class SharedFileSource(private val path:File,private val auto:Boolean=false):ArtifactSource {
    private fun file()=SharedArtifacts.selected(path)
    private fun passports(subject:File):List<File> = passportNames(subject.name).mapNotNull{name->
        val expected=File(subject.parentFile,name)
        val real=SharedArtifacts.allowed(expected)
        if(real!=null&&real==expected.absoluteFile&&real.parentFile==subject.parentFile&&real.isFile&&real.length() in 1..PASSPORT_FILE_LIMIT)real else null
    }
    override val label get()=file().name
    override val binding get()=Binding(Uri.fromFile(path).toString(),false,auto,SharedArtifacts.canScan(),true)
    override suspend fun files():List<SourceFile>{
        val subject=file()
        return (listOf(subject)+passports(subject)).map{f->
            SourceFile(safePart(f.name),f.path,f.length(),f.lastModified(),Uri.fromFile(f))
        }
    }
    override fun open(file:SourceFile):InputStream {
        val subject=this.file()
        val isPassport=file.path in passportNames(subject.name)
        val target=if(file.path==subject.name)subject else passports(subject).firstOrNull{it.name==file.path}
            ?:error("Паспорт вне выбранного источника")
        require(file.uri==Uri.fromFile(target)&&file.key==target.path){"Источник изменился"}
        // Prevent following a substituted symbolic link or special file at the final path.
        val fd=Os.open(target.path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK,0)
        val owned=try{
            val stat=Os.fstat(fd);require(OsConstants.S_ISREG(stat.st_mode)){"Источник не обычный файл"}
            if(isPassport)require(stat.st_size in 1..PASSPORT_FILE_LIMIT){"Паспорт больше 4 МиБ"}
            ParcelFileDescriptor.dup(fd)
        }finally{Os.close(fd)}
        val input=ParcelFileDescriptor.AutoCloseInputStream(owned)
        return if(isPassport)boundedPassport(input)else input
    }
}
