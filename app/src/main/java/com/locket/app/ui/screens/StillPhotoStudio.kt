package com.locket.app.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as C
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.LinearGradient
import android.graphics.Shader
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.*

internal enum class StudioEffect(val label:String) {
    NONE("Không"), DREAM("Mơ màng"), SUN("Ánh nắng"), OLD("Phim cũ"), VHS("VHS"),
    GLITCH("Glitch"), CHROMA("Lệch màu"), PAINT("Tranh vẽ"), DOTS("Chấm bi"),
    PIXEL("Điểm ảnh"), MIRROR("Gương"), KALEIDO("Vạn hoa"), FISHEYE("Mắt cá"),
    SNOW("Tuyết"), HEART("Tim"), SPARKLE("Lấp lánh"), LIGHT("Đèn lung linh")
}
internal enum class StudioBackground(val label:String) {
    NONE("Gốc"), BLUR("Xóa phông"), MONO("Nền đen trắng"), WHITE("Studio trắng"), BLACK("Studio đen"),
    PINK("Hồng pastel"), SUNSET("Hoàng hôn"), OCEAN("Đại dương"), LAVENDER("Oải hương"),
    GALAXY("Ngân hà"), BOKEH("Đèn mờ"), AURORA("Cực quang"), CUSTOM("Ảnh của bạn")
}
internal enum class StudioAr(val label:String, val symbol:String) {
    NONE("Không",""), CAT("Tai mèo","🐱"), BUNNY("Tai thỏ","🐰"), BEAR("Gấu","🐻"), DEVIL("Quỷ nhỏ","😈"),
    ANGEL("Thiên thần","😇"), CROWN("Vương miện","👑"), GLASSES("Kính","🕶️"), HEARTS("Trái tim","💗"),
    STARS("Ngôi sao","⭐"), CLOWN("Mũi hề","🔴"), MUSTACHE("Râu","〰️"), FLOWER("Hoa","🌸"),
    PARTY("Tiệc","🎉"), SNOW("Tuyết","❄️"), BUTTERFLY("Bướm","🦋"), HALO("Vòng sáng","⭕"),
    BOW("Nơ","🎀"), FIRE("Lửa","🔥"), SHOCK("Bất ngờ","❗")
}
internal data class StillStudioSettings(
    val beauty:List<Float> = List(7){0f},
    val makeup:Int = 0,
    val effect:StudioEffect = StudioEffect.NONE,
    val background:StudioBackground = StudioBackground.NONE,
    val ar:StudioAr = StudioAr.NONE,
    val behindPerson:Boolean = false
) {
    val needsFaces get() = makeup!=0 || beauty.any{it>0f} || ar!=StudioAr.NONE
    val needsMask get() = background!=StudioBackground.NONE || behindPerson
}
internal data class StudioFace(val box:RectF, val leftEye:PointF?, val rightEye:PointF?, val nose:PointF?, val mouth:PointF?)
internal data class StudioMask(val width:Int,val height:Int,val values:FloatArray) {
    fun at(x:Float,y:Float):Float {
        val fx=(x*(width-1)).coerceIn(0f,(width-1).toFloat())
        val fy=(y*(height-1)).coerceIn(0f,(height-1).toFloat())
        val ix=fx.toInt();val iy=fy.toInt();val nx=min(ix+1,width-1);val ny=min(iy+1,height-1)
        val dx=fx-ix;val dy=fy-iy
        val top=values[iy*width+ix]*(1-dx)+values[iy*width+nx]*dx
        val bottom=values[ny*width+ix]*(1-dx)+values[ny*width+nx]*dx
        val t=((top*(1-dy)+bottom*dy-.25f)/.5f).coerceIn(0f,1f)
        return t*t*(3-2*t)
    }
}

