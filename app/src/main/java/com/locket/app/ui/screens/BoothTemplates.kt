package com.locket.app.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal data class BoothTemplate(val id:String,val name:String,val cells:List<BoothCell>) {
    val assetPath get() = "photobooth/frames/$id.webp"
    fun decode(context:Context,sample:Int=1):Bitmap =
        context.assets.open(assetPath).use {
            BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply {
                inSampleSize=sample
                inPreferredConfig=Bitmap.Config.ARGB_8888
            })
        } ?: error("Không đọc được khung Photobooth")
}

private fun builtinCatalog(context:Context):List<BoothTemplate> {
    val data=JSONArray(context.assets.open("photobooth/catalog.json").bufferedReader().use{it.readText()})
    val available=context.assets.list("photobooth/frames")?.toSet().orEmpty()
    return List(data.length()) { index ->
        val row=data.getJSONObject(index)
        val id=row.getString("id")
        require(id.matches(Regex("f_[a-f0-9]{24}")))
        val cells=row.getJSONArray("cells")
        require(cells.length() in 2..4)
        BoothTemplate(id,row.getString("name"),List(cells.length()){ i ->
            val c=cells.getJSONObject(i)
            val x=c.getDouble("x").toFloat();val y=c.getDouble("y").toFloat()
            val w=c.getDouble("w").toFloat();val h=c.getDouble("h").toFloat()
            require(x>=0f && y>=0f && w>0f && h>0f && x+w<=1.001f && y+h<=1.001f)
            BoothCell(i,x,y,w.coerceAtMost(1f-x),h.coerceAtMost(1f-y))
        })
    }.filter { "${it.id}.webp" in available }
}

@Composable
internal fun BoothTemplatePicker(selected:BoothTemplate?,onSelect:(BoothTemplate?)->Unit) {
    val context=LocalContext.current
    var templates by remember { mutableStateOf<List<BoothTemplate>?>(null) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try { templates=withContext(Dispatchers.IO){builtinCatalog(context)} }
        catch(e:CancellationException){throw e}
        catch(_:Exception){error=true;templates=emptyList()}
    }
    Text("Photobooth",style=MaterialTheme.typography.titleMedium,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold)
    val shape=RoundedCornerShape(10.dp)
    LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        item(key="normal") {
            Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.width(80.dp)
                .clickable{onSelect(null)}) {
                Box(Modifier.size(80.dp).clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(if(selected==null)2.dp else 1.dp,
                        if(selected==null)com.locket.app.ui.theme.LocketYellow else MaterialTheme.colorScheme.outlineVariant,shape),
                    contentAlignment=Alignment.Center) {
                    Icon(Icons.Default.Block,contentDescription="Không dùng khung",modifier=Modifier.size(30.dp))
                }
                Text("Không",style=MaterialTheme.typography.labelSmall)
            }
        }
        items(templates.orEmpty(),key={it.id}) { frame ->
            Column(horizontalAlignment=Alignment.CenterHorizontally,
                modifier=Modifier.width(80.dp).clickable{onSelect(frame)}) {
                Box(Modifier.size(80.dp).clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(if(selected?.id==frame.id)2.dp else 1.dp,
                        if(selected?.id==frame.id)com.locket.app.ui.theme.LocketYellow else MaterialTheme.colorScheme.outlineVariant,shape)) {
                    AsyncImage(model=remember(frame.id){
                        ImageRequest.Builder(context).data("file:///android_asset/"+frame.assetPath).size(192).build()
                    },contentDescription=frame.name,modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                }
                Text("${frame.cells.size} ảnh",style=MaterialTheme.typography.labelSmall)
            }
        }
    }
    if(templates==null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if(error || templates?.size!=15) Text("Thiếu dữ liệu khung trong bản cài đặt.",style=MaterialTheme.typography.bodySmall,
        color=MaterialTheme.colorScheme.error)
}
