package work.maister.artifacts

import org.json.JSONObject
import java.io.File

/** Metadata is declarative; never open/execute HTML merely to populate a gallery. */
internal object ArtifactMetadata {
    private val keys=listOf("artifact_id","version","icon","preview","kind")
    private fun json(file:File):JSONObject?=file.takeIf { it.isFile && it.length() in 1L..65536L }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
    private fun safe(root:File,value:String):String?=runCatching {
        require(value.length in 1..512 && !value.startsWith("/") && '\\' !in value && ':' !in value && value.split('/').none { it==".." || it.isEmpty() })
        val f=File(root,value).canonicalFile
        value.takeIf { f.path.startsWith(root.canonicalPath+"/") && f.isFile && f.extension.lowercase() in setOf("png","jpg","jpeg","webp") }
    }.getOrNull()
    fun read(root:File,entry:File):Map<String,String> {
        val fields=mutableMapOf<String,String>()
        fun add(j:JSONObject?){
            if(j==null)return
            for(k in keys) {
                val v=(j.opt(k) as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                if(k in setOf("icon","preview"))safe(root,v)?.let{fields.putIfAbsent(k,it)}
                else if(v.length<=128 && v.none { it.isISOControl() } && (k!="kind"||v in setOf("web","report","dashboard","slides","interactive","model","code")))fields.putIfAbsent(k,v)
            }
        }
        add(json(File(root,entry.name+".artifact.json")))
        val stem=json(File(root,entry.nameWithoutExtension+".artifact.json"))
        if(stem?.optional("entry")==entry.name)add(stem)
        for(file in listOf("artifact.json","manifest.json")) {
            val candidate=json(File(root,file))
            if(candidate?.optional("entry")==entry.name)add(candidate)
        }
        val provenance=json(File(root,"provenance.json")) ?: json(File(root,entry.name+".provenance.json"))
        val observation=provenance?.optJSONObject("observation") ?: provenance
        add(observation?.optJSONObject("presentation"))
        add(observation)
        if(entry.extension.lowercase() in setOf("html","htm")){
            val header=entry.inputStream().use{it.readNBytes(32768)}.toString(Charsets.UTF_8)
            val head=Regex("(?is)<head(?:\\s[^>]*)?>(.*?)(?:</head\\s*>|$)").find(header)?.groupValues?.get(1).orEmpty()
                .replace(Regex("(?is)<!--.*?(?:-->|$)|<(script|style)\\b[^>]*>.*?(?:</\\1\\s*>|$)"),"")
            val attrs=Regex("""([\w:-]+)\s*=\s*("[^"]*"|'[^']*'|[^\s>]+)""")
            val html=JSONObject()
            Regex("(?is)<meta\\b[^>]*>").findAll(head).forEach { tag ->
                val a=attrs.findAll(tag.value).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim('"','\'') }
                val k=(a["name"] ?: a["property"])?.removePrefix("abyss:")
                if((a["name"] ?: a["property"])?.startsWith("abyss:")==true && k!=null && k in keys && a["content"]!=null)html.put(k,a["content"])
            }
            add(html)
        }
        return fields
    }
}