/** One inference per edited source, no preview analyser or background service. */
internal suspend fun detectStudioFaces(source:Bitmap):List<StudioFace> = withContext(Dispatchers.IO) {
    val input=creativeSquare(source,768,false)
    val detector=FaceDetection.getClient(FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL).setMinFaceSize(.1f).build())
    try {
        val side=input.width.toFloat()
        Tasks.await(detector.process(InputImage.fromBitmap(input,0))).take(3).map { face ->
            fun point(type:Int):PointF?=face.getLandmark(type)?.position?.let { PointF(it.x/side,it.y/side) }
            val box=face.boundingBox
            StudioFace(RectF(box.left/side,box.top/side,box.right/side,box.bottom/side),
                point(FaceLandmark.LEFT_EYE),point(FaceLandmark.RIGHT_EYE),point(FaceLandmark.NOSE_BASE),point(FaceLandmark.MOUTH_BOTTOM))
        }
    } finally { detector.close();input.recycle() }
}
internal suspend fun detectStudioMask(source:Bitmap):StudioMask = withContext(Dispatchers.IO) {
    val input=creativeSquare(source,768,false)
    val detector=Segmentation.getClient(SelfieSegmenterOptions.Builder()
        .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).enableRawSizeMask().build())
    try {
        val mask=Tasks.await(detector.process(InputImage.fromBitmap(input,0)))
        val data=mask.buffer.apply{rewind()}
        StudioMask(mask.width,mask.height,FloatArray(mask.width*mask.height){data.float.coerceIn(0f,1f)})
    } finally { detector.close();input.recycle() }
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

