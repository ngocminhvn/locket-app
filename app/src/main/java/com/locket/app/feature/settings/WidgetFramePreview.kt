package com.locket.app.feature.settings

import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.locket.app.designsystem.motion.locketXSelectionBorder
import com.locket.app.integration.widget.WidgetFrameRenderer

@Composable
internal fun WidgetFramePreview(frame: Int, cornerRadius: androidx.compose.ui.unit.Dp, description: String?,
    settings: WidgetFrameRenderer.Settings, photo: android.graphics.Bitmap?) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val sidePx = with(density) { minOf(maxWidth, maxHeight).toPx() }
        val radiusPx = with(density) { cornerRadius.toPx() }
        if (sidePx > 0f) {
            val bitmap = remember(frame, sidePx, radiusPx, settings, photo) {
                WidgetFrameRenderer.render(frame, sidePx, radiusPx, settings, photo).asImageBitmap()
            }
            Image(bitmap, description, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        }
    }
}

@Composable
internal fun FrameColorOptions(selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().then(Modifier.horizontalScroll(rememberScrollState())),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        WidgetFrameRenderer.swatches.forEach { color ->
            Box(Modifier.size(30.dp).clip(CircleShape).background(Color(color))
                .locketXSelectionBorder(color == selected, CircleShape, Color.White, Color.White, 3.dp, 1.dp)
                .clickable { onSelect(color) })
        }
    }
}
