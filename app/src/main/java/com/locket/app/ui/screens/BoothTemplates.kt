package com.locket.app.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
    val frame: File, val preview: File)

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
    require(frame.isFile && preview.isFile)
    BoothTemplate(id,meta.getString("name"),parseCells(meta.getJSONArray("cells")),frame,preview)
}.getOrNull()

private fun catalog(context: Context): List<BoothTemplate> =
    root(context).listFiles()?.filter { it.isDirectory && validId.matches(it.name) }
        ?.mapNotNull(::readTemplate)?.sortedBy { it.name.lowercase() }.orEmpty()

private data class ImportReport(val imported: Int, val missing: Int, val rejected: Int)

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
        var imported=0;var missing=0;var rejected=0
        for((id,obj) in rows) {
            currentCoroutineContext().ensureActive()
            val source=candidates[id]
            if(source==null) { missing++;continue }
            val target=File(directory,id)
            if(readTemplate(target)!=null) { imported++;continue }
            try {
                val cells=parseCells(obj.getJSONArray("cells"))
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
        ImportReport(imported,missing,rejected)
    } finally { stage.deleteRecursively() }
}

@Composable
internal fun BoothTemplatePicker(selected: BoothTemplate?, onSelect: (BoothTemplate) -> Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var templates by remember { mutableStateOf<List<BoothTemplate>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { templates=withContext(Dispatchers.IO){catalog(context)} }
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null && !busy)scope.launch {
            busy=true;message=null
            try {
                val result=importBoothZip(context,uri)
                templates=withContext(Dispatchers.IO){catalog(context)}
                message="Có ${result.imported} mẫu hợp lệ · ${result.missing} thiếu khung gốc · ${result.rejected} không hợp lệ"
            } catch(e:CancellationException){throw e}
            catch(e:Exception){message=e.message ?: "Không nhập được ZIP"}
            finally{busy=false}
        }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.SpaceBetween) {
        Text("Mẫu Photobooth",style=MaterialTheme.typography.titleSmall)
        TextButton(enabled=!busy,onClick={launcher.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))}){Text("Nhập ZIP")}
    }
    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    message?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
    if(templates.isEmpty()&&!busy) Text("Nhập bộ mẫu có khung trong suốt và tọa độ ô ảnh.",style=MaterialTheme.typography.bodySmall)
    if(templates.isNotEmpty()) LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        items(templates,key={it.id}) { template ->
            val shape=RoundedCornerShape(8.dp)
            Column(Modifier.width(106.dp).clip(shape).border(1.dp,
                if(selected?.id==template.id)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,shape)
                .clickable(enabled=!busy){onSelect(template)}.padding(4.dp),
                horizontalAlignment=Alignment.CenterHorizontally) {
                AsyncImage(model=remember(template.preview){ImageRequest.Builder(context).data(template.preview).size(320).build()},
                    contentDescription=template.name,modifier=Modifier.fillMaxWidth().aspectRatio(1f))
                Text(template.name,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall)
                Text("${template.cells.size} ảnh",style=MaterialTheme.typography.labelSmall)
            }
        }
    }
}
