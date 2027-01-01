package work.maister.artifacts

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.background
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.*

private object PreviewCache {
    private val cache=object:LruCache<String,Bitmap>(12*1024*1024){override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount}
    @Synchronized fun read(f:File,digest:String):Bitmap? {
        if(f.length() !in 1L..(32L*1024*1024))return null
        val key=if(digest.isNotBlank())digest else "${f.path}:${f.length()}:${f.lastModified()}"
        cache.get(key)?.let{return it}
        val probe=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(f.path,probe)
        val w=probe.outWidth;val h=probe.outHeight
        if(w !in 1..32768 || h !in 1..32768)return null
        var sample=1
        while(max(w,h)/sample>512)sample*=2
        val result=BitmapFactory.decodeFile(f.path,BitmapFactory.Options().apply{inSampleSize=sample})?:return null
        cache.put(key,result);return result
    }
}
@Composable
internal fun ArtifactArt(a:Artifact,lib:Library,modifier:Modifier) {
    val bitmap by produceState<Bitmap?>(null,a.id,a.preview,a.icon,a.previewHash){
        value=withContext(Dispatchers.IO){
            sequenceOf(a.preview,a.icon).filterNotNull().firstNotNullOfOrNull{
                lib.openSource(a,it)?.let { f -> runCatching { PreviewCache.read(f,if(a.previewHash.isBlank())"" else a.previewHash+":"+it) }.getOrNull() }
            }
        }
    }
    // Old snapshots are checked lazily only when visible, using their already verified import hash.
    // The details view independently rehashes actual bytes. New snapshots contain the result.
    val signed by produceState<String?>(a.signedVersion,a.id,a.packageHash,a.passportChecked){
        value=if(a.passportChecked)a.signedVersion else withContext(Dispatchers.IO){
            if(a.sha256.isBlank())null else PassportVerification.inspect(a.root,a.entry,a.sha256).signedVersion
        }
    }
    val seed=remember(a.id,a.sha256){a.sha256.take(16).toULongOrNull(16)?.toLong() ?: a.id.hashCode().toLong()}
    val hue=((seed ushr 1)%360).toFloat()
    val first=Color.hsv(hue,.64f,.73f);val second=Color.hsv((hue+58)%360,.74f,.36f)
    Box(modifier,contentAlignment=Alignment.Center) {
        val b=bitmap
        if(b!=null) Image(b.asImageBitmap(),contentDescription="Превью ${a.label}",modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        else Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.linearGradient(listOf(second,first),start=Offset(0f,size.height),end=Offset(size.width,0f)))
            val r=min(size.width,size.height)*.32f
            val center=Offset(size.width/2,size.height/2)
            val n=(4+(seed ushr 8)%5).toInt()
            val angle=(seed ushr 29)%180/180f*PI.toFloat()
            val path=Path()
            for(i in 0 until n*2){
                val v=if(i%2==0)r else r*(.45f+((seed ushr 17)%20)/100f)
                val theta=angle+i*PI.toFloat()/n
                val x=center.x+cos(theta)*v;val y=center.y+sin(theta)*v
                if(i==0)path.moveTo(x,y) else path.lineTo(x,y)
            }
            path.close()
            drawPath(path,Color.White.copy(alpha=.18f))
            drawPath(path,Color.White.copy(alpha=.88f),style=Stroke(width=2.dp.toPx()))
            drawCircle(Color.White.copy(alpha=.35f),r*.42f,center,style=Stroke(width=1.dp.toPx()))
            drawCircle(Color.White,r*.08f,center)
        }
        Text(a.kind,modifier=Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color.Black.copy(alpha=.48f),RoundedCornerShape(8.dp)).padding(horizontal=7.dp,vertical=3.dp),fontSize=10.sp,color=Color.White)
        (a.version?:signed)?.let{version->
            val verified=version==signed
            val v=(if(version.startsWith("v",true))version else "v$version").let{if(it.length>12)it.take(11)+"…" else it}
            val caption=v+if(verified)" · подп." else " · заявл."
            Text(caption,modifier=Modifier.align(Alignment.TopEnd).padding(8.dp)
                .semantics{contentDescription=if(verified)"Версия $version: подпись и хеш подтверждены, ключ не доверен" else "Версия $version: заявленная, подпись не подтверждена"}
                .background(Color.Black.copy(alpha=.62f),RoundedCornerShape(9.dp)).padding(horizontal=7.dp,vertical=3.dp),
                fontSize=11.sp,color=Color.White,maxLines=1)
        }
    }
}
