package com.locket.app.designsystem.components

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wexpa.liquidglass.glassEffect
import com.wexpa.liquidglass.GlassOverlay
import com.locket.app.designsystem.glass.LocketXGlassTabBar
import com.locket.app.designsystem.glass.LocketXNavigationGlassTheme
import com.locket.app.designsystem.glass.rememberLocketXSideNavigationGlass
import com.locket.app.designsystem.icons.ReferenceGlyph
import com.locket.app.designsystem.icons.ReferenceIcon
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.LocketXOnYellow
import com.locket.app.designsystem.theme.LocketXTextWhite
import com.locket.app.designsystem.theme.LocketXYellow

@Composable
fun LocketXBottomBar(
    currentScreen: String,
    onNavigate: (String) -> Unit
) {
    com.locket.app.designsystem.glass.LocketXNavigationGlassTheme(background = LocketXBlack) {
        FeedBottomBar(
            onGridClick = {},
            onHistoryClick = { onNavigate("history") },
            onShutterClick = { onNavigate("camera") },
            onChatClick = { onNavigate("chat") },
            onShareClick = {},
            currentScreen = currentScreen,
            showSideActions = false
        )
    }
}

// Side actions are drawn in the library overlay itself: the ordinary
// glassEffect portal ignores ancestor alpha and clips transformed bounds.
// Reserve padding around the 54 dp surface for its rim/shadow during fade.
@Composable
internal fun BottomSideAction(
    visible: Boolean,
    followingPager: Boolean,
    progress: () -> Float,
    content: @Composable () -> Unit
) {
    val visibility = animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(if (followingPager) 0 else 150),
        label = "bottomSideAction"
    )
    val stillVisible by remember(visibility) {
        derivedStateOf { visibility.value > 0f }
    }
    if (visible || stillVisible) {
        Box(
            modifier = Modifier.size(70.dp).locketXHeaderTransition {
                visibility.value * progress().coerceIn(0f, 1f)
            },
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(54.dp), contentAlignment = Alignment.Center) { content() }
        }
    }
}

@Composable
fun FeedBottomBar(
    onGridClick: () -> Unit,
    onHistoryClick: () -> Unit,
    onShutterClick: () -> Unit,
    onChatClick: () -> Unit,
    onShareClick: () -> Unit,
    currentScreen: String = "camera",
    showSideActions: Boolean = true,
    unreadConversations: Int = 0,
    newMoments: Int = 0,
    showNewChatAction: Boolean = false,
    onNewChatClick: () -> Unit = {},
    sideTransitionProgress: () -> Float = { 1f },
    chatSideTransitionProgress: () -> Float = sideTransitionProgress,
    sideActionsEnabled: Boolean = true,
    ambientBase: Color? = null,
    sideActionsFollowingPager: Boolean = false,
    strongAmbientTint: Boolean = false
) {
    val sideGlass = rememberLocketXSideNavigationGlass(ambientBase, strongAmbientTint)
    val inactive = Color.White.copy(alpha = 0.52f)
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(Modifier.size(54.dp))
        // Same Calm selector/held lens and release-to-select gesture as TKB SV.
        // The upstream bar owns touch dispatch; its items must not add IconButtons.
        val selected = when (currentScreen) { "history" -> 0; "chat" -> 2; else -> 1 }
        val selectTab: (Int) -> Unit = { index ->
            when (index) {
                0 -> onHistoryClick()
                1 -> onShutterClick()
                2 -> onChatClick()
                else -> Unit
            }
        }
        LocketXGlassTabBar(
            itemCount = 3,
            selectedIndex = selected,
            onSelected = selectTab,
            modifier = Modifier.weight(1f),
            ambientBase = ambientBase,
            strongAmbientTint = strongAmbientTint,
            cameraChrome = currentScreen == "camera" && !strongAmbientTint
        ) { index, isSelected ->
            val tint = if (isSelected) LocketXTextWhite else inactive
            val label = when (index) {
                0 -> "Kỷ niệm"
                1 -> "Trang chủ"
                else -> "Trò chuyện"
            }
            val countDescription = when {
                index == 1 && newMoments > 0 -> ", $newMoments khoảnh khắc mới"
                index == 2 && unreadConversations > 0 -> ", $unreadConversations cuộc trò chuyện chưa đọc"
                else -> ""
            }
            Box(
                Modifier.size(48.dp).clearAndSetSemantics {
                    role = Role.Tab
                    this.selected = isSelected
                    contentDescription = label + countDescription
                    onClick {
                        selectTab(index)
                        true
                    }
                },
                contentAlignment = Alignment.Center
            ) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    when (index) {
                        0 -> ReferenceIcon(ReferenceGlyph.Calendar, null, tint, Modifier.size(24.dp))
                        1 -> {
                            ReferenceIcon(ReferenceGlyph.Home, null, tint, Modifier.size(25.dp))
                            NavigationCountBadge(newMoments, Modifier.align(Alignment.TopEnd))
                        }
                        2 -> {
                            ReferenceIcon(ReferenceGlyph.Chat, null, tint, Modifier.size(25.dp))
                            NavigationCountBadge(unreadConversations, Modifier.align(Alignment.TopEnd))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.size(54.dp))
    }
    // The side surfaces must be composed inside the overlay, not registered
    // as ordinary glassEffect entries in the recorded backdrop. This makes
    // their actual drawing inherit the header transition. Only the two
    // side hit targets are present; the central tab bar remains untouched.
    val chatActionVisible = showNewChatAction && !showSideActions
    GlassOverlay {
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .navigationBarsPadding().padding(horizontal = 12.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(70.dp), contentAlignment = Alignment.Center) {
                BottomSideAction(showSideActions, sideActionsFollowingPager, sideTransitionProgress) {
                    IconButton(onClick = onGridClick, enabled = sideActionsEnabled && showSideActions,
                        modifier = Modifier.fillMaxSize().glassEffect(sideGlass, CircleShape)) {
                        Icon(Icons.Outlined.GridView, "Lưới", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                }
            }
            Box(Modifier.size(70.dp), contentAlignment = Alignment.Center) {
                BottomSideAction(showSideActions, sideActionsFollowingPager, sideTransitionProgress) {
                    IconButton(onClick = onShareClick, enabled = sideActionsEnabled && showSideActions,
                        modifier = Modifier.fillMaxSize().glassEffect(sideGlass, CircleShape)) {
                        Icon(Icons.Default.Share, "Chia sẻ", tint = Color.White, modifier = Modifier.size(25.dp))
                    }
                }
                BottomSideAction(chatActionVisible, sideActionsFollowingPager, chatSideTransitionProgress) {
                    FloatingActionButton(
                        onClick = { if (sideActionsEnabled && chatActionVisible) onNewChatClick() },
                        containerColor = LocketXYellow,
                        contentColor = LocketXOnYellow,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Icon(Icons.Default.Edit, "Tin nhắn mới", tint = Color.Black, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
    }

}

@Composable
internal fun NavigationCountBadge(count: Int, modifier: Modifier = Modifier) {
    if (count <= 0) return
    Box(modifier.height(17.dp).widthIn(min = 17.dp)
        .clip(CircleShape).background(LocketXYellow).padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center) {
        Text(if (count > 99) "99+" else count.toString(), color = LocketXOnYellow,
            fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            style = androidx.compose.ui.text.TextStyle(lineHeight = 12.sp))
    }
}
