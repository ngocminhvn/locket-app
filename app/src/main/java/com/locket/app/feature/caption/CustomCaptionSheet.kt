package com.locket.app.feature.caption

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.locket.app.designsystem.components.LocketXInputField
import com.locket.app.feature.moment.MomentOverlayPill
import com.locket.app.core.model.CaptionOverlays

private val captionHex = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")

internal enum class CaptionBackground(val label: String, val colorCount: Int) {
    TRANSPARENT("Trong suốt", 0), FROSTED("Nền mờ", 0), SOLID("Đơn sắc", 1),
    GRADIENT_TWO("Gradient 2 màu", 2), GRADIENT_THREE("Gradient 3 màu", 3)
}

internal data class CustomCaption(
    val text: String = "",
    val foreground: String = "#FFFFFF",
    val background: CaptionBackground = CaptionBackground.FROSTED,
    val colors: List<String> = listOf("#6B21A8", "#BE185D", "#1D4ED8")
) {
    val valid: Boolean get() = text.isNotBlank() && foreground.matches(captionHex) &&
        colors.size >= background.colorCount && colors.take(background.colorCount).all { it.matches(captionHex) }

    fun overlay() = CaptionOverlays.make(
        "standard", text.trim(), textColor = foreground, maxLines = 4,
        colors = when (background) {
            CaptionBackground.TRANSPARENT -> listOf("#00000000")
            else -> colors.take(background.colorCount)
        },
        blur = if (background == CaptionBackground.FROSTED) "ultra_thin" else null
    )
}

private data class CustomTemplate(val id: String, val caption: CustomCaption)

private fun readTemplates(raw: String?): List<CustomTemplate> {
    val array = runCatching { JSONArray(raw ?: "[]") }.getOrElse { return emptyList() }
    return (0 until array.length()).mapNotNull { index ->
        runCatching {
            val obj = array.getJSONObject(index)
            val colors = obj.getJSONArray("colors")
            val caption = CustomCaption(
                obj.getString("text"), obj.getString("foreground"),
                CaptionBackground.valueOf(obj.getString("background")),
                List(3) { colors.getString(it) }
            )
            CustomTemplate(obj.getString("id"), caption).takeIf { caption.valid }
        }.getOrNull()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomCaptionSheet(
    account: String, initial: CustomCaption?, onDismiss: () -> Unit, onZodiac: () -> Unit, onSelect: (CustomCaption) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("caption_library", Context.MODE_PRIVATE) }
    val key = "templates:$account"
    var templates by remember(account) { mutableStateOf(readTemplates(prefs.getString(key, null))) }
    var draft by remember(initial, account) { mutableStateOf(initial ?: CustomCaption()) }
    var selectedId by remember(initial, account) { mutableStateOf(templates.firstOrNull { it.caption == initial }?.id) }
    var showTemplates by remember { mutableStateOf(false) }
    var showBackgrounds by remember { mutableStateOf(false) }

    fun persist(updated: List<CustomTemplate>) {
        templates = updated
        val json = JSONArray()
        for ((id, caption) in updated) {
            json.put(JSONObject().put("id", id).put("text", caption.text)
                .put("foreground", caption.foreground).put("background", caption.background.name)
                .put("colors", JSONArray(caption.colors)))
        }
        prefs.edit().putString(key, json.toString()).apply()
    }

    CaptionPickerSheet(onDismiss) { close ->
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Chú thích tùy chỉnh", style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    TextButton(onClick = { showTemplates = true }, enabled = templates.isNotEmpty()) { Text("Mẫu đã lưu") }
                    DropdownMenu(expanded = showTemplates, onDismissRequest = { showTemplates = false }) {
                        templates.forEach { template ->
                            DropdownMenuItem(text = { Text(template.caption.text, maxLines = 1) }, onClick = {
                                draft = template.caption
                                selectedId = template.id
                                showTemplates = false
                            })
                        }
                    }
                }
                if (selectedId != null) {
                    TextButton(onClick = { selectedId = null; draft = CustomCaption() }) { Text("Mẫu mới") }
                    TextButton(onClick = {
                        persist(templates.filterNot { it.id == selectedId })
                        selectedId = null
                    }) { Text("Xóa mẫu") }
                }
            }
            TextButton(onClick = { close { onZodiac() } }) { Text("Cung hoàng đạo") }
            LocketXInputField(draft.text, { draft = draft.copy(text = it.take(200)) },
                singleLine = false, label = { Text("Nội dung") })
            LocketXInputField(draft.foreground, { draft = draft.copy(foreground = it.take(9)) },
                label = { Text("Màu chữ · #RRGGBB hoặc #RRGGBBAA") })
            Box {
                TextButton(onClick = { showBackgrounds = true }) { Text("Nền · ${draft.background.label}") }
                DropdownMenu(expanded = showBackgrounds, onDismissRequest = { showBackgrounds = false }) {
                    CaptionBackground.entries.forEach { choice ->
                        DropdownMenuItem(text = { Text(choice.label) }, onClick = {
                            draft = draft.copy(background = choice)
                            showBackgrounds = false
                        })
                    }
                }
            }
            repeat(draft.background.colorCount) { index ->
                LocketXInputField(draft.colors[index], { color ->
                    draft = draft.copy(colors = draft.colors.toMutableList().apply { set(index, color.take(9)) })
                }, label = { Text("Màu nền ${index + 1} · #RRGGBB hoặc #RRGGBBAA") })
            }
            if (draft.valid) {
                Box(Modifier.fillMaxWidth().heightIn(min = 68.dp)
                    .background(Color(0xFF50505B), RoundedCornerShape(16.dp)).padding(8.dp), contentAlignment = Alignment.Center) {
                    MomentOverlayPill(CaptionOverlays.decode(draft.overlay()), draft.text)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(enabled = draft.valid, onClick = {
                    val id = selectedId ?: UUID.randomUUID().toString()
                    val template = CustomTemplate(id, draft.copy(text = draft.text.trim()))
                    persist(if (selectedId == null) templates + template else templates.map { if (it.id == id) template else it })
                    selectedId = id
                }) { Text(if (selectedId == null) "Lưu mẫu" else "Cập nhật mẫu") }
                Button(enabled = draft.valid, onClick = { val selected = draft; close { onSelect(selected) } }) { Text("Dùng chú thích") }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