internal suspend fun applyStudioBase(bitmap:Bitmap, settings:StillStudioSettings,faces:List<StudioFace>,mask:StudioMask?,custom:Bitmap?) {
    if(!settings.beauty.any{it>0f} && settings.makeup==0 && settings.background==StudioBackground.NONE)return
    val n=bitmap.width
    val data=IntArray(n*n);bitmap.getPixels(data,0,n,0,0,n,n)
    if(faces.isNotEmpty() && (settings.beauty.any{it>0f} || settings.makeup!=0)) {
        val original=data.copyOf()
        val b=settings.beauty
        for(y in 0 until n) {
            currentCoroutineContext().ensureActive()
            for(x in 0 until n) {
                val u=(x+.5f)/n;val v=(y+.5f)/n
                var sx=u;var sy=v
                var weight=0f;var mouth=0f
                for(f in faces) {
                    val box=f.box;val w=box.width();val h=box.height()
                    if(w<=0f||h<=0f)continue
                    val cx=box.centerX();val cy=box.centerY()
                    val faceWeight=radial(u,v,cx,cy,w*.49f,h*.49f)
                    if(faceWeight<=0f)continue
                    weight=max(weight,faceWeight)
                    val lower=radial(u,v,cx,cy+h*.22f,w*.5f,h*.31f)
                    sx=cx+(sx-cx)*(1f+b[2]*.20f*faceWeight+b[4]*.12f*lower)
                    sy=cy+(sy-cy)*(1f+b[4]*.06f*lower)
                    for(eye in listOfNotNull(f.leftEye,f.rightEye)) {
                        val k=radial(u,v,eye.x,eye.y,w*.15f,h*.12f)*b[3]*.30f
                        sx=eye.x+(sx-eye.x)*(1f-k);sy=eye.y+(sy-eye.y)*(1f-k)
                    }
                    f.nose?.let { p -> val k=radial(u,v,p.x,p.y,w*.15f,h*.17f)*b[5]*.30f;sx=p.x+(sx-p.x)*(1f+k) }
                    f.mouth?.let { p -> mouth=max(mouth,radial(u,v,p.x,p.y-h*.035f,w*.18f,h*.065f)) }
                }
                if(weight<=0f)continue
                val px=sx*n-.5f;val py=sy*n-.5f
                var p=pixel(original,n,px,py)
                // Edge-aware local smoothing only on likely skin pixels.
                val red=C.red(p);val green=C.green(p);val blue=C.blue(p)
                val skin=if(red>green && red>blue && red-blue>12)weight else 0f
                if(b[0]>0f && skin>0f) {
                    val radius=max(1,n/180)
                    var sr=red.toFloat();var sg=green.toFloat();var sb=blue.toFloat();var sum=1f
                    for(d in 0..3) {
                        val q=pixel(original,n,px+(if(d==0)-radius else if(d==1)radius else 0),py+(if(d==2)-radius else if(d==3)radius else 0))
                        val diff=abs(C.red(q)-red)+abs(C.green(q)-green)+abs(C.blue(q)-blue)
                        val k=(1f-diff/100f).coerceIn(0f,1f);sr+=C.red(q)*k;sg+=C.green(q)*k;sb+=C.blue(q)*k;sum+=k
                    }
                    p=mix(p,C.rgb((sr/sum).roundToInt(),(sg/sum).roundToInt(),(sb/sum).roundToInt()),b[0]*skin*.8f)
                }
                if(b[1]>0f)p=mix(p,C.WHITE,b[1]*skin*.17f)
                if(b[6]>0f && mouth>0 && minOf(C.red(p),C.green(p),C.blue(p))>120 && abs(C.red(p)-C.blue(p))<60)
                    p=mix(p,C.WHITE,mouth*b[6]*.35f)
                if(settings.makeup!=0 && mouth>0 && C.red(p)>C.green(p)*1.15f) {
                    val colors=intArrayOf(0,0xffb64562.toInt(),0xffd36b70.toInt(),0xff9e294d.toInt(),0xffce795e.toInt())
                    p=mix(p,colors[settings.makeup],mouth*.35f)
                }
                data[y*n+x]=p
            }
        }
    }
    val bg=settings.background
    if(bg!=StudioBackground.NONE && mask!=null) {
        val backdrop=if(bg==StudioBackground.CUSTOM && custom!=null)creativeSquare(custom,n,false) else null
        val bgPixels=backdrop?.let { b -> IntArray(b.width*b.height).also{b.getPixels(it,0,b.width,0,0,b.width,b.height)} }
        val source=data.copyOf()
        val small=if(bg==StudioBackground.BLUR) {
            val s=max(12,n/32);val mini=IntArray(s*s)
            for(y in 0 until s)for(x in 0 until s) {
                var r=0;var g=0;var b=0
                for(yy in 0..2)for(xx in 0..2){val p=pixel(source,n,(x+(xx+.5f)/3f)*n/s,(y+(yy+.5f)/3f)*n/s);r+=C.red(p);g+=C.green(p);b+=C.blue(p)}
                mini[y*s+x]=C.rgb(r/9,g/9,b/9)
            }
            val blurred=Bitmap.createBitmap(mini,s,s,Bitmap.Config.ARGB_8888)
            val scaled=Bitmap.createScaledBitmap(blurred,n,n,true)
            try { IntArray(n*n).also{scaled.getPixels(it,0,n,0,0,n,n)} } finally { if(scaled!==blurred)scaled.recycle();blurred.recycle() }
        } else null
        try {
            for(y in 0 until n) {
                currentCoroutineContext().ensureActive()
                val v=(y+.5f)/n
                for(x in 0 until n) {
                    val u=(x+.5f)/n;val i=y*n+x;val m=mask.at(u,v)
                    if(m>=.999f)continue
                    val color=when(bg) {
                        StudioBackground.BLUR -> small!![i]
                        StudioBackground.MONO -> gray(source[i])
                        StudioBackground.WHITE -> C.WHITE
                        StudioBackground.BLACK -> C.BLACK
                        StudioBackground.PINK -> mix(0xffffd6e4.toInt(),0xfff6b4d1.toInt(),v)
                        StudioBackground.SUNSET -> mix(0xfff6a45f.toInt(),0xff7b477e.toInt(),v)
                        StudioBackground.OCEAN -> mix(0xff8bdfed.toInt(),0xff164d90.toInt(),v)
                        StudioBackground.LAVENDER -> mix(0xffece3ff.toInt(),0xff9b82c9.toInt(),v)
                        StudioBackground.GALAXY -> if(hash(x/2,y/2) and 4095==0) C.WHITE else mix(0xff171438.toInt(),0xff682b80.toInt(),v)
                        StudioBackground.BOKEH -> mix(0xff211b33.toInt(),0xffbb8969.toInt(),(.2f+.7f*radial(u,v,.7f,.3f,.6f,.6f)).coerceIn(0f,1f))
                        StudioBackground.AURORA -> mix(0xff111b49.toInt(),0xff70e3b4.toInt(),(.5f+.5f*sin(u*7f+v*4f))*.8f)
                        StudioBackground.CUSTOM -> if(bgPixels!=null && backdrop!=null)pixel(bgPixels,backdrop.width,u*backdrop.width,v*backdrop.height) else source[i]
                        else -> source[i]
                    }
                    data[i]=mix(color,source[i],m)
                }
            }
        } finally { backdrop?.recycle() }
    }
    bitmap.setPixels(data,0,n,0,0,n,n)
}

