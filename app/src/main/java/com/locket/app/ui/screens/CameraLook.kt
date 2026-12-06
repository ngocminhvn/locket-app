package com.locket.app.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.View
import androidx.camera.view.PreviewView
import kotlin.math.pow

internal enum class CameraColorPreset(val label: String, val saturation: Float = 1f,
    val contrast: Float = 1f, val brightness: Float = 0f, val warmth: Float = 0f) {
    ORIGINAL("Gốc"), CLEAR("Trong trẻo",1.3f,1.12f,5f),
    WARM("Ấm áp",1.15f,1.05f,4f,.55f), COOL("Mát lạnh",.95f,1.05f,4f,-.55f),
    SUNNY("Nắng",1.35f,1.06f,5f,.7f), PINK("Hồng",1.1f,1.02f,8f,.15f),
    VINTAGE("Hoài cổ",.75f,.88f,9f,.65f), FILM("Phim",.85f,.9f,5f,-.25f),
    MONO("Đen trắng",0f,1.1f,5f), NOIR("Noir",0f,1.5f,-5f)
}

internal enum class CameraToolQuality(val label:String,val photoLimit:Int) {
    AUTO("Tự động",Int.MAX_VALUE), HIGH("Cao",Int.MAX_VALUE), MEDIUM("Vừa",960), LOW("Thấp",480)
}
internal enum class LiveCameraEffect(val label:String,val symbol:String) {
    NONE("Không","🚫"), DREAM("Mơ màng","☁️"), SUN("Ánh nắng","🌅"),
    OLD("Phim cũ","🎞️"), VHS("VHS","📼")
}

internal data class CameraLook(
    val preset: CameraColorPreset = CameraColorPreset.ORIGINAL,
    val exposure: Float = 0f, val contrast: Float = 0f,
    val saturation: Float = 0f, val warmth: Float = 0f, val tint: Float = 0f,
    val effect: LiveCameraEffect = LiveCameraEffect.NONE
) {
    val active: Boolean get() = this != CameraLook()

    fun colorFilter(): ColorMatrixColorFilter {
        val p=preset
        val m=ColorMatrix().apply { setSaturation(p.saturation*(1f+saturation).coerceAtLeast(0f)) }
        val c=p.contrast*(1f+contrast*.5f)
        val e=2f.pow(exposure*.8f)
        val t=(p.warmth+warmth).coerceIn(-1f,1f)
        val offset=128f*(1f-c)+p.brightness
        val red=c*e*(1f+t*.12f)*(1f+tint*.05f)
        val green=c*e*(1f+t*.02f)*(1f-tint*.07f)
        val blue=c*e*(1f-t*.12f)*(1f+tint*.05f)
        val extraRed=if(p==CameraColorPreset.PINK)8f else 0f
        m.postConcat(ColorMatrix(floatArrayOf(
            red,0f,0f,0f,offset+extraRed,
            0f,green,0f,0f,offset,
            0f,0f,blue,0f,offset,
            0f,0f,0f,1f,0f
        )))
        val fx=when(effect) {
            LiveCameraEffect.NONE -> null
            LiveCameraEffect.DREAM -> ColorMatrix(floatArrayOf(.84f,0f,0f,0f,38f,0f,.84f,0f,0f,34f,0f,0f,.84f,0f,40f,0f,0f,0f,1f,0f))
            LiveCameraEffect.SUN -> ColorMatrix(floatArrayOf(.90f,0f,0f,0f,25f,0f,.90f,0f,0f,15f,0f,0f,.85f,0f,5f,0f,0f,0f,1f,0f))
            LiveCameraEffect.OLD -> ColorMatrix().apply {
                setSaturation(.35f)
                postConcat(ColorMatrix(floatArrayOf(.8f,0f,0f,0f,35f,0f,.8f,0f,0f,24f,0f,0f,.8f,0f,12f,0f,0f,0f,1f,0f)))
            }
            LiveCameraEffect.VHS -> ColorMatrix().apply { setSaturation(.75f) }
        }
        if(fx!=null)m.postConcat(fx)
        return ColorMatrixColorFilter(m)
    }
}

// PreviewView uses COMPATIBLE (TextureView). The view layer changes
// display colors, while bitmap readback supplies the underlying camera.
internal fun setLiveCameraLook(view: PreviewView, look: CameraLook) {
    if(!look.active) {
        view.setLayerType(View.LAYER_TYPE_NONE,null)
    } else {
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter=look.colorFilter() }
        view.setLayerType(View.LAYER_TYPE_HARDWARE,paint)
        view.setLayerPaint(paint)
    }
}

// Only called for actual captures; no continuous bitmap readback.
internal fun bakeCameraLook(source: Bitmap, look: CameraLook, flip: Boolean = false, limit:Int=Int.MAX_VALUE): Bitmap {
    val scale=minOf(1f,limit.toFloat()/maxOf(source.width,source.height))
    if(!look.active && !flip && scale==1f)return source
    val w=(source.width*scale).toInt().coerceAtLeast(1)
    val h=(source.height*scale).toInt().coerceAtLeast(1)
    val out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    try {
        val canvas=Canvas(out)
        canvas.save()
        canvas.scale(w.toFloat()/source.width,h.toFloat()/source.height)
        if(flip){canvas.translate(source.width.toFloat(),0f);canvas.scale(-1f,1f)}
        val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if(look.active)paint.colorFilter=look.colorFilter()
        canvas.drawBitmap(source,0f,0f,paint)
        canvas.restore()
        drawCameraEffectOverlay(canvas,w.toFloat(),h.toFloat(),look.effect)
        return out
    } catch(e:Throwable){out.recycle();throw e}
}

// Identical normalized scanlines on the live view and exported still.
internal fun drawCameraEffectOverlay(canvas:Canvas,width:Float,height:Float,effect:LiveCameraEffect) {
    if(effect!=LiveCameraEffect.VHS)return
    val paint=Paint().apply{color=0x33000000}
    val step=height/60f
    repeat(60){i->val y=i*step;canvas.drawRect(0f,y,width,y+step*.22f,paint)}
}
