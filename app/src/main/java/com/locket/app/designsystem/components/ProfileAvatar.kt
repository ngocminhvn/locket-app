package com.locket.app.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import com.locket.app.app.LocketXApplication
import com.locket.app.designsystem.theme.LocketXAvatarBg

@Composable
fun LocketXProfileAvatar(avatarUrl: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as? com.locket.app.app.LocketXApplication
    val user = app?.sessionManager?.currentUser
    Box(modifier.size(46.dp).clip(CircleShape).background(LocketXAvatarBg)
        .clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        // Match Profile's neutral initials even when the header inherits the ambient palette.
        CompositionLocalProvider(LocalAvatarFallbackBackground provides null) {
            AvatarAsyncImage(
                avatarUrl, "Hồ sơ", Modifier.fillMaxSize(),
                name = user?.let { it.displayName.ifBlank { it.username } }.orEmpty(),
                uid = user?.uid.orEmpty()
            )
        }
    }
}
