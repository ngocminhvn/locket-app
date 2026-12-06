package com.locket.app.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.layout.ContentScale
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.*

private data class ColorPreset(val name: String, val ops: List<Pair<String, Float>> = emptyList(),
    val tint: Int = 0, val amount: Float = 0f, val screen: Boolean = false)
private fun ops(vararg values: Pair<String, Float>) = values.toList()
private val presets = listOf(
    ColorPreset("Gốc"),
    ColorPreset("Trong trẻo", ops("c" to 1.12f,"s" to 1.30f,"b" to 1.03f),0x7ec8ff,.15f),
    ColorPreset("Ấm áp", ops("s" to 1.15f,"c" to 1.05f,"b" to 1.04f),0xff9d4d,.35f),
    ColorPreset("Mát lạnh", ops("s" to .95f,"c" to 1.05f,"b" to 1.04f),0x4d9dff,.35f),
    ColorPreset("Nắng", ops("p" to .20f,"s" to 1.35f,"c" to 1.06f,"b" to 1.04f),0xffbe5c,.40f),
    ColorPreset("Hồng", ops("s" to 1.10f,"c" to 1.02f,"b" to 1.05f),0xff6f9f,.35f),
    ColorPreset("Hoài cổ", ops("p" to .30f,"c" to .88f,"b" to 1.08f,"s" to 1.20f),0x3a2a1a,.50f,true),
    ColorPreset("Phim", ops("c" to .90f,"s" to .85f,"b" to 1.05f),0x1c2c40,.60f,true),
    ColorPreset("Đen trắng", ops("s" to 0f,"c" to 1.10f,"b" to 1.04f)),
    ColorPreset("Noir", ops("s" to 0f,"c" to 1.50f,"b" to .95f))
)
private val adjustmentNames = listOf("Độ sáng","Tương phản","Bão hòa","Nhiệt độ","Sắc thái","Vùng sáng","Vùng tối","Phai màu","Làm nét","Viền tối","Hạt phim")
private data class PhotoEdit(val preset: Int = 0, val adjust: List<Float> = List(11) { 0f },
    val sticker: String = "", val x: Float = .5f, val y: Float = .5f, val scale: Float = .18f,
    val angle: Float = 0f, val studio: StillStudioSettings = StillStudioSettings())

private fun smooth(lo: Float, hi: Float, v: Float): Float {
    val t = ((v-lo)/(hi-lo)).coerceIn(0f,1f)
    return t*t*(3f-2f*t)
}
private fun blend(base: Float, tint: Float, screen: Boolean): Float {
    if (screen) return base+tint-base*tint
    if (tint <= .5f) return base-(1f-2f*tint)*base*(1f-base)
    val d = if (base <= .25f) ((16f*base-12f)*base+4f)*base else sqrt(base)
    return base+(2f*tint-1f)*(d-base)
}
private fun channel(c: Int, shift: Int) = ((c shr shift) and 255)/255f

/** Original implementation; deterministic still-image rendering, no camera analyser. */
private suspend fun renderPhoto(source: Bitmap, edit: PhotoEdit, frame: Bitmap?, limit: Int,
    faces: List<StudioFace>?, mask: StudioMask?, backgroundImage: Bitmap?): Bitmap {
    val result = creativeSquare(source, limit, false)
    var success = false
    try {
        val side = result.width
        applyStudioBase(result, edit.studio, faces.orEmpty(), mask, backgroundImage)
        val preset = presets[edit.preset]
        val a = edit.adjust
        if (edit.preset != 0 || a.any { it != 0f }) {
            val data = IntArray(side*side)
            result.getPixels(data,0,side,0,0,side,side)
            val raw = if (a[8] > 0f) data.copyOf() else data
            val exposure = 2.0.pow(a[0]*.8).toFloat()
            val contrast = 1f+a[1]*.5f
            val tintR = channel(preset.tint,16); val tintG = channel(preset.tint,8); val tintB = channel(preset.tint,0)
            for (y in 0 until side) {
                currentCoroutineContext().ensureActive()
                for (x in 0 until side) {
                    val i = y*side+x
                    val p = raw[i]
                    var r = channel(p,16); var g = channel(p,8); var b = channel(p,0)
                    if (a[8] > 0f) {
                        val l=raw[y*side+(x-1).coerceAtLeast(0)]
                        val rr=raw[y*side+(x+1).coerceAtMost(side-1)]
                        val u=raw[(y-1).coerceAtLeast(0)*side+x]
                        val d=raw[(y+1).coerceAtMost(side-1)*side+x]
                        fun sharp(v:Float,s:Int) = (v+(v-(channel(l,s)+channel(rr,s)+channel(u,s)+channel(d,s))*.25f)*a[8]*2f).coerceIn(0f,1f)
                        r=sharp(r,16); g=sharp(g,8); b=sharp(b,0)
                    }
                    for ((op,v) in preset.ops) {
                        when(op) {
                            "b" -> {r*=v;g*=v;b*=v}
                            "c" -> {r=(r-.5f)*v+.5f;g=(g-.5f)*v+.5f;b=(b-.5f)*v+.5f}
                            "s" -> { val l=.213f*r+.715f*g+.072f*b;r=l+(r-l)*v;g=l+(g-l)*v;b=l+(b-l)*v }
                            "p" -> { val nr=.393f*r+.769f*g+.189f*b;val ng=.349f*r+.686f*g+.168f*b;val nb=.272f*r+.534f*g+.131f*b;r+=(nr-r)*v;g+=(ng-g)*v;b+=(nb-b)*v }
                        }
                        r=r.coerceIn(0f,1f);g=g.coerceIn(0f,1f);b=b.coerceIn(0f,1f)
                    }
                    if (preset.amount > 0f) {
                        r+=(blend(r,tintR,preset.screen)-r)*preset.amount
                        g+=(blend(g,tintG,preset.screen)-g)*preset.amount
                        b+=(blend(b,tintB,preset.screen)-b)*preset.amount
                    }
                    r=(r*exposure-.5f)*contrast+.5f;g=(g*exposure-.5f)*contrast+.5f;b=(b*exposure-.5f)*contrast+.5f
                    val l=.2126f*r+.7152f*g+.0722f*b
                    r=l+(r-l)*(1f+a[2]);g=l+(g-l)*(1f+a[2]);b=l+(b-l)*(1f+a[2])
                    r=(r*(1f+a[3]*.1f)*(1f+a[4]*.05f)).coerceIn(0f,1f)
                    g=(g*(1f+a[3]*.015f)*(1f-a[4]*.07f)).coerceIn(0f,1f)
                    b=(b*(1f-a[3]*.1f)*(1f+a[4]*.05f)).coerceIn(0f,1f)
                    val lum=.3f*r+.59f*g+.11f*b
                    val high=a[5]*.35f*smooth(.45f,1f,lum);val low=a[6]*.35f*(1f-smooth(0f,.55f,lum))
                    fun tone(v:Float):Float { val h=v+high*(if(high>0)1f-v else v);val k=h+low*(if(low>0)1f-h else h);return (k+(k*.8f+.13f-k)*a[7]).coerceIn(0f,1f) }
                    r=tone(r);g=tone(g);b=tone(b)
                    if (a[9]!=0f) {
                        val dx=(x+.5f)/side-.5f;val dy=(y+.5f)/side-.5f
                        val v=smooth(.35f,1f,sqrt(dx*dx+dy*dy)/.7071068f)
                        fun vig(c:Float)=if(a[9]>0f)c*(1f-a[9]*.75f*v) else c+(1f-c)*(-a[9])*.6f*v
                        r=vig(r);g=vig(g);b=vig(b)
                    }
                    if(a[10]>0f) {
                        val hash=(x*73856093 xor y*19349663).let { it xor (it ushr 13) }
                        val noise=(((hash and 1023)/1023f)-.5f)*a[10]*.16f
                        r+=noise;g+=noise;b+=noise
                    }
                    fun byte(v:Float)=(v.coerceIn(0f,1f)*255).roundToInt()
                    data[i]=AColor.rgb(byte(r),byte(g),byte(b))
                }
            }
            result.setPixels(data,0,side,0,0,side,side)
        }
        applyStillEffect(result, edit.studio.effect)
        val canvas=Canvas(result)
        drawStillAr(canvas, side, edit.studio.ar, faces.orEmpty())

        if(edit.studio.behindPerson && edit.sticker.isNotBlank() && mask != null) {
            val layer=Bitmap.createBitmap(side,side,Bitmap.Config.ARGB_8888)
            try {
                drawPhotoSticker(Canvas(layer), side.toFloat(), edit)
                maskSticker(layer,mask)
                canvas.drawBitmap(layer,0f,0f,null)
            } finally { layer.recycle() }
        }
        if(frame!=null) canvas.drawBitmap(frame,null,RectF(0f,0f,side.toFloat(),side.toFloat()),Paint(Paint.FILTER_BITMAP_FLAG))
        if(!edit.studio.behindPerson || mask == null) drawPhotoSticker(canvas, side.toFloat(), edit)
        currentCoroutineContext().ensureActive()
        success=true
        return result
    } finally { if(!success) result.recycle() }
}

private fun stickerPaint(side: Float, edit: PhotoEdit) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    textSize = side * edit.scale
    textAlign = Paint.Align.CENTER
}

private fun drawPhotoSticker(canvas: Canvas, side: Float, edit: PhotoEdit) {
    if (edit.sticker.isBlank()) return
    val paint = stickerPaint(side, edit)
    val cx = side * edit.x
    val cy = side * edit.y
    canvas.save()
    canvas.rotate(edit.angle, cx, cy)
    canvas.drawText(edit.sticker, cx, cy - (paint.ascent() + paint.descent()) / 2f, paint)
    canvas.restore()
}

private fun stickerHit(edit: PhotoEdit, side: Float, x: Float, y: Float): Boolean {
    val paint = stickerPaint(side, edit)
    val dx = x - edit.x * side
    val dy = y - edit.y * side
    val radians = -edit.angle * PI.toFloat() / 180f
    val rx = dx * cos(radians) - dy * sin(radians)
    val ry = dx * sin(radians) + dy * cos(radians)
    val halfWidth = max(side * .05f, paint.measureText(edit.sticker) / 2f + side * .025f)
    val halfHeight = max(side * .05f, (paint.descent() - paint.ascent()) / 2f + side * .025f)
    return abs(rx) <= halfWidth && abs(ry) <= halfHeight
}

