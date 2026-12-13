package com.locket.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.ui.theme.*
import com.wexpa.liquidglass.glassEffect
import com.locket.app.ui.glass.LocketGlassTabBar
import com.locket.app.ui.glass.rememberLocketSideNavigationGlass

@Composable
fun ShutterButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.90f else 1.0f,
        animationSpec = androidx.compose.animation.core.tween(120),
        label = "shutterScale"
    )

    Box(
        modifier = modifier
            .size(86.dp)
            .scale(scale)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        // Outer Yellow Ring
        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(width = 4.5.dp, color = LocketYellow, shape = CircleShape)
        )
        // Inner White Shutter
        Box(
            modifier = Modifier
                .size(70.dp)
                .background(color = Color.White, shape = CircleShape)
        )
    }
}

// Shape-changing chrome follows the reference video: fade and 85–100% scale.
// Icon-only swaps use alpha at fixed dimensions instead.
private const val ChromeMinScale = 0.85f
private fun chromeScale(progress: Float) = ChromeMinScale + (1f - ChromeMinScale) * progress

internal fun Modifier.locketIconFadeThrough(progress: () -> Float): Modifier = graphicsLayer {
    alpha = progress().coerceIn(0f, 1f)
}

internal fun Modifier.locketHeaderTransition(progress: () -> Float): Modifier = graphicsLayer {
    val visible = progress().coerceIn(0f, 1f)
    alpha = visible
    scaleX = chromeScale(visible)
    scaleY = scaleX
}

