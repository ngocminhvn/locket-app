package com.locket.app.feature.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalConfiguration
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.components.FailureDetails
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.core.media.PhotoRequestPurpose
import com.locket.app.core.media.photoRequest
import com.locket.app.feature.moment.MomentCaption

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GroupMessageBubble(
    moment: Moment?,
    text: String,
    own: Boolean,
    background: Color,
    modifier: Modifier,
    onLongClick: () -> Unit
) {
    if (moment == null || moment.thumbnailUrl.isBlank()) {
        ChatMessageContent(text, own, if (own) Color.White else background, modifier, onLongClick, compactStyle = true)
        return
    }
    // The original group attachment is half the viewport, not a full-size
    // direct-chat reply. Keep its square shape and allow narrow screens to fit it.
    val cardWidth = (LocalConfiguration.current.screenWidthDp * 0.50f).dp.coerceAtMost(240.dp)
    val context = LocalContext.current
    Column(modifier.widthIn(max = 260.dp), horizontalAlignment = if (own) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BoxWithConstraints(Modifier.widthIn(max = cardWidth).fillMaxWidth().aspectRatio(1f)
            .clip(RoundedCornerShape(28.dp)).background(background)
            .combinedClickable(interactionSource = null, indication = null, onClick = {}, onLongClick = onLongClick)) {
            val imagePx = constraints.maxWidth.takeIf { constraints.hasBoundedWidth }
                ?: context.resources.displayMetrics.widthPixels
            val request = remember(context, moment.thumbnailUrl, imagePx) {
                photoRequest(context, moment.thumbnailUrl, imagePx, PhotoRequestPurpose.Ui).build()
            }
            MediaAsyncImage(
                request,
                moment.userName.takeIf { it.isNotBlank() }?.let { "Khoảnh khắc của $it" } ?: "Khoảnh khắc",
                Modifier.matchParentSize(), contentScale = ContentScale.Crop, fadeFirstLoad = false
            )
            MomentCaption(moment, Modifier.align(Alignment.BottomCenter).padding(10.dp), compactGroupCard = true)
        }
        if (text.isNotBlank()) ChatMessageContent(text, own, if (own) Color.White else background,
            Modifier, onLongClick, compactStyle = true)
    }
}

@Composable
internal fun SocialStatus(loading: Boolean, error: String?, empty: Boolean, emptyText: String) {
    if (loading) Spacer(Modifier.height(40.dp))
    else if (error != null) com.locket.app.designsystem.components.FailureDetails(error, color = MaterialTheme.colorScheme.error)
    else if (empty) Text(emptyText)
}
