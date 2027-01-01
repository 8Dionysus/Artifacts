package work.maister.artifacts

import java.io.File
import java.io.RandomAccessFile
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Base64
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

/** Portable Abyss observation signature contract. No trust store, key generation, signing, or network. */
internal object PassportVerification {
    private const val LIMIT=4*1024*1024
    private const val ENCODED_LIMIT=(LIMIT+2)/3*4
    private const val CARRIER_LIMIT=104L*1024*1024
    private val prefix="\n<!-- AbyssProvenance:v1:".toByteArray(Charsets.US_ASCII)
    private val suffix=" -->\n".toByteArray(Charsets.US_ASCII)
    private val spki=byteArrayOf(0x30,0x2a,0x30,0x05,0x06,0x03,0x2b,0x65,0x70,0x03,0x21,0x00)
    private val hexDigest=Regex("sha256:[0-9a-f]{64}")
    private val versionPattern=Regex("[A-Za-z0-9][A-Za-z0-9._+\\-]{0,31}")
    private val integerPattern=Regex("-?(0|[1-9][0-9]*)")
    private val minInteger=BigInteger("-9223372036854775808")
    private val maxInteger=BigInteger("18446744073709551615")

    data class Assessment(val source:String,val signature:String,val matches:Boolean?,val keyId:String?=null,
        val version:String?=null,val claims:List<Pair<String,String>> = emptyList(),val failure:String?=null,val embedded:Boolean=false) {
        val valid get()=signature=="valid"&&matches==true
    }
    data class Inspection(val items:List<Assessment>) {
        private val versions get()=items.filter{it.valid}.mapNotNull{it.version}.distinct()
        val signedVersion get()=versions.singleOrNull()
        fun describe():String {
            if(items.isEmpty())return "Происхождение не указано."
            val text=items.joinToString("\n\n"){a->
                buildString {
                    append(a.source)
                    append("\nПодпись Ed25519: ")
                    append(when(a.signature){"valid"->"действительна";"invalid"->"НЕВЕРНА";"unavailable"->"не поддерживается на устройстве";else->"нет"})
                    append("\n")
                    append(if(a.embedded)"Хеш исходных байтов до паспорта: " else "Хеш главного файла: ")
                    append(when(a.matches){true->"совпадает";false->"НЕ СОВПАДАЕТ";null->"не подтверждён"})
                    if(a.signature=="valid"){
                        append("\nИздатель: доверие к ключу не установлено.")
                        append("\nПодпись не удостоверяет автора или модель.")
                    }
                    a.keyId?.let{append("\nID ключа: ");append(it)}
                    a.version?.let{append(if(a.valid)"\nПодписанная версия: " else "\nЗаявленная версия: ");append(it)}
                    if(a.claims.isNotEmpty()){
                        append("\nЗаявленные сведения:")
                        a.claims.forEach{(k,v)->append("\n");append(k);append(": ");append(v)}
                    }
                    a.failure?.let{append("\n");append(it)}
                }
            }
            return if(versions.size>1)text+"\n\nКонфликт подписанных версий: метка не подтверждена." else text
        }
    }