/** Standalone back action; the caller owns its position and navigation. */
@Composable
fun LocketBackButton(
    onClick: () -> Unit,
    adaptiveBackground: Boolean = true,
    containerProgress: () -> Float = { 1f },
    iconProgress: () -> Float = { 1f },
    ambientBase: Color? = null
) {
    LocketLeadingAction(onClick, adaptiveBackground, containerProgress, iconProgress, ambientBase) {
        Icon(Icons.Default.ArrowBack, "Quay lại", tint = Color.White, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun LocketLeadingAction(
    onClick: () -> Unit,
    adaptiveBackground: Boolean,
    containerProgress: () -> Float,
    iconProgress: () -> Float,
    ambientBase: Color? = null,
    icon: @Composable () -> Unit
) {
    Box(
        modifier = Modifier.size(46.dp)
            .locketHeaderTransition(containerProgress)
            .then(if (adaptiveBackground) Modifier.clip(CircleShape).background(ambientOverlayColor(ambientBase, Color.White, 0.70f).copy(alpha = 0.10f))
                else Modifier.clip(CircleShape).background(Color(0xFF292823)).border(0.8.dp, Color(0xFF45433D), CircleShape))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.size(26.dp).locketIconFadeThrough(iconProgress), contentAlignment = Alignment.Center) {
            icon()
        }
    }
}

@Composable
fun LocketTopBar(
    title: String = "Bạn bè",
    showDropdownArrow: Boolean = false,
    avatarUrl: String = "",
    onSpeakerClick: () -> Unit = {},
    onTitleClick: () -> Unit = {},
    onAvatarClick: () -> Unit = {},
    dropdownExpanded: Boolean = false,
    adaptiveBackground: Boolean = false,
    showAvatar: Boolean = true,
    transitionProgress: () -> Float = { 1f },
    onLeadingBack: (() -> Unit)? = null,
    leadingContainerProgress: () -> Float = transitionProgress,
    leadingIconProgress: () -> Float = { 1f },
    showLeadingAction: Boolean = true,
    plainTitle: Boolean = false,
    ambientBase: Color? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Grid has Back; camera and moment viewing share the Rollcall action.
        if (!showLeadingAction) {
            Spacer(Modifier.size(46.dp))
        } else if (onLeadingBack != null) {
            LocketBackButton(
                onClick = onLeadingBack,
                adaptiveBackground = adaptiveBackground,
                containerProgress = leadingContainerProgress,
                iconProgress = leadingIconProgress,
                ambientBase = ambientBase
            )
        } else {
            LocketLeadingAction(onSpeakerClick, adaptiveBackground, leadingContainerProgress, leadingIconProgress, ambientBase) {
                ReferenceIcon(ReferenceGlyph.Horn, "Rollcall", Color.White, Modifier.fillMaxSize())
            }
        }

        // Equal side slots keep the center title stable, including long names.
        Box(Modifier.weight(1f).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .height(46.dp)
                .locketHeaderTransition(transitionProgress)
                .then(if (plainTitle) Modifier.clip(CircleShape)
                    else if (adaptiveBackground) Modifier.clip(CircleShape).background(ambientOverlayColor(ambientBase, Color.White, 0.70f).copy(alpha = 0.10f))
                    else Modifier.clip(CircleShape).background(Color(0xFF292823)).border(0.8.dp, Color(0xFF45433D), CircleShape))
                .clickable(onClick = onTitleClick)
                .padding(horizontal = if (plainTitle) 4.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!showDropdownArrow) {
                ReferenceIcon(ReferenceGlyph.People, null, Color.White, Modifier.size(24.dp))
            }
            Text(
                text = title,
                color = Color.White,
                fontSize = if (plainTitle) 21.sp else 18.sp,
                fontWeight = FontWeight.Bold,
                autoSize = compactLabelSize(if (plainTitle) 21.sp else 18.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (showDropdownArrow) {
                AnimatedContent(
                    targetState = dropdownExpanded,
                    modifier = Modifier.size(20.dp),
                    transitionSpec = { fadeIn(tween(90, delayMillis = 90)) togetherWith fadeOut(tween(90)) },
                    contentAlignment = Alignment.Center,
                    label = "friendFilterArrow"
                ) { expanded ->
                    Icon(
                        imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        }
        if (showAvatar) LocketProfileAvatar(avatarUrl, onAvatarClick)
        else Spacer(Modifier.size(46.dp))
    }
}

@Composable
fun LocketProfileAvatar(avatarUrl: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as? com.locket.app.LocketApplication
    val user = app?.sessionManager?.currentUser
    Box(modifier.size(46.dp).clip(CircleShape).background(LocketAvatarBg)
        .clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        AvatarAsyncImage(avatarUrl, "Hồ sơ", Modifier.fillMaxSize(), name = user?.let { it.displayName.ifBlank { it.username } }.orEmpty(), uid = user?.uid.orEmpty())
    }
}

@Composable
fun LocketBottomBar(
    currentScreen: String,
    onNavigate: (String) -> Unit
) {
    com.locket.app.ui.glass.LocketNavigationGlassTheme(background = LocketBlack) {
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

// Fixed geometry for side actions. Use the pager's progress during swipes;
// use a short timed transition for direct route changes (e.g. feed <-> grid).
private enum class SideAction { None, Grid, Share, NewChat }

@Composable
private fun BottomSideActionSlot(
    action: SideAction,
    progress: (SideAction) -> Float,
    content: @Composable (SideAction) -> Unit
) {
    Box(
        // Keep layout bounds fixed. Transform and clip the actual action
        // together, rather than clipping an independently scaled glass layer.
        modifier = Modifier.size(54.dp),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = action,
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
            transitionSpec = {
                // During a swipe the position-driven alpha above is the
                // animation and the action flips while alpha is near zero,
                // so swap instantly. A timed fade only applies to flips
                // that happen at rest (grid open/close, camera/feed settle).
                // The fading-out action is already inert (enabled checks
                // compare against the current action), so this is visual only.
                val geometryChanges = initialState == SideAction.None || targetState == SideAction.None
                val visibility = maxOf(progress(initialState), progress(targetState))
                val duration = if (visibility < 0.95f) 0 else if (geometryChanges) 150 else 90
                // sizeTransform = null: the default size animation clips
                // the outgoing circle flat at the bottom mid-transition,
                // which read as a squared-off button. Fade only.
                if (geometryChanges) {
                    ContentTransform(fadeIn(tween(duration)), fadeOut(tween(duration)), sizeTransform = null)
                } else {
                    ContentTransform(
                        fadeIn(tween(duration, delayMillis = duration)),
                        fadeOut(tween(duration)),
                        sizeTransform = null
                    )
                }
            },
            label = "bottomSideAction"
        ) { displayed ->
            if (displayed != SideAction.None) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val visible = progress(displayed).coerceIn(0f, 1f)
                    alpha = visible
                    scaleX = chromeScale(visible)
                    scaleY = scaleX
                    shape = CircleShape
                    clip = true
                }, contentAlignment = Alignment.Center) {
                    content(displayed)
                }
            }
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
    ambientBase: Color? = null
) {
    val sideGlass = rememberLocketSideNavigationGlass(ambientBase)
    val inactive = Color.White.copy(alpha = 0.52f)
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BottomSideActionSlot(
            action = if (showSideActions) SideAction.Grid else SideAction.None,
            progress = { if (it == SideAction.Grid) sideTransitionProgress() else 0f }
        ) { displayed ->
            if (displayed == SideAction.Grid) {
                IconButton(onClick = onGridClick, enabled = sideActionsEnabled && showSideActions,
                    modifier = Modifier.fillMaxSize().glassEffect(sideGlass, CircleShape)) {
                    Icon(Icons.Outlined.GridView, "Lưới", tint = Color.White, modifier = Modifier.size(28.dp))
                }
            }
        }
        // Same Calm selector/held lens and release-to-select gesture as TKB SV.
        // The upstream bar owns touch dispatch; its items must not add IconButtons.
        val selected = when (currentScreen) { "history" -> 0; "chat" -> 2; else -> 1 }
        LocketGlassTabBar(
                itemCount = 3,
                selectedIndex = selected,
                onSelected = { index ->
                    when (index) {
                        0 -> onHistoryClick()
                        1 -> onShutterClick()
                        2 -> onChatClick()
                    }
                },
                modifier = Modifier.weight(1f),
                ambientBase = ambientBase
            ) { index, isSelected ->
                val tint = if (isSelected) Color.White else inactive
                when (index) {
                    0 -> ReferenceIcon(ReferenceGlyph.Calendar, "Kỷ niệm", tint, Modifier.size(24.dp))
                    1 -> Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        ReferenceIcon(ReferenceGlyph.Home,
                            if (newMoments > 0) "Trang chủ, ${if (newMoments > 99) "99+" else newMoments.toString()} khoảnh khắc mới" else "Trang chủ",
                            tint, Modifier.size(25.dp))
                        NavigationCountBadge(newMoments, Modifier.align(Alignment.TopEnd))
                    }
                    2 -> Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                        ReferenceIcon(ReferenceGlyph.Chat,
                            if (unreadConversations > 0) "Trò chuyện, $unreadConversations cuộc trò chuyện chưa đọc" else "Trò chuyện",
                            tint, Modifier.size(25.dp))
                        NavigationCountBadge(unreadConversations, Modifier.align(Alignment.TopEnd))
                    }
                }
            }
        // One fixed trailing slot: Share on Home, yellow pen on Chat.
        val trailingAction = when {
            showSideActions -> SideAction.Share
            showNewChatAction -> SideAction.NewChat
            else -> SideAction.None
        }
        BottomSideActionSlot(trailingAction, { action ->
            when (action) {
                SideAction.Share -> sideTransitionProgress()
                SideAction.NewChat -> chatSideTransitionProgress()
                else -> 0f
            }
        }) { displayed ->
            when (displayed) {
                SideAction.Share -> IconButton(onClick = onShareClick, enabled = sideActionsEnabled && trailingAction == displayed,
                    modifier = Modifier.fillMaxSize().glassEffect(sideGlass, CircleShape)) {
                    Icon(Icons.Default.Share, "Chia sẻ", tint = Color.White, modifier = Modifier.size(25.dp))
                }
                SideAction.NewChat -> FloatingActionButton(
                    onClick = { if (sideActionsEnabled && trailingAction == displayed) onNewChatClick() },
                    containerColor = LocketYellow,
                    contentColor = LocketOnYellow,
                    shape = CircleShape,
                    modifier = Modifier.fillMaxSize()
                ) {
                    Icon(Icons.Default.Edit, "Tin nhắn mới", tint = Color.Black, modifier = Modifier.size(24.dp))
                }
                else -> Unit
            }
        }
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FriendFilterSheet(
    friends: List<com.locket.app.model.Friend>,
    selectedFriend: com.locket.app.model.Friend?,
    onSelectFriend: (com.locket.app.model.Friend?) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LocketSheetBg,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .background(Color(0xFF48484A), RoundedCornerShape(2.dp))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            // "Tất cả bạn bè" Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable {
                        onSelectFriend(null)
                        onDismiss()
                    }
                    .padding(vertical = 12.dp, horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (selectedFriend == null) LocketYellow else LocketAvatarBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.People,
                        contentDescription = null,
                        tint = if (selectedFriend == null) LocketOnYellow else Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.width(16.dp))

                Text(
                    text = "Tất cả bạn bè",
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )

                if (selectedFriend == null) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = LocketYellow,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            HorizontalDivider(
                color = Color(0x22FFFFFF),
                thickness = 0.5.dp,
                modifier = Modifier.padding(vertical = 8.dp)
            )

            // Friends List
            androidx.compose.foundation.lazy.LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 350.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(friends.size) { index ->
                    val friend = friends[index]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                onSelectFriend(friend)
                                onDismiss()
                            }
                            .padding(vertical = 10.dp, horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(LocketAvatarBg),
                            contentAlignment = Alignment.Center
                        ) {
                            AvatarAsyncImage(friend.avatarUrl, null, Modifier.fillMaxSize(), name = friend.displayName.ifBlank { friend.username }, uid = friend.uid)
                        }

                        Spacer(modifier = Modifier.width(16.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = friend.displayName,
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (friend.username.isNotBlank() && friend.username != friend.displayName) {
                                Text(
                                    text = "@${friend.username}",
                                    color = LocketTextDim,
                                    fontSize = 13.sp
                                )
                            }
                        }

                        if (selectedFriend?.uid == friend.uid) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = LocketYellow,
                                modifier = Modifier.size(24.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = LocketTextDim,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NavigationCountBadge(count: Int, modifier: Modifier = Modifier) {
    if (count <= 0) return
    Box(modifier.height(17.dp).widthIn(min = 17.dp)
        .clip(CircleShape).background(LocketYellow).padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center) {
        Text(if (count > 99) "99+" else count.toString(), color = LocketOnYellow,
            fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            style = androidx.compose.ui.text.TextStyle(lineHeight = 12.sp))
    }
}
