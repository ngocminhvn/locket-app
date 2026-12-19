package com.locket.app.designsystem.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.locket.app.app.LocketXApplication

@Composable
fun LocketXProfileAvatar(
    avatarUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    emptySurface: Modifier = headerActionSurface(drawRim = false)
) {
    val app = LocalContext.current.applicationContext as? LocketXApplication
    val user = app?.sessionManager?.currentUser
    val name = user?.let { it.displayName.ifBlank { it.username } }.orEmpty()
    Box(modifier.size(46.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalAvatarFallbackBackground provides null) {
            AvatarAsyncImage(
                avatarUrl, "Hồ sơ", Modifier.fillMaxSize(), name = name, uid = user?.uid.orEmpty(),
                emptyAvatar = {
                    Box(Modifier.fillMaxSize().then(emptySurface)
                        .semantics { contentDescription = "Hồ sơ" }
                        .avatarInitials(name, Color.Transparent, drawRing = false))
                }
            )
        }
    }
}
