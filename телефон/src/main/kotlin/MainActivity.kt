package work.maister.artifacts

import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLConnection
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Look { Gallery() } }
    }
}

private fun humanSize(n:Long):String = when {
    n>=1024*1024 -> "%.1f МиБ".format(n/(1024.0*1024))
    n>=1024 -> "%.1f КиБ".format(n/1024.0)
    else -> "$n Б"
}

@Composable
private fun Gallery() {
    val ctx=LocalContext.current
    val lib=remember { Library(ctx.applicationContext) }
    val discovery=remember { ArtifactDiscovery(ctx.applicationContext) }
    var catalog by remember { mutableStateOf(CatalogResult(emptyList(),false,0,0)) }
    var scanning by remember { mutableStateOf(false) }
    var scanTick by remember { mutableIntStateOf(0) }
    var fullAccess by remember { mutableStateOf(SharedArtifacts.canScan()) }
    var treeCount by remember { mutableIntStateOf(0) }
    var showDiscovery by remember { mutableStateOf(false) }
    var allArtifacts by remember { mutableStateOf(emptyList<Artifact>()) }
    var savedKeys by remember { mutableStateOf(emptySet<String>()) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("Все") }
    var search by remember { mutableStateOf("") }
    var opened by remember { mutableStateOf<Artifact?>(null) }
    var details by remember { mutableStateOf<Artifact?>(null) }
    var showImport by remember { mutableStateOf(false) }
    var rebindTarget by remember { mutableStateOf<String?>(null) }
    var importAuto by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var resumeTick by remember { mutableIntStateOf(0) }
    val scope=rememberCoroutineScope()
    suspend fun refresh() {
        val (artifacts,keys)=withContext(Dispatchers.IO){val list=lib.list();list to list.flatMap(discovery::keysFor).toSet()}
        allArtifacts=artifacts;savedKeys=keys;loaded=true
    }
    LaunchedEffect(Unit){withContext(Dispatchers.IO){lib.recover()};refresh()}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_RESUME)resumeTick++}
        lifecycle.addObserver(observer);onDispose{lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(loaded,resumeTick){
        if(!loaded||busy)return@LaunchedEffect
        val now=System.currentTimeMillis()
        val pending=allArtifacts.filter{it.binding?.auto==true&&it.binding.persisted&&now-it.checked>=5_000}
            .sortedBy{it.checked}.take(5)
        if(pending.isEmpty())return@LaunchedEffect
        busy=true
        try{
            val results=withContext(Dispatchers.IO){pending.map{lib.refresh(it.id,verify=false)}}
            refresh()
            val changed=results.count{it.changed};val failed=results.count{it.failed}
            if(changed>0||failed>0)notice="Источники: обновлено $changed · недоступно $failed"
        }catch(e:CancellationException){throw e}
        catch(e:Exception){notice="Не удалось проверить источники"}
        finally{busy=false}
    }
    // Read cached metadata immediately, then rescan in IO when entering/resuming or after a grant.
    LaunchedEffect(loaded,resumeTick,scanTick){
        if(!loaded)return@LaunchedEffect
        fullAccess=SharedArtifacts.canScan()
        treeCount=withContext(Dispatchers.IO){discovery.trees().size}
        catalog=withContext(Dispatchers.IO){discovery.cached()}?:CatalogResult(emptyList(),false,0,0)
        scanning=true
        try{withContext(Dispatchers.IO){discovery.scan{batch->withContext(Dispatchers.Main.immediate){catalog=batch}}}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){notice="Автопоиск недоступен; можно выбрать папку вручную"}
        finally{scanning=false}
    }
    fun runOperation(openResult:Boolean=false,action:suspend()->RefreshResult?){
        if(busy)return
        busy=true
        scope.launch{
            try{
                val r=withContext(Dispatchers.IO){action()};refresh()
                if(r!=null){
                    notice=r.label+" · "+r.message
                    if(r.failed)error=r.message
                    else if(openResult)opened=allArtifacts.firstOrNull{it.id==r.id}
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.message?:"Операция не выполнена"}
            finally{busy=false}
        }
    }
    fun ingest(uri:Uri?,tree:Boolean) {
        val target=rebindTarget;val auto=importAuto;rebindTarget=null
        if(uri==null)return
        runOperation{if(target==null)lib.import(uri,tree,auto)else lib.rebind(target,uri,tree,auto)}
    }
    fun openImport(target:String?=null,auto:Boolean=false){
        rebindTarget=target;importAuto=auto;showImport=true
    }
    val chooseFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){ingest(it,false)}
    val chooseFolder=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){ingest(it,true)}
    val chooseDiscoveryFolder=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null)scope.launch{
            try{withContext(Dispatchers.IO){discovery.addTree(uri)};scanTick++}
            catch(e:Exception){error=e.message?:"Не удалось подключить папку"}
        }
    }
    fun askSharedAccess(){
        showDiscovery=false
        try{ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+ctx.packageName)))}
        catch(_:Exception){
            try{ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))}
            catch(_:Exception){error="Откройте настройки Android и разрешите Артефактам доступ ко всем файлам"}
        }
    }
    val discovered=remember(catalog.items,savedKeys){catalog.items.filter{it.key !in savedKeys&&it.uri.toString() !in savedKeys}}
    fun openFound(a:FoundArtifact){runOperation(openResult=true){
        try{lib.importFound(a)}
        catch(e:CancellationException){throw e}
        catch(e:Exception){
            val msg=e.message?:"Не удалось открыть артефакт"
            if(a.kind=="3D"||msg.contains("ресурс",true))kotlin.error("$msg. Если у файла есть отдельные ресурсы, импортируйте папку пакета.")
            else throw e
        }
    }}
    val t=LocalTones.current
    val currentOpened=opened?.let{o->allArtifacts.firstOrNull{it.id==o.id}}
    BackHandler(opened!=null){opened=null}
    Surface(Modifier.fillMaxSize(),color=t.ground) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            if(opened!=null) {
                val a=opened!!
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                    IconButton(onClick={opened=null}) { Icon(Icons.back,"Назад") }
                    Column(Modifier.weight(1f)) {
                        Text(a.label,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=20.sp)
                        Text(a.kind,color=t.soft,fontSize=12.sp)
                    }
                    IconButton(onClick={details=a}) { Icon(Icons.doc,"Происхождение") }
                    IconButton(onClick={runOperation{lib.refresh(a.id,true)}},enabled=!busy&&currentOpened?.binding?.persisted==true){Icon(Icons.refresh,"Проверить содержимое")}
                }
                if(currentOpened!=null&&currentOpened.packageHash!=a.packageHash)Row(Modifier.fillMaxWidth().background(t.raised).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("Доступна новая копия",Modifier.weight(1f),color=t.accent)
                    TextButton(onClick={opened=currentOpened}){Text("Открыть")}
                }
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                key(a.id,a.packageHash) { Viewer(a,lib,Modifier.weight(1f).fillMaxWidth()) }
            } else {
                Row(Modifier.fillMaxWidth().padding(start=22.dp,end=14.dp,top=22.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)){
                        Text("Артефакты",fontSize=35.sp)
                        Text("Сохранено ${allArtifacts.size} · найдено ${discovered.size}",color=t.soft,fontSize=13.sp)
                    }
                    IconButton(onClick={showDiscovery=true}){Icon(Icons.scan,"Настроить автопоиск")}
                    FilledIconButton(onClick={openImport()},enabled=!busy) { Icon(Icons.plus,"Импорт") }
                }
                Row(Modifier.padding(horizontal=20.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    listOf("Все","HTML","3D").forEach{f-> FilterChip(selected=f==filter,onClick={filter=f},label={Text(f)}) }
                }
                OutlinedTextField(search,{search=it},Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=8.dp),singleLine=true,
                    leadingIcon={Icon(Icons.search,null)},placeholder={Text("Найти артефакт")},shape=RoundedCornerShape(18.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(when{
                        scanning->"Поиск артефактов…"
                        catalog.limited->"Ограниченный проход · ${catalog.visited} объектов"
                        fullAccess->"Автопоиск общих папок"
                        treeCount>0->"Автопоиск · папок $treeCount"
                        else->"Для всех загрузок нужен доступ"
                    },Modifier.weight(1f),color=t.soft,fontSize=12.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    if(!fullAccess)TextButton(onClick={showDiscovery=true}){Text("Доступ")}
                    IconButton(onClick={scanTick++},enabled=!scanning,modifier=Modifier.size(36.dp)){Icon(Icons.refresh,"Обновить поиск",Modifier.size(19.dp))}
                }
                if(busy||scanning)LinearProgressIndicator(Modifier.fillMaxWidth())
                notice?.let{msg->Row(Modifier.fillMaxWidth().padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(msg,Modifier.weight(1f),color=t.soft,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                    IconButton(onClick={notice=null},modifier=Modifier.size(30.dp)){Icon(Icons.close,"Скрыть сообщение",Modifier.size(18.dp))}
                }}
                val shown=allArtifacts.filter{(filter=="Все"||it.kind==filter)&&it.label.contains(search,true)}
                val found=discovered.filter{(filter=="Все"||it.kind==filter)&&(it.name.contains(search,true)||it.location.contains(search,true))}
                if(shown.isEmpty()&&found.isEmpty()) {
                    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                        Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.padding(32.dp)){
                            Icon(Icons.cube,null,Modifier.size(58.dp),t.accent)
                            Spacer(Modifier.height(18.dp))
                            Text(if(!loaded||scanning)"Поиск…" else if(allArtifacts.isEmpty()&&discovered.isEmpty())"Артефакты не найдены" else "Ничего не найдено",fontSize=22.sp)
                            if(allArtifacts.isEmpty()) {
                                Text(if(!fullAccess)"Подключи папку или разреши поиск HTML и 3D в общих папках." else "HTML, GLB и glTF будут найдены автоматически. Пакет с ресурсами можно импортировать целой папкой.",color=t.soft)
                                Spacer(Modifier.height(18.dp))
                                if(!fullAccess)Button(onClick={showDiscovery=true}){Text("Настроить автопоиск")}
                                TextButton(onClick={openImport()},enabled=!busy){Text("Добавить артефакт")}
                            }
                        }
                    }
                } else LazyVerticalGrid(columns=GridCells.Adaptive(150.dp),contentPadding=PaddingValues(20.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    if(found.isNotEmpty()) {
                        item(span={GridItemSpan(maxLineSpan)}){Text("На устройстве · ${found.size}",color=t.soft,fontSize=13.sp)}
                        items(found,key={"found:"+it.key}){a->
                            Card(onClick={openFound(a)},enabled=!busy,shape=RoundedCornerShape(20.dp)){
                                Column{
                                    Box(Modifier.fillMaxWidth().height(90.dp).background(t.raised),contentAlignment=Alignment.Center){
                                        Icon(if(a.kind=="HTML")Icons.code else Icons.cube,null,Modifier.size(42.dp),t.accent)
                                    }
                                    Column(Modifier.padding(12.dp)){
                                        Text(a.name,maxLines=2,overflow=TextOverflow.Ellipsis)
                                        Text(listOfNotNull(a.kind,a.size?.let(::humanSize)).joinToString(" · "),fontSize=12.sp,color=t.soft)
                                        Text(a.location.ifBlank{"Общие файлы"},fontSize=11.sp,color=t.soft,maxLines=1,overflow=TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                    if(shown.isNotEmpty()&&found.isNotEmpty())item(span={GridItemSpan(maxLineSpan)}){Text("Сохранённые · ${shown.size}",color=t.soft,fontSize=13.sp)}
                    items(shown,key={it.id}) { a ->
                        Card(onClick={opened=a},shape=RoundedCornerShape(20.dp)) {
                            Column {
                                ArtifactArt(a,lib,Modifier.fillMaxWidth().height(108.dp))
                                Column(Modifier.padding(12.dp)){
                                    Text(a.label,maxLines=2,overflow=TextOverflow.Ellipsis)
                                    Row(verticalAlignment=Alignment.CenterVertically){
                                        Text((a.declaredKind?.let{"$it · "}.orEmpty()+humanSize(a.size)),Modifier.weight(1f),fontSize=12.sp,color=t.soft,maxLines=1,overflow=TextOverflow.Ellipsis)
                                        IconButton(onClick={details=a},modifier=Modifier.size(32.dp)){Icon(Icons.doc,"Происхождение",Modifier.size(17.dp))}
                                    }
                                    Text(if(a.sourceError!=null)"Источник требует внимания" else if(a.binding?.persisted==true)if(a.binding.tree)"Связан пакет" else "Связан файл" else "Локальная копия",color=if(a.sourceError!=null)t.bad else t.soft,fontSize=11.sp,maxLines=1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if(showDiscovery)AlertDialog(onDismissRequest={showDiscovery=false},title={Text("Автопоиск артефактов")},text={Column(Modifier.verticalScroll(rememberScrollState())){
        Text("Артефакты автоматически появляются из доступных локальных папок. При открытии создаётся изолированная копия; исходники не меняются.")
        Spacer(Modifier.height(8.dp))
        Text(if(fullAccess)"Общие папки доступны" else "Android скрывает HTML и GLB других приложений без разрешения. Можно дать доступ только выбранным папкам или разрешить поиск во всех обычных общих папках.",color=t.soft,fontSize=13.sp)
        Text("Поиск: Download, Documents, Artifacts, Telegram, Bluetooth, Pictures, DCIM, Movies. Скрытые файлы, Android и частные данные не сканируются. Без сети.",color=t.soft,fontSize=12.sp)
        Text("Подключённых папок: $treeCount",color=t.soft,fontSize=12.sp)
        if(catalog.limited)Text("Достигнут лимит одного прохода. Подключите нужную папку отдельно.",color=t.soft,fontSize=12.sp)
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick={showDiscovery=false;chooseDiscoveryFolder.launch(null)},modifier=Modifier.fillMaxWidth()){Text("Выбрать папку для поиска")}
        OutlinedButton(onClick={askSharedAccess()},modifier=Modifier.fillMaxWidth()){Text(if(fullAccess)"Управлять доступом Android" else "Разрешить поиск общих папок")}
        TextButton(onClick={showDiscovery=false;scanTick++}){Text("Обновить каталог")}
    }},confirmButton={TextButton(onClick={showDiscovery=false}){Text("Закрыть")}})
    if(showImport) AlertDialog(onDismissRequest={showImport=false;rebindTarget=null},title={Text(if(rebindTarget==null)"Импорт" else "Привязка источника")},text={Column{
        Text("Копия хранится локально. Отдельный файл — для самодостаточных HTML/GLB; папка — для ресурсов HTML и моделей glTF.")
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick={showImport=false;chooseFile.launch(arrayOf("*/*"))},modifier=Modifier.fillMaxWidth()){Icon(Icons.doc,null);Spacer(Modifier.width(8.dp));Text("Отдельный файл")}
        OutlinedButton(onClick={showImport=false;chooseFolder.launch(null)},modifier=Modifier.fillMaxWidth()){Icon(Icons.folder,null);Spacer(Modifier.width(8.dp));Text("Папка с ресурсами")}
        Row(verticalAlignment=Alignment.CenterVertically){Checkbox(importAuto,{importAuto=it});Text("Проверять при возврате в приложение")}
    }},confirmButton={TextButton(onClick={showImport=false;rebindTarget=null}){Text("Закрыть")}})
    error?.let{msg->AlertDialog(onDismissRequest={error=null},title={Text("Операция не выполнена")},text={Text(msg)},confirmButton={TextButton(onClick={error=null}){Text("Закрыть")}})}
    details?.let{a->
        val current=allArtifacts.firstOrNull{it.id==a.id}?:a
        var desc by remember(a){mutableStateOf("Вычисление SHA-256…")}
        var confirm by remember(a){mutableStateOf<String?>(null)}
        LaunchedEffect(a){desc=withContext(Dispatchers.IO){runCatching{lib.provenance(a)}.getOrElse{"Не удалось прочитать метаданные"}}}
        AlertDialog(onDismissRequest={details=null},title={Text(when(confirm){"remove"->"Удалить копию?";"history"->"Очистить историю?";else->a.label})},text={
            if(confirm!=null)Text(if(confirm=="remove")"Исходные файлы не изменятся." else "Предыдущие локальные копии будут удалены. Текущий артефакт останется.")
            else Column(Modifier.verticalScroll(rememberScrollState())){
                Text(desc,fontSize=13.sp)
                Spacer(Modifier.height(12.dp))
                Text(if(current.binding?.persisted==true)if(current.binding.tree)"Связанная папка" else "Связанный файл" else "Источник не привязан",color=t.accent)
                current.sourceError?.let{Text("Источник недоступен · "+it,color=t.bad,fontSize=12.sp)}
                if(current.sourceError==null)when(current.checkMode){
                    "fast"->Text("Актуально по быстрым признакам",color=t.soft,fontSize=12.sp)
                    "incremental"->Text("Быстрые признаки + SHA изменённых/сомнительных файлов",color=t.soft,fontSize=12.sp)
                    "sha"->Text("Проверено содержимое (SHA-256)",color=t.soft,fontSize=12.sp)
                }
                current.warnings.forEach{Text(it,color=t.soft,fontSize=12.sp)}
                Text("Предыдущих копий: "+current.historyCount,color=t.soft,fontSize=12.sp)
                OutlinedButton(onClick={runOperation{lib.refresh(current.id,true)}},enabled=!busy&&current.binding?.persisted==true,modifier=Modifier.fillMaxWidth()){Text("Проверить содержимое")}
                OutlinedButton(onClick={details=null;openImport(current.id,current.binding?.auto==true)},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text(if(current.binding?.persisted==true)"Привязать заново" else "Привязать источник")}
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("Автообновление при возврате",Modifier.weight(1f),fontSize=13.sp)
                    Switch(checked=current.binding?.auto==true,onCheckedChange={on->runOperation{lib.setAuto(current.id,on);null}},enabled=!busy&&current.binding?.persisted==true)
                }
                if(current.historyCount>0){
                    OutlinedButton(onClick={runOperation{lib.restore(current.id)}},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("Восстановить предыдущую копию")}
                    if(opened==null)TextButton(onClick={confirm="history"},enabled=!busy){Text("Очистить историю")}
                }
                TextButton(onClick={confirm="remove"},enabled=!busy){Text("Удалить копию",color=t.bad)}
            }
        },confirmButton={
            if(confirm!=null)TextButton(onClick={
                val action=confirm;details=null
                if(action=="remove"){if(opened?.id==a.id)opened=null;runOperation{lib.remove(a);null}}
                else runOperation{lib.clearHistory(a.id);null}
            }){Text("Удалить")} else TextButton(onClick={details=null}){Text("Закрыть")}
        },dismissButton={if(confirm!=null)TextButton(onClick={confirm=null}){Text("Отмена")}})
    }
}

@Composable
private fun Viewer(a:Artifact,lib:Library,modifier:Modifier) {
    if(a.html) {
        var web by remember { mutableStateOf<WebView?>(null) }
        AndroidView(factory={c-> htmlView(c,a,lib).also{web=it}},modifier=modifier)
        DisposableEffect(Unit){onDispose{web?.apply{stopLoading();destroy()}}}
    } else {
        val ctx=LocalContext.current
        var mesh by remember { mutableStateOf<Mesh?>(null) }
        var issue by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(a) {
            try { mesh=withContext(Dispatchers.Default){Gltf.load(a){lib.openSource(a,it)}} }
            catch(e:Exception){issue=e.message ?: "Не удалось прочитать модель"}
        }
        Column(modifier){
            val model=mesh
            if(model!=null) {
                var gl by remember { mutableStateOf<SceneView?>(null) }
                AndroidView(factory={SceneView(ctx,model).also{gl=it}},modifier=Modifier.weight(1f).fillMaxWidth())
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("${model.triangles} △ · вращение пальцем",Modifier.weight(1f),color=LocalTones.current.soft,fontSize=12.sp)
                    TextButton(onClick={gl?.zoomBy(.8f)}){Text("−")}
                    TextButton(onClick={gl?.zoomBy(1.25f)}){Text("+")}
                }
                if(model.limitations.isNotEmpty()) Text(model.limitations.joinToString(" · "),Modifier.padding(horizontal=12.dp),color=LocalTones.current.soft,fontSize=11.sp)
                DisposableEffect(model){onDispose{gl?.onPause();model.close()}}
            } else Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){if(issue==null)CircularProgressIndicator() else Text(issue!!,Modifier.padding(24.dp))}
        }
    }
}

private fun htmlView(ctx:Context,a:Artifact,lib:Library):WebView {
    // Distinct virtual origin per viewer; no file://, content://, external network permission or JS bridge.
    val host=UUID.randomUUID().toString()+".artifact.invalid"
    val url=Uri.Builder().scheme("https").authority(host).appendPath(a.entry.name).build().toString()
    fun denied(code:Int=403):WebResourceResponse=WebResourceResponse("text/plain","UTF-8",code,if(code==404)"Not Found" else "Forbidden",emptyMap(),ByteArrayInputStream(ByteArray(0)))
    return WebView(ctx).apply {
        settings.javaScriptEnabled=true
        settings.domStorageEnabled=false
        settings.allowFileAccess=false
        settings.allowContentAccess=false
        settings.javaScriptCanOpenWindowsAutomatically=false
        settings.setSupportMultipleWindows(false)
        settings.mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.setGeolocationEnabled(false)
        webChromeClient=object:WebChromeClient(){
            override fun onPermissionRequest(request:android.webkit.PermissionRequest){request.deny()}
        }
        webViewClient=object:WebViewClient(){
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean {
                val u=request.url
                return u.scheme!="https"||u.host!=host
            }
            override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse {
                val u=request.url
                if(u.scheme!="https"||u.host!=host||request.method!="GET")return denied()
                val f=lib.openSource(a,u.path.orEmpty().removePrefix("/"))?:return denied(404)
                val type=when(f.extension.lowercase()){
                    "js","mjs"->"text/javascript";"css"->"text/css";"html","htm"->"text/html";"wasm"->"application/wasm";"svg"->"image/svg+xml";"json","gltf"->"application/json";"glb"->"model/gltf-binary"
                    else -> URLConnection.guessContentTypeFromName(f.name)?:"application/octet-stream"
                }
                val headers=mapOf("Content-Security-Policy" to "default-src 'self' data: blob:; script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:; style-src 'self' 'unsafe-inline'; connect-src 'self'; frame-src 'self' data: blob:; object-src 'none'; form-action 'none'; base-uri 'self'","X-Content-Type-Options" to "nosniff","Cache-Control" to "no-store")
                return WebResourceResponse(type,if(type.startsWith("text")||type=="application/json")"UTF-8" else null,200,"OK",headers,f.inputStream())
            }
        }
        loadUrl(url)
    }
}
