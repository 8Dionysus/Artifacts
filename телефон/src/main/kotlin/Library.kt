package work.maister.artifacts

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class Artifact(val directory: File, val entry: File, val imported: Long, val label: String,
    val sha256:String="", val artifactId:String?=null, val version:String?=null, val preview:String?=null, val icon:String?=null, val declaredKind:String?=null,
    val packageHash:String=sha256,val previewHash:String="",val binding:Binding?=null,val historyCount:Int=0,
    val checked:Long=0,val sourceError:String?=null,val warnings:List<String> = emptyList(),val checkMode:String?=null) {
    val id get()=directory.name
    val html get()=entry.extension.lowercase() in setOf("html","htm")
    val kind get()=if(html)"HTML" else "3D"
    val size get()=entry.length()
    val root get()=entry.parentFile!!
}
internal data class RefreshResult(val id:String,val label:String,val changed:Boolean,val message:String,val failed:Boolean=false)
internal class Library(private val ctx: Context) {
    private val base = File(ctx.filesDir,"artifacts").apply { mkdirs() }
    private val extensions = setOf("html","htm","glb","gltf")
    private val gate=Mutex()
    private fun record(dir:File)=JSONObject(AtomicFile(File(dir,"record.json")).readFully().toString(Charsets.UTF_8))
    private fun commit(dir:File,j:JSONObject){
        val atomic=AtomicFile(File(dir,"record.json"));val out=atomic.startWrite()
        try{out.write(j.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
        catch(t:Throwable){atomic.failWrite(out);throw t}
    }
    private fun JSONArray?.strings()=if(this==null)emptyList() else (0 until length()).map{getString(it)}
    private fun artifact(dir:File,j:JSONObject):Artifact{
        val snapshot=j.optString("snapshot","content");require(snapshot=="content"||snapshot.matches(Regex("rev-[a-f0-9-]{36}")))
        val e=safeFile(File(dir,snapshot),j.getString("entry"));require(e.isFile)
        return Artifact(dir,e,j.getLong("imported"),j.getString("label"),j.optString("sha256"),j.optional("artifact_id"),j.optional("version"),j.optional("preview"),j.optional("icon"),j.optional("kind"),
            j.optString("package_hash",j.optString("sha256")),j.optString("preview_hash"),Binding.from(j.optJSONObject("source")),j.optJSONArray("history").strings().size,
            j.optLong("checked"),j.optional("source_error"),j.optJSONArray("warnings").strings(),j.optional("check_mode"))
    }
    suspend fun recover()=gate.withLock{
        for(dir in base.listFiles().orEmpty().filter{it.isDirectory}){
            currentCoroutineContext().ensureActive()
            val j=runCatching{record(dir)}.getOrNull()
            if(j==null){
                // No atomic record ever committed: only generated orphan directories from interrupted imports.
                if(dir.name.matches(Regex("[a-f0-9-]{36}"))&&dir.listFiles().orEmpty().all{it.isDirectory&&it.name.startsWith("rev-")})dir.deleteRecursively()
                continue
            }
            val keep=mutableSetOf(j.optString("snapshot","content"))
            val ids=j.optJSONArray("history").strings()
            val valid=runCatching{
                for(id in ids){require(id.matches(Regex("[a-f0-9-]{36}")));keep+=JSONObject(File(dir,"history/$id.json").readText()).optString("snapshot","content")}
            }.isSuccess
            if(!valid)continue
            dir.listFiles().orEmpty().filter{it.isDirectory&&it.name.startsWith("rev-")&&it.name !in keep}.forEach{it.deleteRecursively()}
            File(dir,"history").listFiles().orEmpty().filter{it.isFile&&it.name.endsWith(".json")&&it.nameWithoutExtension !in ids}.forEach{it.delete()}
        }
    }
    fun list(): List<Artifact> = base.listFiles().orEmpty().filter{it.isDirectory}.mapNotNull{d->runCatching{artifact(d,record(d))}.getOrNull()}.sortedByDescending{it.imported}
    private fun files(j:JSONObject):Map<String,Fingerprint>{
        val f=j.optJSONObject("files")?:return emptyMap()
        return f.keys().asSequence().associateWith{Fingerprint.from(f.getJSONObject(it))}
    }
    private fun explicit(id:String?)=id?.takeUnless{it.startsWith("sha256:",true)}
    private fun identity(a:Artifact?,candidate:String?,dir:File){
        val oldId=explicit(a?.artifactId);val newId=explicit(candidate)
        if(oldId!=null)require(oldId==newId){"ID артефакта изменился или отсутствует; импортируйте как отдельный артефакт"}
        if(newId!=null)require(list().none{it.directory!=dir&&explicit(it.artifactId)==newId}){"Артефакт с этим ID уже в галерее; привяжите его источник"}
    }
    private fun digestIndex(f:Map<String,Fingerprint>):String{
        val d=MessageDigest.getInstance("SHA-256")
        for((path,fp) in f.toSortedMap()){d.update(path.toByteArray(Charsets.UTF_8));d.update(0.toByte());d.update(fp.sha.toByteArray(Charsets.US_ASCII));d.update(0.toByte())}
        return d.digest().joinToString(""){"%02x".format(it)}
    }
    private fun entry(paths:Set<String>,old:Artifact?,rebind:Boolean):String{
        val mains=paths.filter{'/' !in it&&it.substringAfterLast('.',"").lowercase() in extensions}
        val chosen=if(old!=null&&!rebind)old.entry.name.takeIf{it in mains}
            else (old?.entry?.name?.takeIf{it in mains}?:mains.firstOrNull{it.equals("index.html",true)}?:mains.singleOrNull())
        require(chosen!=null){"Главный файл отсутствует или неоднозначен; выберите папку с index.html или одним HTML/GLB/glTF"}
        if(old!=null)require((chosen.substringAfterLast('.').lowercase() in setOf("html","htm"))==old.html){"Тип артефакта изменился; импортируйте отдельно"}
        return chosen
    }
    private fun saveHistory(dir:File,old:JSONObject):String{
        val id=UUID.randomUUID().toString();val folder=File(dir,"history").apply{mkdirs()}
        val copy=JSONObject(old.toString()).apply{remove("history")}
        val target=File(folder,id+".json")
        target.outputStream().use{it.write(copy.toString().toByteArray(Charsets.UTF_8));it.fd.sync()}
        return id
    }
    private fun recordFiles(j:JSONObject,staged:Staged){
        val index=JSONObject();staged.fingerprints.forEach{(p,f)->index.put(p,f.json())}
        j.put("files",index);j.put("package_hash",digestIndex(staged.fingerprints))
    }
    /** Legacy copies stay readable; they must be explicitly rebound because v0.1 never retained a source grant. */
    suspend fun import(uri:Uri,tree:Boolean,auto:Boolean=false):RefreshResult=gate.withLock{
        ingest(SafSource(ctx,uri,tree,persist=true,auto=auto),null,false,true)
    }
    suspend fun importFound(found:FoundArtifact):RefreshResult=gate.withLock {
        val existing=list().firstOrNull{it.binding?.uri==found.uri.toString()}
        if(existing!=null)return@withLock RefreshResult(existing.id,existing.label,false,"Копия уже сохранена")
        val source:ArtifactSource=if(found.uri.scheme=="file"){
            val file=File(requireNotNull(found.uri.path))
            SharedArtifacts.selected(file)
            SharedFileSource(file,auto=true)
        }else SafSource(ctx,found.uri,tree=false,persist=true,auto=true)
        ingest(source,null,false,true)
    }
    suspend fun rebind(id:String,uri:Uri,tree:Boolean,auto:Boolean):RefreshResult=gate.withLock{
        val dir=File(base,id);val old=record(dir);ingest(SafSource(ctx,uri,tree,persist=true,auto=auto),artifact(dir,old),true,true)
    }
    suspend fun refresh(id:String,verify:Boolean=true):RefreshResult=gate.withLock{
        val dir=File(base,id);val j=record(dir);val a=artifact(dir,j);val b=a.binding
        try{
            require(b!=null&&b.persisted){"Нет сохранённого разрешения. Привяжите источник заново."}
            val sourceUri=Uri.parse(b.uri)
            val src:ArtifactSource=if(sourceUri.scheme=="file")SharedFileSource(File(requireNotNull(sourceUri.path)),b.auto) else SafSource(ctx,sourceUri,b.tree,persist=false,auto=b.auto)
            require(src.binding?.persisted==true){"Доступ к источнику утрачен. Привяжите его заново."}
            ingest(src,a,false,verify)
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            val msg=e.message?:"Источник недоступен"
            j.put("checked",System.currentTimeMillis());j.put("source_error",msg.take(400));j.put("check_mode","unavailable");commit(dir,j)
            RefreshResult(id,a.label,false,msg,true)
        }
    }
    suspend fun setAuto(id:String,enabled:Boolean)=gate.withLock{
        val d=File(base,id);val j=record(d);val b=Binding.from(j.optJSONObject("source"))?:error("Сначала привяжите источник")
        require(!enabled||b.persisted){"Источник не предоставил постоянное разрешение"}
        j.put("source",b.copy(auto=enabled).json());commit(d,j)
    }
    suspend fun restore(id:String):RefreshResult=gate.withLock{
        val dir=File(base,id);val current=record(dir);val h=current.optJSONArray("history").strings()
        val last=h.lastOrNull()?:error("Нет предыдущей копии")
        require(last.matches(Regex("[a-f0-9-]{36}")))
        val old=JSONObject(File(dir,"history/$last.json").readText())
        val restored=artifact(dir,old)
        val currentId=saveHistory(dir,current)
        old.put("history",JSONArray(h.dropLast(1)+currentId))
        val binding=Binding.from(current.optJSONObject("source"))
        if(binding!=null)old.put("source",binding.copy(auto=false).json()) else old.remove("source")
        old.put("checked",0);old.remove("source_error");old.remove("check_mode")
        commit(dir,old)
        RefreshResult(id,restored.label,true,"Предыдущая копия восстановлена; автообновление выключено")
    }
    internal suspend fun ingest(source:ArtifactSource,old:Artifact?,rebind:Boolean,verify:Boolean):RefreshResult {
        val dir=old?.directory?:File(base,UUID.randomUUID().toString()).apply{mkdirs()}
        val oldRecord=old?.let{record(dir)}
        val known=oldRecord?.let(::files).orEmpty()
        val prior=if(old!=null&&known.isEmpty())IncrementalStage.localIndex(old.root)else known
        if(!verify&&oldRecord!=null&&prior.isNotEmpty()){
            val docs=source.files()
            if(docs.size==prior.size&&docs.map{it.path}.distinct().size==docs.size&&docs.all{d->prior[d.path]?.matches(d)==true&&runCatching{safeFile(old!!.root,d.path).length()==prior[d.path]!!.bytes}.getOrDefault(false)}){
                oldRecord.put("checked",System.currentTimeMillis());oldRecord.remove("source_error");oldRecord.put("check_mode","fast")
                source.binding?.let{oldRecord.put("source",it.json())}
                commit(dir,oldRecord)
                return RefreshResult(dir.name,old!!.label,false,"Актуально по быстрым признакам")
            }
        }
        val revision="rev-"+UUID.randomUUID().toString()
        val stage=File(dir,revision).apply{check(mkdir())}
        var committed=false
        try{
            val staged=IncrementalStage.stage(source,old?.root,prior,stage,verify)
            val main=entry(staged.fingerprints.keys,old,rebind)
            val changed=old==null||staged.changed.isNotEmpty()||staged.removed.isNotEmpty()||digestIndex(prior)!=digestIndex(staged.fingerprints)
            val now=System.currentTimeMillis()
            if(!changed&&oldRecord!=null){
                recordFiles(oldRecord,staged)
                if(oldRecord.optString("preview_hash").isBlank())oldRecord.put("preview_hash",listOfNotNull(oldRecord.optional("preview"),oldRecord.optional("icon")).joinToString(":"){staged.fingerprints[it]?.sha.orEmpty()})
                source.binding?.let{oldRecord.put("source",it.json())}
                oldRecord.put("checked",now);oldRecord.remove("source_error");oldRecord.put("check_mode",if(verify)"sha" else "incremental");commit(dir,oldRecord)
                return RefreshResult(dir.name,old!!.label,false,if(verify)"Проверено содержимое · без изменений" else "Проверены быстрые признаки и сомнительные файлы")
            }
            val history=oldRecord?.optJSONArray("history").strings()
            require(history.size<12){"Сохранено 12 предыдущих копий. Освободите историю перед обновлением."}
            val f=safeFile(stage,main)
            val visual=ArtifactMetadata.read(stage,f)
            identity(old,visual["artifact_id"],dir)
            val j=JSONObject().put("entry",main).put("snapshot",revision)
                .put("label",if(old!=null)old.label else if(source.binding?.tree==true)source.label else f.nameWithoutExtension)
                .put("imported",old?.imported?:now).put("checked",now).put("sha256",staged.fingerprints.getValue(main).sha)
                .put("check_mode",if(verify||old==null)"sha" else "incremental")
            recordFiles(j,staged)
            for(k in listOf("artifact_id","version","icon","preview","kind"))visual[k]?.let{j.put(k,it)}
            val previewKey=listOfNotNull(visual["preview"],visual["icon"]).joinToString(":"){staged.fingerprints[it]?.sha.orEmpty()}
            j.put("preview_hash",previewKey)
            source.binding?.let{j.put("source",it.json())}
            val candidate=artifact(dir,j)
            val warnings=PackageValidation.validate(candidate,stage,staged.fingerprints.keys,strict=old!=null||source.binding?.tree==true)
            j.put("warnings",JSONArray(warnings))
            currentCoroutineContext().ensureActive()
            if(oldRecord!=null)j.put("history",JSONArray(history+saveHistory(dir,oldRecord)))else j.put("history",JSONArray())
            IncrementalStage.syncDirectories(stage)
            commit(dir,j);committed=true
            val msg=if(old==null)"Импортировано" else "Обновлено: "+staged.changed.size+" · удалено из новой копии: "+staged.removed.size
            return RefreshResult(dir.name,candidate.label,true,msg)
        }finally{
            if(!committed)stage.deleteRecursively()
            if(old==null&&!committed)dir.deleteRecursively()
        }
    }
    suspend fun clearHistory(id:String)=gate.withLock{
        val dir=File(base,id);val j=record(dir);val a=artifact(dir,j)
        j.put("history",JSONArray());commit(dir,j)
        File(dir,"history").deleteRecursively()
        dir.listFiles().orEmpty().filter{it.isDirectory&&it!=a.root&&(it.name=="content"||it.name.startsWith("rev-"))}.forEach{it.deleteRecursively()}
    }
    fun openSource(a: Artifact, relative: String): File? = runCatching{safeFile(a.root,relative).takeIf{it.isFile}}.getOrNull()
    fun provenance(a: Artifact): String {
        val d = MessageDigest.getInstance("SHA-256")
        a.entry.inputStream().use { input -> val buffer=ByteArray(65536); while(true) { val n=input.read(buffer); if(n<0)break; d.update(buffer,0,n) } }
        val sha = d.digest().joinToString("") { "%02x".format(it) }
        val sidecar = openSource(a,"provenance.json") ?: openSource(a,a.entry.name+".provenance.json")
        val fields = sidecar?.takeIf { it.length() <= 65536 }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
        val observation=fields?.optJSONObject("observation") ?: fields
        val creator=observation?.optJSONObject("creator")
        val claims=if(creator!=null) listOf("human","agent","provider","model","session_id","message_id").mapNotNull { k ->
            creator.optString(k).takeIf { it.isNotBlank() && it!="null" }?.let { "$k: "+it.take(500) }
        } else listOf("creator","model","session","task","version").mapNotNull { k ->
            observation?.optString(k)?.takeIf { it.isNotBlank() && it!="null" }?.let { "$k: "+it.take(500) }
        }
        val claimedHash=observation?.optString("content_hash")?.takeIf { it.startsWith("sha256:") }
        val hashState=when {
            claimedHash==null -> ""
            claimedHash.equals("sha256:$sha",true) -> "\nХеш главного файла совпадает"
            else -> "\nХеш отличается: запись не подтверждает главный файл"
        }
        val status=if(fields==null) "Происхождение не указано." else "Заявленные метаданные · подпись не проверена"+hashState+(if(claims.isEmpty())"" else "\n"+claims.joinToString("\n"))
        val visual=listOfNotNull(a.artifactId?.let{"ID артефакта: $it"},a.version?.let{"Версия: $it"},a.declaredKind?.let{"Вид: $it"}).joinToString("\n")
        return "SHA-256 (главный файл)\n$sha\n\n"+status+(if(visual.isEmpty())"" else "\n\n"+visual)
    }
    suspend fun remove(a: Artifact)=gate.withLock { a.directory.deleteRecursively() }
}

internal fun JSONObject.optional(key:String):String? = if(!has(key)||isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }
