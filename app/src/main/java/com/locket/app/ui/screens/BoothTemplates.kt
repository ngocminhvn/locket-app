package com.locket.app.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.provider.OpenableColumns
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

internal data class BoothTemplate(val id: String, val name: String, val cells: List<BoothCell>,
    val frame: File, val preview: File, val layoutOnly: Boolean = false) {
    // Original, locally rendered paper colors. Never derive artwork from a thumbnail.
    val paperColor: Int get() = if (!layoutOnly) Color.WHITE else boothPaperColors[
        Math.floorMod(id.hashCode(), boothPaperColors.size)]
}

private val boothPaperColors = intArrayOf(
    0xfff7f3eb.toInt(), 0xffe8ddd2.toInt(), 0xfff0dce5.toInt(),
    0xffdce9e2.toInt(), 0xffdce5f1.toInt(), 0xffe7dff0.toInt(),
    0xfff4e8bb.toInt(), 0xff27272b.toInt(), Color.WHITE
)

private val validId = Regex("[A-Za-z0-9_-]{1,80}")
private val fullEntry = Regex("frames/full/(system|community)/booth/([A-Za-z0-9_-]{1,80})__([A-Za-z0-9_-]{1,80})[.](webp|png)")
private fun root(context: Context) = File(context.filesDir,"booth-templates")
private fun parseCells(array: JSONArray): List<BoothCell> {
    require(array.length() in 1..4)
    return List(array.length()) { i ->
        val c=array.getJSONObject(i)
        val x=c.getDouble("x").toFloat(); val y=c.getDouble("y").toFloat()
        val w=c.getDouble("w").toFloat(); val h=c.getDouble("h").toFloat()
        require(listOf(x,y,w,h).all { it.isFinite() } && x>=0f && y>=0f && w>0f && h>0f &&
            x+w<=1.001f && y+h<=1.001f)
        BoothCell(i,x,y,w.coerceAtMost(1f-x),h.coerceAtMost(1f-y))
    }
}
private fun readTemplate(dir: File): BoothTemplate? = runCatching {
    val meta=JSONObject(File(dir,"layout.json").readText())
    val id=meta.getString("id")
    require(validId.matches(id) && id==dir.name)
    val frame=File(dir,"frame.webp")
    val preview=File(dir,"preview.webp")
    val layoutOnly=meta.optBoolean("layoutOnly",false)
    require(preview.isFile && (layoutOnly || frame.isFile))
    BoothTemplate(id,meta.getString("name"),parseCells(meta.getJSONArray("cells")),frame,preview,layoutOnly)
}.getOrNull()

private fun builtinCatalog(context: Context): List<BoothTemplate> {
    // 306 source layouts in source order. Each record is count followed by
    // x1,y1,x2,y2 on a 240-unit grid. Maximum edge error is four output pixels.
    val encoded=context.assets.open("photobooth/layouts.b64").bufferedReader().use{it.readText().trim()}
    val compressed=android.util.Base64.decode(encoded,android.util.Base64.DEFAULT)
    return java.util.zip.InflaterInputStream(compressed.inputStream()).use { input ->
        val result=ArrayList<BoothTemplate>(306)
        val folder=File(context.filesDir,"booth-builtin")
        fun coordinate(): Int = input.read().also { require(it in 0..240) }
        while(true) {
            val count=input.read()
            if(count<0)break
            require(count in 2..4 && result.size<306)
            val cells=List(count){i->
                val x=coordinate();val y=coordinate();val right=coordinate();val bottom=coordinate()
                require(right>x && bottom>y)
                BoothCell(i,x/240f,y/240f,(right-x)/240f,(bottom-y)/240f)
            }
            val number=(result.size+1).toString().padStart(3,'0')
            val id="builtin_$number"
            val path=File(folder,id)
            result.add(BoothTemplate(id,"Bố cục $number",cells,File(path,"frame.webp"),File(path,"preview.webp"),true))
        }
        check(result.size==306)
        result
    }
}

private fun layoutKey(template:BoothTemplate): List<Int> = template.cells.flatMap {
    listOf(it.x,it.y,it.x+it.w,it.y+it.h).map{v->kotlin.math.round(v*240f).toInt()}
}

private fun catalog(context: Context): List<BoothTemplate> {
    val local=root(context).listFiles()?.filter{it.isDirectory && validId.matches(it.name)}
        ?.mapNotNull(::readTemplate)?.sortedBy{it.name.lowercase()}.orEmpty()
    // An imported full frame can replace its matching built-in geometry.
    val originals=local.filterNot{it.layoutOnly}.associateBy(::layoutKey)
    val builtins=builtinCatalog(context).map{originals[layoutKey(it)]?:it}.distinctBy{it.id}
    val used=builtins.map{it.id}.toSet()
    val geometries=builtins.map(::layoutKey).toSet()
    return builtins+local.filter{it.id !in used && (!it.layoutOnly || layoutKey(it) !in geometries)}
}

private data class ImportReport(val imported: Int, val generated: Int, val rejected: Int)

// A layout-only template stores coordinates and a small transparent preview,
// not a 1920px bitmap. The export draws the same paper and cells at full size.
private fun saveLayoutOnlyTemplate(stage: File, target: File, id: String,
    cellsJson: JSONArray, cells: List<BoothCell>, number: Int) {
    val ready=File(stage,"layout-$id").apply{check(mkdirs())}
    val preview=File(ready,"preview.webp")
    val name="Bố cục "+number.toString().padStart(3,'0')
    val template=BoothTemplate(id,name,cells,File(ready,"frame.webp"),preview,true)
    val bitmap=Bitmap.createBitmap(320,320,Bitmap.Config.ARGB_8888)
    try {
        val canvas=Canvas(bitmap)
        canvas.drawColor(template.paperColor)
        val clear=Paint(Paint.ANTI_ALIAS_FLAG).apply{
            xfermode=PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        cells.forEach{canvas.drawRect(it.rect(0f,0f,320f),clear)}
        preview.outputStream().use{check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        File(ready,"layout.json").writeText(JSONObject().put("id",id).put("name",name)
            .put("cells",cellsJson).put("layoutOnly",true).toString())
        if(target.exists())target.deleteRecursively()
        check(ready.renameTo(target)){"Không lưu được bố cục"}
    } finally { bitmap.recycle() }
}

private class ZipBudget(var total: Long = 0) {
    suspend fun copy(input: InputStream, dest: File?, limit: Long) {
        val output=dest?.outputStream()
        try {
            val buffer=ByteArray(32768); var entryBytes=0L
            while(true) {
                currentCoroutineContext().ensureActive()
                val n=input.read(buffer)
                if(n<0)break
                entryBytes+=n; total+=n
                require(entryBytes<=limit && total<=160L*1024*1024) { "ZIP vượt giới hạn dung lượng" }
                output?.write(buffer,0,n)
            }
        } finally { output?.close() }
    }
}

private suspend fun importBoothZip(context: Context, uri: Uri): ImportReport = withContext(Dispatchers.IO) {
    val directory=root(context).apply { mkdirs() }
    val stage=File(directory,".import-"+java.util.UUID.randomUUID().toString()).apply { check(mkdirs()) }
    try {
        val manifest=File(stage,"manifest.json")
        val candidates=mutableMapOf<String,File>()
        val budget=ZipBudget()
        val input=context.contentResolver.openInputStream(uri) ?: error("Không mở được ZIP")
        ZipInputStream(input.buffered()).use { zip ->
            var count=0
            while(true) {
                val entry=zip.nextEntry ?: break
                require(++count<=4000) { "ZIP có quá nhiều tệp" }
                val name=entry.name
                val match=fullEntry.matchEntire(name)
                if (!entry.isDirectory && name=="frames/frames-list.json") {
                    budget.copy(zip,manifest,4L*1024*1024)
                } else if (!entry.isDirectory && match!=null) {
                    val id=match.groupValues[2]
                    val target=File(stage,"asset-$id")
                    budget.copy(zip,target,8L*1024*1024)
                    candidates[id]=target
                } else if (!entry.isDirectory) {
                    // Drain with bounds as well, including ignored thumbnails.
                    budget.copy(zip,null,8L*1024*1024)
                }
                zip.closeEntry()
            }
        }
        require(manifest.isFile) { "Thiếu frames/frames-list.json" }
        val data=JSONObject(manifest.readText())
        val rows=linkedMapOf<String,JSONObject>()
        for(key in listOf("system","community","mine","shared")) {
            val list=data.optJSONArray(key) ?: continue
            for(i in 0 until list.length()) {
                val obj=list.optJSONObject(i) ?: continue
                val id=obj.optString("id")
                if(obj.optString("kind")=="booth" && validId.matches(id)) rows[id]=obj
            }
        }
        var imported=0;var generated=0;var rejected=0
        for((index,entry) in rows.entries.withIndex()) {
            currentCoroutineContext().ensureActive()
            val (id,obj)=entry
            val source=candidates[id]
            val target=File(directory,id)
            val existing=readTemplate(target)
            if(existing!=null && !existing.layoutOnly) { imported++;continue }
            if(source==null && existing?.layoutOnly==true) { generated++;continue }
            try {
                val cellsJson=obj.getJSONArray("cells")
                val cells=parseCells(cellsJson)
                if(source==null) {
                    saveLayoutOnlyTemplate(stage,target,id,cellsJson,cells,index+1)
                    generated++
                    continue
                }
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                BitmapFactory.decodeFile(source.absolutePath,bounds)
                require(bounds.outWidth==bounds.outHeight && bounds.outWidth in 960..4096)
                val bitmap=BitmapFactory.decodeFile(source.absolutePath,BitmapFactory.Options().apply{
                    inPreferredConfig=Bitmap.Config.ARGB_8888
                }) ?: error("Ảnh không hợp lệ")
                val ready=File(stage,"ready-$id").apply{mkdirs()}
                try {
                    require(bitmap.hasAlpha())
                    // A real template needs genuinely transparent pixels in every
                    // declared photo slot; RGB checkerboard thumbnails are rejected.
                    for(cell in cells) {
                        var transparent=0
                        for(y in 0 until 12)for(x in 0 until 12) {
                            val px=((cell.x+cell.w*(x+.5f)/12)*bitmap.width).toInt().coerceIn(0,bitmap.width-1)
                            val py=((cell.y+cell.h*(y+.5f)/12)*bitmap.height).toInt().coerceIn(0,bitmap.height-1)
                            if(android.graphics.Color.alpha(bitmap.getPixel(px,py))<128)transparent++
                        }
                        require(transparent>=30) { "Ô ảnh không trong suốt" }
                    }
                    // Preserve source WebP/PNG bytes (Android identifies format by content).
                    source.copyTo(File(ready,"frame.webp"),overwrite=true)
                    val thumb=Bitmap.createScaledBitmap(bitmap,320,320,true)
                    try { File(ready,"preview.webp").outputStream().use {
                        check(thumb.compress(Bitmap.CompressFormat.PNG,100,it))
                    } } finally { if(thumb!==bitmap)thumb.recycle() }
                    val meta=JSONObject().put("id",id).put("name",obj.optString("name","Mẫu Photobooth").take(100))
                        .put("cells",obj.getJSONArray("cells"))
                    File(ready,"layout.json").writeText(meta.toString())
                    if(target.exists())target.deleteRecursively()
                    check(ready.renameTo(target)) { "Không lưu được mẫu" }
                    imported++
                } finally { bitmap.recycle() }
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { rejected++ }
        }
        ImportReport(imported,generated,rejected)
    } finally { stage.deleteRecursively() }
}

private data class AlphaHole(val left: Int, val top: Int, val right: Int, val bottom: Int, val area: Int)

// Analyze a small alpha grid once at import; never inspect RGB/checkerboard
// pixels or run inference during capture. Allow slots touching one edge,
// but discard the transparent exterior surrounding the whole design.
private suspend fun detectBoothCells(bitmap: Bitmap): JSONArray {
    val n=240
    val sample=Bitmap.createScaledBitmap(bitmap,n,n,true)
    val pixels=IntArray(n*n)
    try { sample.getPixels(pixels,0,n,0,0,n,n) }
    finally { if(sample!==bitmap)sample.recycle() }
    val visited=BooleanArray(pixels.size)
    val queue=IntArray(pixels.size)
    val holes=mutableListOf<AlphaHole>()
    for(i in pixels.indices) {
        if(i%n==0)currentCoroutineContext().ensureActive()
        if(visited[i] || Color.alpha(pixels[i])>=128)continue
        var head=0;var tail=1
        queue[0]=i;visited[i]=true
        var left=n;var top=n;var right=-1;var bottom=-1
        fun add(index:Int) {
            if(!visited[index] && Color.alpha(pixels[index])<128) {
                visited[index]=true;queue[tail++]=index
            }
        }
        while(head<tail) {
            val p=queue[head++];val x=p%n;val y=p/n
            left=min(left,x);top=min(top,y);right=max(right,x);bottom=max(bottom,y)
            if(x>0)add(p-1)
            if(x<n-1)add(p+1)
            if(y>0)add(p-n)
            if(y<n-1)add(p+n)
        }
        val outside=left==0 && top==0 && right==n-1 && bottom==n-1
        if(!outside && tail>=n*n*.01f)holes.add(AlphaHole(left,top,right+1,bottom+1,tail))
    }
    val ordered=holes.sortedByDescending{it.area}
    val largest=ordered.firstOrNull()?.area ?: error("Không tìm thấy ô ảnh trong suốt")
    val significant=ordered.filter{it.area>=max(n*n*.03f,largest*.12f)}
    require(significant.size in 2..4) { "Khung cần 2–4 ô trong suốt tách biệt (tìm thấy ${significant.size})" }
    // Row-major order, with tall/irregular cells grouped by their top edge.
    val remaining=significant.sortedBy{it.top}.toMutableList()
    val cells=JSONArray()
    while(remaining.isNotEmpty()) {
        val first=remaining.first()
        val threshold=first.top+(first.bottom-first.top)/2f
        val row=remaining.filter{it.top<threshold}.sortedBy{it.left}
        for(h in row) {
            cells.put(JSONObject().put("x",h.left.toDouble()/n).put("y",h.top.toDouble()/n)
                .put("w",(h.right-h.left).toDouble()/n).put("h",(h.bottom-h.top).toDouble()/n))
        }
        remaining.removeAll(row.toSet())
    }
    return cells
}

private suspend fun importBoothImage(context: Context, uri: Uri): BoothTemplate = withContext(Dispatchers.IO) {
    val directory=root(context).apply{mkdirs()}
    val stage=File(directory,".image-"+java.util.UUID.randomUUID()).apply{check(mkdirs())}
    try {
        val source=File(stage,"frame.webp")
        val input=context.contentResolver.openInputStream(uri) ?: error("Không mở được khung ảnh")
        input.use{ZipBudget().copy(it,source,24L*1024*1024)}
        val digest=MessageDigest.getInstance("SHA-256")
        source.inputStream().use{stream->
            val buffer=ByteArray(32768)
            while(true){val count=stream.read(buffer);if(count<0)break;digest.update(buffer,0,count)}
        }
        val id="local_"+digest.digest().take(16).joinToString(""){"%02x".format(it.toInt() and 255)}
        val target=File(directory,id)
        readTemplate(target)?.let{return@withContext it}
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(source.absolutePath,bounds)
        require(bounds.outWidth==bounds.outHeight && bounds.outWidth in 480..4096) {
            "Chọn khung vuông 480–4096 px, khuyến nghị 1920×1920"
        }
        require(bounds.outMimeType in listOf("image/png","image/webp")){"Chỉ hỗ trợ PNG hoặc WebP"}
        val bitmap=BitmapFactory.decodeFile(source.absolutePath,BitmapFactory.Options().apply{
            inPreferredConfig=Bitmap.Config.ARGB_8888
        }) ?: error("Không đọc được ảnh")
        try {
            require(bitmap.hasAlpha()){"Khung phải có ô trong suốt thật"}
            val cells=detectBoothCells(bitmap)
            val thumb=Bitmap.createScaledBitmap(bitmap,320,320,true)
            try { File(stage,"preview.webp").outputStream().use{
                check(thumb.compress(Bitmap.CompressFormat.PNG,100,it))
            } } finally { if(thumb!==bitmap)thumb.recycle() }
            val name=runCatching{
                context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{
                    if(it.moveToFirst())it.getString(0) else null
                }
            }.getOrNull()?.substringBeforeLast('.')?.take(100)?.takeIf{it.isNotBlank()} ?: "Mẫu của tôi"
            File(stage,"layout.json").writeText(JSONObject().put("id",id).put("name",name)
                .put("cells",cells).toString())
            if(target.exists())target.deleteRecursively()
            check(stage.renameTo(target)){"Không lưu được mẫu"}
            checkNotNull(readTemplate(target))
        } finally { bitmap.recycle() }
    } finally { stage.deleteRecursively() }
}

@Composable
internal fun BoothTemplatePicker(selected: BoothTemplate?, onSelect: (BoothTemplate) -> Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var templates by remember { mutableStateOf<List<BoothTemplate>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try { templates=withContext(Dispatchers.IO){catalog(context)} }
        catch(e:CancellationException){throw e}
        catch(e:Exception){message=e.message ?: "Không đọc được danh mục Photobooth"}
    }
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null && !busy)scope.launch {
            busy=true;message=null
            try {
                val result=importBoothZip(context,uri)
                templates=withContext(Dispatchers.IO){catalog(context)}
                message="Có ${result.imported + result.generated} mẫu · ${result.imported} khung gốc · ${result.generated} bố cục tự dựng" +
                    if(result.rejected>0)" · ${result.rejected} không hợp lệ" else ""
            } catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.message ?: "Không nhập được ZIP"}
            finally{busy=false}
        }
    }
    val imageLauncher=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if(uris.isNotEmpty() && !busy)scope.launch {
            busy=true;message=null
            var success=0;var firstError:String?=null;var last:BoothTemplate?=null
            try {
                for(uri in uris.take(50)) {
                    try { last=importBoothImage(context,uri);success++ }
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){if(firstError==null)firstError=e.message ?: "Khung không hợp lệ"}
                }
                templates=withContext(Dispatchers.IO){catalog(context)}
                last?.let(onSelect)
                message=if(firstError==null)"Đã nhập $success mẫu"
                    else "Đã nhập $success mẫu · $firstError"
            } finally {busy=false}
        }
    }
    Text(if(templates.isEmpty()) "Mẫu Photobooth" else "Mẫu Photobooth · ${templates.size}",style=MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        OutlinedButton(enabled=!busy,onClick={launcher.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))},
            modifier=Modifier.weight(1f)){Text("Nhập ZIP")}
        OutlinedButton(enabled=!busy,onClick={imageLauncher.launch(arrayOf("image/png","image/webp"))},
            modifier=Modifier.weight(1f)){Text("Thêm khung")}
    }
    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    message?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
    if(templates.isEmpty()&&!busy) Text("Chọn ZIP hoặc PNG/WebP có 2–4 ô trong suốt.",style=MaterialTheme.typography.bodySmall)
    if(templates.isNotEmpty()) LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        items(templates,key={it.id}) { template ->
            val shape=RoundedCornerShape(8.dp)
            Column(Modifier.width(106.dp).clip(shape).border(1.dp,
                if(selected?.id==template.id)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,shape)
                .clickable(enabled=!busy){onSelect(template)}.padding(4.dp),
                horizontalAlignment=Alignment.CenterHorizontally) {
                if(template.layoutOnly) {
                    ComposeCanvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
                        drawRect(androidx.compose.ui.graphics.Color(template.paperColor))
                        template.cells.forEach{cell->
                            drawRect(androidx.compose.ui.graphics.Color(0xffa4a4a4),
                                topLeft=Offset(cell.x*size.width,cell.y*size.height),
                                size=Size(cell.w*size.width,cell.h*size.height))
                        }
                    }
                } else {
                    AsyncImage(model=remember(template.preview){ImageRequest.Builder(context).data(template.preview).size(320).build()},
                        contentDescription=template.name,modifier=Modifier.fillMaxWidth().aspectRatio(1f))
                }
                Text(template.name,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall)
                Text(if(template.layoutOnly)"${template.cells.size} ảnh · Tự dựng" else "${template.cells.size} ảnh",
                    style=MaterialTheme.typography.labelSmall, maxLines=1,
                    overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}
