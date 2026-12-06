package com.locket.app.ui.screens

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Keep the last real frame visible; the blur is a display effect, never part of the upload. */
@Composable
internal fun DevelopingMediaOverlay(
    active: Boolean,
    bitmap: Bitmap?,
    modifier: Modifier = Modifier,
    label: String? = null,
    blurFrame: Boolean = true
) {
    // Short operations need no loading badge. Never delay the completed result.
    var showBadge by remember { mutableStateOf(false) }
    LaunchedEffect(active, label) {
        showBadge = false
        if (active && label != null) {
            delay(120)
            showBadge = true
        }
    }
    // The fallback image is retained by the caller until the finished image is
    // ready. Keep it mounted during the exit fade, instead of flashing black.
    AnimatedVisibility(active, modifier = modifier, enter = fadeIn(tween(90)), exit = fadeOut(tween(160))) {
        Box(Modifier.fillMaxSize()) {
            if (bitmap != null && blurFrame) {
                Image(remember(bitmap) { bitmap.asImageBitmap() }, null,
                    Modifier.matchParentSize().blur(16.dp), contentScale = ContentScale.Crop)
            }
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = if (blurFrame) .22f else .16f)))
            if (showBadge && label != null) {
                Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)
                    .background(Color.Black.copy(alpha = .52f), CircleShape)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(12.dp), color = Color.White, strokeWidth = 1.5.dp)
                    Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}
