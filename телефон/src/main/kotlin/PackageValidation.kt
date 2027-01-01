package work.maister.artifacts

import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction

internal object PackageValidation {
    private val localTags=Regex("(?is)<(script|link|img|source|video|audio|iframe|embed|object|image|use)\\b[^>]*>")
    private val attr=Regex("""(?i)([\w:-]+)\s*=\s*("[^"]*"|'[^']*'|[^\s>]+)""")
    private val cssUrl=Regex("""(?is)url\(\s*(['"]?)(.*?)\1\s*\)|@import\s+(['"])(.*?)\3""")
    private fun localReference(root:File,owner:File,value:String):File? {
        val v=value.trim()
        if(v.isEmpty()||v.startsWith("#")||v.startsWith("data:",true)||v.startsWith("blob:",true))return null
        val parsed=Uri.parse(v)
        if(parsed.scheme!=null||parsed.authority!=null)return null
        val relative=Uri.decode(v.substringBefore('#').substringBefore('?'))
        require(relative.isNotBlank()&&'\\' !in relative&&'\u0000' !in relative){"Некорректная ссылка на ресурс"}
        val f=(if(relative.startsWith("/"))File(root,relative.removePrefix("/"))else File(owner.parentFile,relative)).canonicalFile
        require(f.path.startsWith(root.canonicalPath+"/")){"Ресурс выходит за пределы пакета"}
        return f
    }
    private fun textPrefix(f:File,limit:Int):String {
        val raw=f.inputStream().use{it.readNBytes(limit)}
        require(raw.isNotEmpty()&&raw.none{it==0.toByte()}){"Пустой или неверный текстовый артефакт"}
        // Prefix may end midway through a UTF-8 codepoint; permit replacement only at bounded truncation.
        val decoded=if(f.length()<=limit)Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString()
            else raw.toString(Charsets.UTF_8)
        require(decoded.isNotBlank()){"Пустой артефакт"}
        return decoded
    }
    private fun modelJson(entry:File):JSONObject{
        require(entry.length() in 1..(128L*1024*1024)){"Модель больше 128 МиБ или пуста"}
        return if(entry.extension.equals("glb",true)){
            entry.inputStream().use{input->
                val h=ByteBuffer.wrap(input.readNBytes(20)).order(ByteOrder.LITTLE_ENDIAN)
                require(h.remaining()==20&&h.int==0x46546c67&&h.int==2&&h.int.toLong()==entry.length()){"Неверный GLB v2"}
                val len=h.int;require(h.int==0x4e4f534a&&len in 1..(16*1024*1024)&&len.toLong()+20<=entry.length()){"Неверный JSON GLB"}
                JSONObject(input.readNBytes(len).toString(Charsets.UTF_8).trimEnd('\u0000',' '))
            }
        }else{
            require(entry.length()<=16*1024*1024L){"JSON glTF больше 16 МиБ"}
            JSONObject(entry.readText())
        }
    }
    fun validate(a:Artifact,root:File,paths:Set<String>,strict:Boolean):List<String>{
        val warnings=linkedSetOf<String>();val entry=a.entry
        if(a.html){
            val missing=linkedSetOf<String>();var budget=8*1024*1024
            fun check(owner:File,v:String){
                val ref=localReference(root,owner,v)
                if(ref!=null&&!ref.isFile)missing+=ref.relativeTo(root).invariantSeparatorsPath
                else if(v.startsWith("http:",true)||v.startsWith("https:",true)||v.startsWith("//"))warnings+="Сетевые ресурсы не загружаются"
            }
            fun css(owner:File,t:String){cssUrl.findAll(t).forEach{m->check(owner,m.groupValues[2].ifEmpty{m.groupValues[4]})}}
            val htmlFiles=(listOf(entry)+paths.filter{it.endsWith(".html",true)||it.endsWith(".htm",true)}.map{safeFile(root,it)}).distinct()
            for(f in htmlFiles){
                if(budget<=0){warnings+="Часть статических ссылок вне лимита проверки";break}
                val n=minOf(budget,2*1024*1024);val t=textPrefix(f,n);budget-=minOf(f.length(),n.toLong()).toInt()
                if(f.length()>n)warnings+="Часть статических ссылок вне лимита проверки"
                val clean=t.replace(Regex("(?is)<!--.*?(?:-->|$)"),"").replace(Regex("(?is)(<script\\b[^>]*>).*?(?:</script\\s*>|$)"),"$1")
                localTags.findAll(clean).forEach{tag->
                    val attrs=attr.findAll(tag.value).associate{it.groupValues[1].lowercase() to it.groupValues[2].trim('"','\'')}
                    for(k in listOf("src","href","xlink:href","poster","data"))attrs[k]?.let{check(f,it)}
                    attrs["srcset"]?.takeUnless{it.startsWith("data:",true)}?.split(',')?.forEach{check(f,it.trim().substringBefore(' '))}
                    attrs["style"]?.let{css(f,it)}
                }
                Regex("(?is)<style\\b[^>]*>(.*?)</style>").findAll(clean).forEach{css(f,it.groupValues[1])}
            }
            for(p in paths.filter{it.endsWith(".css",true)}){
                if(budget<=0){warnings+="Часть статических ссылок вне лимита проверки";break}
                val f=safeFile(root,p);if(f.length()==0L)continue
                val n=minOf(budget,2*1024*1024);css(f,textPrefix(f,n));budget-=minOf(f.length(),n.toLong()).toInt()
                if(f.length()>n)warnings+="Часть статических ссылок вне лимита проверки"
            }
            if(missing.isNotEmpty()){
                val message="Не найдены ресурсы: "+missing.take(4).joinToString(", ")+(if(missing.size>4)"…" else "")
                if(strict)error(message+"; выберите папку с ресурсами")
                warnings+=message
            }
        }else{
            val json=modelJson(entry)
            require(json.getJSONObject("asset").getString("version").startsWith("2")){"Требуется glTF 2.0"}
            for(key in listOf("buffers","images")){
                val items=json.optJSONArray(key)?:continue
                for(i in 0 until items.length()){
                    val o=items.getJSONObject(i);val value=o.optString("uri")
                    if(value.isEmpty()||value.startsWith("data:",true))continue
                    val parsed=Uri.parse(value)
                    require(parsed.scheme==null&&parsed.authority==null){"Сетевой ресурс модели не поддерживается"}
                    val f=localReference(root,entry,value)
                    require(f?.isFile==true){"Не найден ресурс модели: "+value.take(150)}
                    if(key=="buffers")require(f.length()>=o.getLong("byteLength")){"Повреждён бинарный буфер"}
                }
            }
            // Parse the same geometry the native renderer supports; don't replace a working model with an unsupported one.
            Gltf.load(a){p->runCatching{safeFile(root,p).takeIf{it.isFile}}.getOrNull()}.also{warnings.addAll(it.limitations);it.close()}
        }
        return warnings.toList()
    }
}
