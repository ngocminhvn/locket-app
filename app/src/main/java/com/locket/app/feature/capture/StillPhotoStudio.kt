package com.locket.app.feature.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as C
import android.graphics.Paint
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.*
import com.locket.app.core.nativebridge.RustLocketXCore

internal enum class StudioEffect(val label:String) {
    NONE("Không"), DREAM("Mơ màng"), SUN("Ánh nắng"), OLD("Phim cũ"), VHS("VHS"),
    GLITCH("Glitch"), CHROMA("Lệch màu"), PAINT("Tranh vẽ"), DOTS("Chấm bi"),
    PIXEL("Điểm ảnh"), MIRROR("Gương"), KALEIDO("Vạn hoa"), FISHEYE("Mắt cá"),
    SNOW("Tuyết"), HEART("Tim"), SPARKLE("Lấp lánh"), LIGHT("Đèn lung linh")
}
private fun mix(a:Int,b:Int,t:Float):Int {
    val v=t.coerceIn(0f,1f)
    fun channel(shift:Int):Int { val p=(a ushr shift) and 255;val q=(b ushr shift) and 255;return (p+(q-p)*v).roundToInt().coerceIn(0,255) }
    return C.rgb(channel(16),channel(8),channel(0))
}
private fun gray(p:Int):Int {
    val l=(C.red(p)*.299f+C.green(p)*.587f+C.blue(p)*.114f).roundToInt()
    return C.rgb(l,l,l)
}
private fun pixel(data:IntArray,n:Int,x:Float,y:Float)=data[(y.roundToInt().coerceIn(0,n-1))*n+x.roundToInt().coerceIn(0,n-1)]
private fun radial(x:Float,y:Float,cx:Float,cy:Float,rx:Float,ry:Float):Float {
    val dx=(x-cx)/rx.coerceAtLeast(.001f);val dy=(y-cy)/ry.coerceAtLeast(.001f)
    val t=(1f-dx*dx-dy*dy).coerceIn(0f,1f);return t*t
}
private fun hash(x:Int,y:Int):Int { val h=x*73856093 xor y*19349663;return h xor (h ushr 13) }

internal suspend fun applyStillEffect(bitmap:Bitmap,effect:StudioEffect) {
    if(effect==StudioEffect.NONE)return
    val n=bitmap.width
    val overlay=effect in setOf(StudioEffect.SNOW,StudioEffect.HEART,StudioEffect.SPARKLE,StudioEffect.LIGHT)
    if(!overlay) {
        // Rust kernel first (same math, locked bitmap); Kotlin loop below
        // stays as the fallback for builds without the native library.
        if(com.locket.app.core.nativebridge.RustLocketXCore.applyEffect(bitmap,effect.ordinal))return
        val data=IntArray(n*n);bitmap.getPixels(data,0,n,0,0,n,n)
        val raw=data.copyOf()
        for(y in 0 until n) {
            currentCoroutineContext().ensureActive()
            for(x in 0 until n) {
                val i=y*n+x;val u=(x+.5f)/n;val v=(y+.5f)/n;val p=raw[i]
                data[i]=when(effect) {
                    StudioEffect.DREAM -> mix(p,0xffedd7ff.toInt(),.16f)
                    StudioEffect.SUN -> mix(p,0xffffc36c.toInt(),.35f*radial(u,v,.1f,.05f,.85f,.9f))
                    StudioEffect.OLD -> mix(gray(p),0xffc9a47a.toInt(),.24f+(hash(x,y) and 15)/150f)
                    StudioEffect.VHS -> mix(p,C.BLACK,if(y%5==0).25f else 0f)
                    StudioEffect.GLITCH -> pixel(raw,n,(x+if(hash(y/max(1,n/28),3) and 7==0)n*.045f else 0f),y.toFloat())
                    StudioEffect.CHROMA -> C.rgb(C.red(pixel(raw,n,x+n*.009f,y.toFloat())),C.green(p),C.blue(pixel(raw,n,x-n*.009f,y.toFloat())))
                    StudioEffect.PAINT -> C.rgb(C.red(p)/32*32,C.green(p)/32*32,C.blue(p)/32*32)
                    StudioEffect.DOTS -> {val s=max(3,n/55);val k=radial((x%s).toFloat()/s,(y%s).toFloat()/s,.5f,.5f,.5f,.5f);mix(p,C.BLACK,k*.45f)}
                    StudioEffect.PIXEL -> {val s=max(2,n/45);pixel(raw,n,(x/s*s+s/2).toFloat(),(y/s*s+s/2).toFloat())}
                    StudioEffect.MIRROR -> pixel(raw,n,min(x,n-1-x).toFloat(),y.toFloat())
                    StudioEffect.KALEIDO -> pixel(raw,n,min(x,n-1-x).toFloat(),min(y,n-1-y).toFloat())
                    StudioEffect.FISHEYE -> {val dx=u-.5f;val dy=v-.5f;val k=.7f+.6f*(dx*dx+dy*dy);pixel(raw,n,(.5f+dx*k)*n,(.5f+dy*k)*n)}
                    else -> p
                }
            }
        }
        bitmap.setPixels(data,0,n,0,0,n,n)
    } else {
        val canvas=Canvas(bitmap);val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{textAlign=Paint.Align.CENTER}
        val symbol=when(effect){StudioEffect.SNOW->"❄";StudioEffect.HEART->"♥";StudioEffect.SPARKLE->"✦";else->""}
        repeat(if(effect==StudioEffect.LIGHT)16 else 30){ i ->
            val x=(hash(i,5) and 1023)/1023f*n;val y=(hash(i,11) and 1023)/1023f*n
            p.color=if(effect==StudioEffect.HEART)0xffee759b.toInt() else C.WHITE
            p.alpha=160+(hash(i,12) and 63);p.textSize=n*(.025f+(hash(i,19) and 15)*.002f)
            if(effect==StudioEffect.LIGHT){p.color=0x66ffcf8e;canvas.drawCircle(x,y,p.textSize*1.6f,p)}
            else canvas.drawText(symbol,x,y,p)
        }
    }
}
@Composable
internal fun <T> StudioChoiceList(options:List<T>,selected:T,label:(T)->String,enabled:Boolean,onSelect:(T)->Unit) {
    options.chunked(2).forEach{row ->
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
            row.forEach{item -> FilterChip(selected==item,{onSelect(item)},{Text(label(item))},enabled=enabled,modifier=Modifier.weight(1f))}
            if(row.size==1)Spacer(Modifier.weight(1f))
        }
    }
}