    private fun utf8(bytes:ByteArray):String=Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
    private fun unicode(s:String):String {
        var i=0
        while(i<s.length){
            val c=s[i++]
            if(Character.isHighSurrogate(c)){require(i<s.length&&Character.isLowSurrogate(s[i]));i++}
            else require(!Character.isLowSurrogate(c))
        }
        return s
    }
    private object NonCanonicalNumber
    private fun parse(bytes:ByteArray):Any? {
        require(bytes.size in 1..LIMIT)
        val text=utf8(bytes);var pos=0;var count=0
        fun ws(){while(pos<text.length&&text[pos] in " \t\n\r")pos++}
        fun take(c:Char):Boolean{ws();if(pos<text.length&&text[pos]==c){pos++;return true};return false}
        fun expect(c:Char){require(take(c))}
        fun string():String {
            expect('"');val out=StringBuilder()
            while(pos<text.length){
                val c=text[pos++]
                if(c=='"')return unicode(out.toString())
                require(c>=' ')
                if(c!='\\'){out.append(c);continue}
                require(pos<text.length)
                when(val e=text[pos++]){
                    '"','\\','/'->out.append(e)
                    'b'->out.append('\b');'f'->out.append('\u000c');'n'->out.append('\n');'r'->out.append('\r');'t'->out.append('\t')
                    'u'->{require(pos+4<=text.length);val raw=text.substring(pos,pos+4);require(raw.all{it in '0'..'9'||it in 'a'..'f'||it in 'A'..'F'});out.append(raw.toInt(16).toChar());pos+=4}
                    else->error("Некорректное экранирование JSON")
                }
            }
            error("Незавершённая строка JSON")
        }
        fun literal(token:String,result:Any?):Any?{require(text.startsWith(token,pos));pos+=token.length;return result}
        fun number():Any{
            val start=pos;if(text[pos]=='-')pos++
            require(pos<text.length)
            if(text[pos]=='0'){pos++;require(pos==text.length||text[pos] !in '0'..'9')}
            else{require(text[pos] in '1'..'9');while(pos<text.length&&text[pos] in '0'..'9')pos++}
            var floating=false
            if(pos<text.length&&text[pos]=='.'){
                floating=true;pos++;val digit=pos;while(pos<text.length&&text[pos] in '0'..'9')pos++;require(pos>digit)
            }
            if(pos<text.length&&(text[pos]=='e'||text[pos]=='E')){
                floating=true;pos++;if(pos<text.length&&(text[pos]=='+'||text[pos]=='-'))pos++
                val digit=pos;while(pos<text.length&&text[pos] in '0'..'9')pos++;require(pos>digit)
            }
            val raw=text.substring(start,pos)
            if(floating||raw=="-0"||raw.length>20)return NonCanonicalNumber
            require(integerPattern.matches(raw))
            return BigInteger(raw).let{if(it>=minInteger&&it<=maxInteger)it else NonCanonicalNumber}
        }
        fun value(depth:Int):Any?{
            require(depth<=128&&++count<=100_000);ws();require(pos<text.length)
            return when(text[pos]){
                '{'->{
                    pos++;val map=linkedMapOf<String,Any?>()
                    if(!take('}')){
                        do{val name=string();require(!map.containsKey(name));expect(':');map[name]=value(depth+1)}while(take(','))
                        expect('}')
                    }
                    map
                }
                '['->{
                    pos++;val list=ArrayList<Any?>()
                    if(!take(']')){
                        do{list.add(value(depth+1))}while(take(','))
                        expect(']')
                    }
                    list
                }
                '"'->string()
                't'->literal("true",true);'f'->literal("false",false);'n'->literal("null",null)
                '-',in '0'..'9'->number()
                else->error("Некорректный JSON")
            }
        }
        val result=value(0);ws();require(pos==text.length);return result
    }
    // Sorting valid Unicode by scalar value equals Rust String/BTreeMap UTF-8 byte ordering.
    private val utf8Order=Comparator<String>{a,b->
        var i=0;var j=0
        var order=0
        while(i<a.length&&j<b.length){
            val x=Character.codePointAt(a,i);val y=Character.codePointAt(b,j)
            if(x!=y){order=x.compareTo(y);break}
            i+=Character.charCount(x);j+=Character.charCount(y)
        }
        if(order!=0)order else (a.length-i).compareTo(b.length-j)
    }
    private fun canonical(value:Any?):ByteArray {
        val out=StringBuilder()
        fun quoted(s:String){
            out.append('"')
            for(c in s)when(c){
                '"'->out.append("\\\"");'\\'->out.append("\\\\");'\b'->out.append("\\b")
                '\u000c'->out.append("\\f");'\n'->out.append("\\n");'\r'->out.append("\\r");'\t'->out.append("\\t")
                else->if(c<' ')out.append("\\u").append(c.code.toString(16).padStart(4,'0'))else out.append(c)
            }
            out.append('"')
        }
        fun emit(v:Any?) {
            when(v){
                null->out.append("null")
                is String->quoted(v)
                is Boolean,is BigInteger->out.append(v.toString())
                is List<*>->{out.append('[');v.forEachIndexed{i,e->if(i>0)out.append(',');emit(e)};out.append(']')}
                is Map<*,*>->{
                    out.append('{')
                    v.keys.map{it as String}.sortedWith(utf8Order).forEachIndexed{i,k->
                        if(i>0)out.append(',');quoted(k);out.append(':');emit(v[k])
                    }
                    out.append('}')
                }
                else->error("Некорректное каноническое значение")
            }
            require(out.length<=LIMIT)
        }
        emit(value)
        return out.toString().toByteArray(Charsets.UTF_8).also{require(it.size<=LIMIT)}
    }
    private fun bytes64(value:String):ByteArray {
        require(value.length<=ENCODED_LIMIT)
        return Base64.getDecoder().decode(value).also{require(Base64.getEncoder().encodeToString(it)==value)}
    }
    private fun digest(bytes:ByteArray)="sha256:"+MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
    private fun publicKey(pem:String):ByteArray {
        require(pem.toByteArray(Charsets.UTF_8).size<=1024&&!Regex("\\r(?!\\n)").containsMatchIn(pem))
        val lines=pem.split('\n').map{it.removeSuffix("\r")}
        require(lines.firstOrNull()=="-----BEGIN PUBLIC KEY-----")
        val end=lines.indexOf("-----END PUBLIC KEY-----")
        require(end>=2&&lines.drop(end+1).all{it.isEmpty()})
        val der=bytes64(lines.subList(1,end).joinToString(""))
        require(der.size==44&&der.copyOfRange(0,spki.size).contentEquals(spki))
        return der
    }
    private fun field(map:Map<*,*>,key:String)=(map[key] as? String)?.trim()?.takeIf{it.isNotEmpty()&&it.none{c->c.isISOControl()}}?.take(500)
    private fun version(obs:Map<*,*>):String? {
        val signed=obs["presentation"] as? Map<*,*>
        return (signed?.get("version") as? String?:obs["version"] as? String)?.takeIf{versionPattern.matches(it)}
    }
    private fun claims(obs:Map<*,*>):List<Pair<String,String>>{
        val creator=obs["creator"] as? Map<*,*>
        return (if(creator!=null)listOf("human","agent","provider","model","session_id","message_id","session","task").mapNotNull{k->field(creator,k)?.let{k to it}}
            else listOf("creator","model","provider","session","task").mapNotNull{k->field(obs,k)?.let{k to it}})
    }
    private fun assess(source:String,raw:Any?,actual:String,embedded:Boolean=false):Assessment {
        val doc=raw as? Map<*,*>?:return Assessment(source,"invalid",null,failure="Некорректный паспорт",embedded=embedded)
        val signed=doc["schema"]=="abyss.signed-passport/1"
        val obs=if(signed)doc["observation"] as? Map<*,*>?:return Assessment(source,"invalid",null,failure="Нет подписанного наблюдения",embedded=embedded) else doc
        val hash=obs["content_hash"] as? String
        val matches=hash?.takeIf{hexDigest.matches(it)}?.let{it==actual}
        val v=version(obs);val c=claims(obs)
        if(!signed)return Assessment(source,"none",matches,version=v,claims=c,embedded=embedded,
            failure=if(embedded)"Неверная схема встроенного паспорта" else null)
        var keyId:String?=null;var step="формат подписи"
        return try {
            val sig=doc["signature"] as? Map<*,*>?:error("Нет подписи")
            require(sig["algorithm"]=="Ed25519")
            val pem=sig["public_key_pem"] as? String?:error("Нет ключа")
            val id=sig["key_id"] as? String?:error("Нет ID ключа")
            require(hexDigest.matches(id)&&digest(pem.toByteArray(Charsets.UTF_8))==id);keyId=id
            step="публичный ключ PEM";val der=publicKey(pem)
            step="формат Ed25519 подписи";val signature=bytes64(sig["value"] as? String?:error("Нет подписи"));require(signature.size==64)
            step="канонизация наблюдения";val payload=canonical(obs)
            // Platform Android JCA on API 35 advertises Ed25519 but can reject RFC8410 SPKI keys.
            // Parse the fixed RFC8410 prefix above, then use BC's audited raw-public-key verifier.
            step="инициализация публичного ключа"
            val verifier=Ed25519Signer()
            verifier.init(false,Ed25519PublicKeyParameters(der,spki.size))
            step="проверка Ed25519";verifier.update(payload,0,payload.size)
            if(!verifier.verifySignature(signature))Assessment(source,"invalid",matches,keyId,v,c,"Подписанное наблюдение изменено или подпись повреждена.",embedded)
            else Assessment(source,"valid",matches,keyId,v,c,if(matches==null)"Некорректный или отсутствующий хеш субъекта." else null,embedded)
        }catch(e:Exception){
            Assessment(source,"invalid",matches,keyId,v,c,"Не удалось проверить: $step (${e.javaClass.simpleName}).",embedded)
        }
    }
    private fun findLast(hay:ByteArray,needle:ByteArray):Int{
        for(i in hay.size-needle.size downTo 0){
            if(hay[i]==needle[0]&&needle.indices.all{hay[i+it]==needle[it]})return i
        }
        return -1
    }
    private fun embedded(file:File,detectMalformed:Boolean):Assessment?{
        if(!file.extension.equals("html",true))return null
        val source="Встроенный паспорт HTML"
        return try{
            RandomAccessFile(file,"r").use{f->
                val length=f.length()
                if(length<suffix.size)return null
                f.seek(length-suffix.size);val end=ByteArray(suffix.size);f.readFully(end)
                val closed=end.contentEquals(suffix)
                if(!closed&&!detectMalformed)return null
                val tailLength=minOf(length,(ENCODED_LIMIT+prefix.size+suffix.size).toLong()).toInt()
                f.seek(length-tailLength);val tail=ByteArray(tailLength);f.readFully(tail)
                val at=findLast(tail,prefix);if(at<0)return null
                if(!closed||length>CARRIER_LIMIT||at+prefix.size>tail.size-suffix.size)
                    return Assessment(source,"invalid",null,failure="Повреждённый или слишком большой встроенный паспорт.",embedded=true)
                val encoded=tail.copyOfRange(at+prefix.size,tail.size-suffix.size).toString(Charsets.US_ASCII)
                val envelope=parse(bytes64(encoded));val hash=MessageDigest.getInstance("SHA-256")
                var remaining=length-tailLength+at
                f.seek(0);val buf=ByteArray(65536)
                while(remaining>0){val n=f.read(buf,0,minOf(remaining,buf.size.toLong()).toInt());require(n>0);hash.update(buf,0,n);remaining-=n}
                require(f.length()==length)
                assess(source,envelope,"sha256:"+hash.digest().joinToString(""){"%02x".format(it)},embedded=true)
            }
        }catch(_:Exception){Assessment(source,"invalid",null,failure="Встроенный паспорт повреждён или недоступен.",embedded=true)}
    }
    fun inspect(root:File,entry:File,fullHash:String,detectMalformed:Boolean=false):Inspection {
        val actual=if(fullHash.startsWith("sha256:"))fullHash else "sha256:$fullHash"
        val results=ArrayList<Assessment>()
        // Exact-name sidecars and historical package provenance.json. Stem-only names must name this entry.
        val sources=linkedMapOf(
            "${entry.name}.passport.json" to false,"${entry.name}.provenance.json" to false,
            "${entry.nameWithoutExtension}.passport.json" to true,"${entry.nameWithoutExtension}.provenance.json" to true,
            "provenance.json" to false
        )
        var total=0L
        for((name,requiresEntry) in sources){
            val file=runCatching{safeFile(root,name)}.getOrNull()?:continue
            if(!file.isFile)continue
            if(file.length() !in 1L..LIMIT.toLong()||total+file.length()>2L*LIMIT){
                results.add(Assessment(name,"invalid",null,failure="Паспорт превышает лимит проверки."));continue
            }
            total+=file.length()
            try{
                val parsed=parse(file.readBytes());val doc=parsed as? Map<*,*>?:error("Некорректный паспорт")
                if((requiresEntry||doc.containsKey("entry"))&&doc["entry"]!=entry.name)continue
                results.add(assess(name,doc,actual))
            }catch(_:Exception){results.add(Assessment(name,"invalid",null,failure="Некорректный формат паспорта."))}
        }
        embedded(entry,detectMalformed)?.let{results.add(it)}
        return Inspection(results)
    }
}
