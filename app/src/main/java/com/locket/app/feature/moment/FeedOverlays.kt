package com.locket.app.feature.moment


import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.app.LocketXApplication
import com.locket.app.core.model.Friend
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.components.LocalAvatarFallbackBackground
import com.locket.app.designsystem.motion.LocketXMicroMotion
import com.locket.app.designsystem.motion.locketXSelectionPresence
import com.locket.app.designsystem.motion.rememberLocketXSelection
import com.locket.app.designsystem.theme.LocketXYellow
import com.locket.app.designsystem.theme.ambientOverlayColor
import com.locket.app.feature.profile.profileTextStyle

@Composable
internal fun BoxScope.FeedFriendPopup(modifier: Modifier, friends: List<Friend>, selectedFriend: Friend?,
    onSelectFriend: (Friend?) -> Unit, onDismiss: () -> Unit, ambientBase: Color? = null,
    visible: Boolean = true) {
    val base = ambientBase ?: LocalAvatarFallbackBackground.current
    val popupBackground = ambientOverlayColor(base, Color(0xF2333331), 0.10f)
    val avatarSurface = popupBackground.takeIf { base != null }
    val avatarBackground = ambientOverlayColor(base, Color(0xFF50504D), 0.20f)
    val scrimInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.matchParentSize(),
        enter = fadeIn(tween(LocketXMicroMotion.POPUP_ENTER_MS)),
        exit = fadeOut(tween(LocketXMicroMotion.POPUP_EXIT_MS))
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.40f))
            .clickable(interactionSource = scrimInteraction, indication = null) { if (visible) onDismiss() })
    }
    androidx.activity.compose.BackHandler(enabled = visible) { onDismiss() }
    AnimatedVisibility(
        visible = visible,
        modifier = modifier.fillMaxWidth(0.74f),
        enter = fadeIn(tween(LocketXMicroMotion.POPUP_ENTER_MS)) + scaleIn(
            animationSpec = tween(LocketXMicroMotion.POPUP_ENTER_MS, easing = LinearOutSlowInEasing),
            initialScale = 0.25f, transformOrigin = TransformOrigin(0.5f, 0f)
        ),
        exit = fadeOut(tween(LocketXMicroMotion.POPUP_EXIT_MS)) + scaleOut(
            animationSpec = tween(LocketXMicroMotion.POPUP_EXIT_MS, easing = FastOutLinearInEasing),
            targetScale = 0.25f, transformOrigin = TransformOrigin(0.5f, 0f)
        )
    ) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 302.dp)
            .clip(RoundedCornerShape(24.dp)).background(popupBackground)) {
            item {
                FilterFriendRow(null, selectedFriend == null, avatarBackground, avatarSurface) {
                    if (visible) { onSelectFriend(null); onDismiss() }
                }
            }
            items(friends, key = { it.uid }) { friend ->
                HorizontalDivider(color = Color.Black.copy(alpha = 0.25f), thickness = 0.5.dp)
                FilterFriendRow(friend, selectedFriend?.uid == friend.uid, avatarBackground, avatarSurface) {
                    if (visible) { onSelectFriend(friend); onDismiss() }
                }
            }
        }
    }
}

@Composable
private fun FilterFriendRow(friend: Friend?, selected: Boolean, avatarBackground: Color, avatarSurface: Color?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 55.dp).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(CircleShape).background(avatarBackground), contentAlignment = Alignment.Center) {
            if (friend != null) {
                val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as? com.locket.app.app.LocketXApplication
                val own = app?.sessionManager?.currentUser?.takeIf { it.uid == friend.uid }
                val name = own?.let { it.displayName.ifBlank { it.username } }
                    ?: friend.displayName.ifBlank { friend.username }
                AvatarAsyncImage(friend.avatarUrl, null, Modifier.fillMaxSize(), name = name, uid = friend.uid, avatarSurface = avatarSurface)
            } else Icon(Icons.Default.People, null, tint = Color.LightGray, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(friend?.displayName?.ifBlank { friend.username } ?: "Tất cả bạn bè", color = Color.White,
            modifier = Modifier.weight(1f), style = profileTextStyle(16.sp, 20.sp, FontWeight.Bold), maxLines = 1)
        val check = rememberLocketXSelection(selected)
        val chevron = rememberLocketXSelection(!selected)
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.ChevronRight, null, tint = Color.LightGray,
                modifier = Modifier.locketXSelectionPresence(chevron))
            Icon(Icons.Default.Check, null, tint = LocketXYellow,
                modifier = Modifier.locketXSelectionPresence(check))
        }
    }
}