@Composable
internal fun CreativePhotoEditor(source: Bitmap, initialTool: PhotoEditorTool = PhotoEditorTool.FILTER,
    onDismiss: () -> Unit, onApply: (Bitmap) -> Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var edit by remember { mutableStateOf(PhotoEdit()) }
    var slider by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(initialTool.ordinal) }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var working by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var faces by remember(source) { mutableStateOf<List<StudioFace>?>(null) }
    var mask by remember(source) { mutableStateOf<StudioMask?>(null) }
    var backgroundImage by remember { mutableStateOf<Bitmap?>(null) }
    var faceFailure by remember { mutableStateOf<String?>(null) }
    var maskFailure by remember { mutableStateOf<String?>(null) }
    var visionRetry by remember { mutableIntStateOf(0) }
    val needFaces = tab == PhotoEditorTool.BEAUTY.ordinal || tab == PhotoEditorTool.AR.ordinal || edit.studio.needsFaces
    val needMask = tab == PhotoEditorTool.BACKGROUND.ordinal || edit.studio.needsMask
    LaunchedEffect(source, needFaces, visionRetry) {
        if (needFaces && faces == null) {
            faceFailure = null
            try { faces = detectStudioFaces(source) }
            catch(e:CancellationException){throw e} catch(e:Exception){faceFailure="Không nhận diện được khuôn mặt: ${e.message.orEmpty()}"}
        }
    }
    LaunchedEffect(source, needMask, visionRetry) {
        if (needMask && mask == null) {
            maskFailure = null
            try { mask = detectStudioMask(source) }
            catch(e:CancellationException){throw e} catch(e:Exception){maskFailure="Không tách được nền: ${e.message.orEmpty()}"}
        }
    }
    val visionReady = (!edit.studio.needsFaces || !faces.isNullOrEmpty()) &&
        (!edit.studio.needsMask || mask != null) &&
        (edit.studio.background != StudioBackground.CUSTOM || backgroundImage != null)
    val backgroundPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri:Uri? ->
        if(uri!=null && !working) scope.launch {
            working=true
            try {
                backgroundImage=withContext(Dispatchers.IO) {
                    val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,bounds) }
                    require(bounds.outWidth>0 && bounds.outHeight>0) { "Ảnh nền không hợp lệ" }
                    var sample=1
                    while(maxOf(bounds.outWidth,bounds.outHeight)/sample>2048)sample*=2
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply { inSampleSize=sample }) }
                        ?: error("Không đọc được ảnh nền")
                }
                edit=edit.copy(studio=edit.studio.copy(background=StudioBackground.CUSTOM))
            } catch(e:CancellationException){throw e} catch(e:Exception){error=e.message} finally {working=false}
        }
    }
    val framePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri:Uri? ->
        if(uri!=null && !working) scope.launch {
            working=true
            try {
                val decoded=withContext(Dispatchers.IO) {
                    val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,bounds) }
                    require(bounds.outWidth>0 && bounds.outHeight>0) { "Ảnh khung không hợp lệ" }
                    var sample=1
                    while(maxOf(bounds.outWidth,bounds.outHeight)/sample>2048)sample*=2
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply { inSampleSize=sample }) }
                        ?: error("Không đọc được khung")
                }
                require(decoded.hasAlpha()) { "Chọn khung PNG/WebP có vùng trong suốt" }
                frame=decoded
            } catch(e:CancellationException){throw e} catch(e:Exception){error=e.message} finally {working=false}
        }
    }
    // Render expensive filters independently of sticker position. Dragging only
    // redraws a small overlay, and uses the same normalized coordinates as export.
    val baseEdit = edit.copy(sticker="", x=.5f, y=.5f, scale=.18f, angle=0f,
        studio=edit.studio.copy(behindPerson=false))
    val baseReady = (!baseEdit.studio.needsFaces || !faces.isNullOrEmpty()) &&
        (!baseEdit.studio.needsMask || mask != null) &&
        (baseEdit.studio.background != StudioBackground.CUSTOM || backgroundImage != null)
    LaunchedEffect(baseEdit,faces,mask,backgroundImage,baseReady) {
        if (!baseReady) return@LaunchedEffect
        delay(100)
        try {
            preview=withContext(Dispatchers.Default){renderPhoto(source,baseEdit,null,480,faces,mask,backgroundImage)}
        } catch(e:CancellationException){throw e} catch(e:Exception){error=e.message}
    }
    // Build the preview occlusion mask once per detected person, not per drag.
    val occlusion by produceState<Bitmap?>(null, mask, edit.studio.behindPerson) {
        value = null
        val person = mask ?: return@produceState
        if (!edit.studio.behindPerson) return@produceState
        value = withContext(Dispatchers.Default) {
            val n = 480
            val pixels = IntArray(n*n)
            for (y in 0 until n) {
                currentCoroutineContext().ensureActive()
                for (x in 0 until n) {
                    pixels[y*n+x] = (person.at((x+.5f)/n, (y+.5f)/n)*255f).roundToInt() shl 24
                }
            }
            Bitmap.createBitmap(pixels,n,n,Bitmap.Config.ARGB_8888)
        }
    }
    AlertDialog(onDismissRequest={if(!working)onDismiss()},title={Text("Chỉnh sửa ảnh")},text={
        Column(Modifier.fillMaxWidth().heightIn(max=520.dp).verticalScroll(rememberScrollState()),horizontalAlignment=Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                val displayed = preview ?: source
                Image(remember(displayed) { displayed.asImageBitmap() }, null, Modifier.matchParentSize(),
                    contentScale=ContentScale.Crop)
                val dragEnabled = !working && tab == PhotoEditorTool.STICKER.ordinal && edit.sticker.isNotBlank()
                val gesture = if (dragEnabled) Modifier.pointerInput(edit.sticker, dragEnabled) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed=false)
                        val side = size.width.toFloat()
                        if (side <= 0f || !stickerHit(edit, side, down.position.x, down.position.y)) return@awaitEachGesture
                        down.consume()
                        do {
                            val event = awaitPointerEvent()
                            val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                            val delta = pointer.position - pointer.previousPosition
                            if (pointer.pressed && delta != androidx.compose.ui.geometry.Offset.Zero) {
                                edit = edit.copy(
                                    x=(edit.x+delta.x/side).coerceIn(0f,1f),
                                    y=(edit.y+delta.y/side).coerceIn(0f,1f))
                                pointer.consume()
                            }
                            if (!pointer.pressed) break
                        } while (true)
                    }
                } else Modifier
                ComposeCanvas(Modifier.matchParentSize().then(gesture)) {
                    drawIntoCanvas { target ->
                        val canvas = target.nativeCanvas
                        val side = size.width
                        val bounds = RectF(0f,0f,side,side)
                        val person = occlusion
                        if (edit.studio.behindPerson && person != null && edit.sticker.isNotBlank()) {
                            val save = canvas.saveLayer(bounds,null)
                            drawPhotoSticker(canvas,side,edit)
                            val cutout = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                                xfermode=PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                            }
                            canvas.drawBitmap(person,null,bounds,cutout)
                            canvas.restoreToCount(save)
                        }
                        frame?.let { canvas.drawBitmap(it,null,bounds,Paint(Paint.FILTER_BITMAP_FLAG)) }
                        if (!edit.studio.behindPerson) drawPhotoSticker(canvas,side,edit)
                    }
                }
                DevelopingMediaOverlay(applying, bitmap = null, modifier = Modifier.matchParentSize(),
                    blurFrame = false)
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                PhotoEditorTool.entries.forEachIndexed { index,tool ->
                    FilterChip(tab==index,{tab=index},{Text(tool.label)},enabled=!working)
                }
            }
            when(tab) {
                0 -> {
                    presets.chunked(2).forEachIndexed { row,items ->
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                            items.forEachIndexed { col,p -> val index=row*2+col
                                FilterChip(edit.preset==index,{edit=edit.copy(preset=index)},{Text(p.name)},enabled=!working)
                            }
                        }
                    }
                }
                1 -> {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick={expanded=true},enabled=!working){Text(adjustmentNames[slider])}
                        DropdownMenu(expanded,{expanded=false}) { adjustmentNames.forEachIndexed { i,name ->
                            DropdownMenuItem(text={Text(name)},onClick={slider=i;expanded=false})
                        } }
                    }
                    Text((edit.adjust[slider]*100).roundToInt().toString())
                    Slider(edit.adjust[slider],{ value -> edit=edit.copy(adjust=edit.adjust.toMutableList().apply {set(slider,value)}) },
                        valueRange=if(slider in listOf(7,8,10)) 0f..1f else -1f..1f,enabled=!working)
                }
                2 -> { TextButton(onClick={framePicker.launch(arrayOf("image/png","image/webp"))},enabled=!working){Text("Chọn khung từ máy")}
                    TextButton(onClick={frame=null},enabled=!working&&frame!=null){Text("Bỏ khung")} }
                PhotoEditorTool.STICKER.ordinal -> {
                    OutlinedTextField(edit.sticker,{edit=edit.copy(sticker=it.take(20))},label={Text("Emoji hoặc chữ")},singleLine=true,enabled=!working)
                    if (edit.sticker.isNotBlank()) Text("Kéo sticker trực tiếp trên ảnh để di chuyển.",
                        style=MaterialTheme.typography.bodySmall)
                    Text("Kích thước");Slider(edit.scale,{edit=edit.copy(scale=it)},valueRange=.05f.. .5f,enabled=!working)
                    Text("Xoay");Slider(edit.angle,{edit=edit.copy(angle=it)},valueRange=-180f..180f,enabled=!working)
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(edit.studio.behindPerson,{edit=edit.copy(studio=edit.studio.copy(behindPerson=it))},enabled=!working)
                        Text("Đặt sau người")
                    }
                }
                PhotoEditorTool.BEAUTY.ordinal -> {
                    if (faces?.isEmpty() == true) Text("Không tìm thấy khuôn mặt trong ảnh.")
                    StudioBeautyControls(edit.studio, !working && !faces.isNullOrEmpty()) { edit=edit.copy(studio=it) }
                }
                PhotoEditorTool.EFFECT.ordinal -> StudioChoiceList(StudioEffect.entries, edit.studio.effect,
                    { it.label }, !working) { edit=edit.copy(studio=edit.studio.copy(effect=it)) }
                PhotoEditorTool.BACKGROUND.ordinal -> {
                    StudioChoiceList(StudioBackground.entries.filter { it != StudioBackground.CUSTOM }, edit.studio.background,
                        { it.label }, !working) { edit=edit.copy(studio=edit.studio.copy(background=it)) }
                    TextButton(enabled=!working,onClick={backgroundPicker.launch(arrayOf("image/*"))}){Text("Chọn ảnh nền")}
                    if(edit.studio.background==StudioBackground.CUSTOM) Text("Đang dùng ảnh nền của bạn")
                }
                PhotoEditorTool.AR.ordinal -> {
                    if(faces?.isEmpty()==true) Text("Không tìm thấy khuôn mặt trong ảnh.")
                    StudioChoiceList(StudioAr.entries, edit.studio.ar, { it.label }, !working && !faces.isNullOrEmpty()) {
                        edit=edit.copy(studio=edit.studio.copy(ar=it))
                    }
                }
            }
            if ((needFaces && faces==null && faceFailure==null) || (needMask && mask==null && maskFailure==null)) {
                Text("Đang phân tích ảnh trên thiết bị…")
            }
            if ((needFaces && faceFailure!=null) || (needMask && maskFailure!=null)) {
                if(needFaces) faceFailure?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                if(needMask) maskFailure?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                TextButton(onClick={visionRetry++}){Text("Thử lại")}
            }
            error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            if(working && !applying) CircularProgressIndicator(Modifier.size(24.dp))
        }
    },confirmButton={TextButton(enabled=!working && visionReady,onClick={
        if(edit==PhotoEdit() && frame==null){onDismiss();return@TextButton}
        working=true
        applying=true
        scope.launch {
            try {
                val output=withContext(Dispatchers.Default){renderPhoto(source,edit,frame,1920,faces,mask,backgroundImage)}
                onApply(output)
            }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message}finally{applying=false;working=false}
        }
    }){Text("Áp dụng")}},dismissButton={
        Row {TextButton(enabled=!working,onClick={edit=PhotoEdit();frame=null;backgroundImage=null;error=null}){Text("Đặt lại")}
            TextButton(enabled=!working,onClick=onDismiss){Text("Hủy")} }
    })
}