internal suspend fun applyStillEffect(bitmap:Bitmap,effect:StudioEffect) {
    if(effect==StudioEffect.NONE)return
    val n=bitmap.width
    val overlay=effect in setOf(StudioEffect.SNOW,StudioEffect.HEART,StudioEffect.SPARKLE,StudioEffect.LIGHT)
    if(!overlay) {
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
internal fun drawStillAr(canvas:Canvas,n:Int,ar:StudioAr,faces:List<StudioFace>) {
    if(ar==StudioAr.NONE)return
    val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{textAlign=Paint.Align.CENTER}
    for(face in faces) {
        val b=face.box;val cx=b.centerX()*n;val top=b.top*n;val w=b.width()*n
        p.textSize=w*.60f
        when(ar) {
            StudioAr.GLASSES -> {val y=(face.leftEye?.y ?: (b.top+b.height()*.4f))*n;canvas.drawText(ar.symbol,cx,y+p.textSize*.30f,p)}
            StudioAr.CLOWN -> {val q=face.nose ?: continue;p.color=C.RED;canvas.drawCircle(q.x*n,q.y*n,w*.075f,p)}
            StudioAr.MUSTACHE -> {val q=face.mouth ?: continue;p.textSize=w*.33f;canvas.drawText(ar.symbol,q.x*n,q.y*n-b.height()*n*.09f,p)}
            StudioAr.CAT,StudioAr.BUNNY,StudioAr.BEAR -> {
                p.textSize=w*.30f
                canvas.drawText(if(ar==StudioAr.BUNNY)"🥕" else ar.symbol,cx-w*.36f,top+w*.13f,p)
                canvas.drawText(ar.symbol,cx+w*.36f,top+w*.13f,p)
            }
            StudioAr.HEARTS,StudioAr.STARS,StudioAr.FLOWER,StudioAr.BUTTERFLY,StudioAr.SNOW -> {
                p.textSize=w*.27f;canvas.drawText(ar.symbol,cx-w*.62f,top+w*.45f,p)
                canvas.drawText(ar.symbol,cx+w*.62f,top+w*.66f,p)
            }
            else -> canvas.drawText(ar.symbol,cx,top+w*.15f,p)
        }
    }
}
internal suspend fun maskSticker(layer:Bitmap,mask:StudioMask) {
    val n=layer.width;val row=IntArray(n)
    for(y in 0 until n){
        currentCoroutineContext().ensureActive()
        layer.getPixels(row,0,n,0,y,n,1)
        for(x in 0 until n) {val p=row[x];val alpha=C.alpha(p);if(alpha!=0)row[x]=(p and 0xffffff) or ((alpha*(1f-mask.at((x+.5f)/n,(y+.5f)/n))).roundToInt() shl 24)}
        layer.setPixels(row,0,n,0,y,n,1)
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
@Composable
internal fun StudioBeautyControls(settings:StillStudioSettings,enabled:Boolean,onChange:(StillStudioSettings)->Unit) {
    val names=listOf("Mịn da","Sáng da","Thon mặt","Mắt to","Gọt cằm","Thon mũi","Trắng răng")
    var selected by remember{mutableIntStateOf(0)}
    var expanded by remember{mutableStateOf(false)}
    Box {
        TextButton(onClick={expanded=true}){Text(names[selected])}
        DropdownMenu(expanded,{expanded=false}){names.forEachIndexed{i,name->DropdownMenuItem(text={Text(name)},onClick={selected=i;expanded=false})}}
    }
    Text((settings.beauty[selected]*100).roundToInt().toString())
    Slider(settings.beauty[selected],{v->onChange(settings.copy(beauty=settings.beauty.toMutableList().apply{set(selected,v)}))},enabled=enabled)
    Text("Màu môi")
    StudioChoiceList(listOf(0,1,2,3,4),settings.makeup,{listOf("Không","Hồng","San hô","Đỏ","Cam")[it]},enabled){onChange(settings.copy(makeup=it))}
}
