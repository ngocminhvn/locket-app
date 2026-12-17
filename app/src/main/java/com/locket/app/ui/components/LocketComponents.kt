package com.locket.app.ui.components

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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.ui.theme.*
import com.wexpa.liquidglass.glassEffect
import com.wexpa.liquidglass.GlassOverlay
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

// Keep resting chrome close to the resolved theme, with a faint neutral rim.
private val headerChromeRim = Color.White.copy(alpha = 0.045f)

private fun headerChromeTint(base: Color?): Color =
    ambientOverlayColor(base ?: LocketBlack, LocketBlack, lift = 0.075f)

/** Blend the existing camera and feed header surfaces in the draw phase. */
private fun Modifier.homeHeaderSurface(
    feedFraction: () -> Float,
    ambientColor: () -> Color?
): Modifier = clip(CircleShape).drawBehind {
    val fraction = feedFraction().coerceIn(0f, 1f)
    val base = ambientColor()
    val feedTint = momentChromeTint(base, Color.White.copy(alpha = 0.075f), lift = 0.055f)
    drawRect(lerp(com.locket.app.ui.theme.cameraChromeTint(base, lift = 0.105f), feedTint, fraction))
    val stroke = 0.8.dp.toPx()
    if (fraction < 1f && size.width > stroke && size.height > stroke) {
        val inset = stroke / 2f
        val radius = (minOf(size.width, size.height) / 2f - inset).coerceAtLeast(0f)
        drawRoundRect(
            color = headerChromeRim.copy(alpha = headerChromeRim.alpha * (1f - fraction)),
            topLeft = Offset(inset, inset),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(stroke)
        )
    }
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
    homeFeedFraction: (() -> Float)? = null,
    homeAmbientColor: () -> Color? = { ambientBase },
    icon: @Composable () -> Unit
) {
    Box(
        modifier = Modifier.size(46.dp)
            .locketHeaderTransition(containerProgress)
            .then(if (homeFeedFraction != null) Modifier.homeHeaderSurface(homeFeedFraction, homeAmbientColor)
                else if (adaptiveBackground) Modifier.clip(CircleShape).background(momentChromeTint(ambientBase, Color.White.copy(alpha = 0.075f), lift = 0.055f))
                else Modifier.clip(CircleShape).background(headerChromeTint(ambientBase)).border(0.8.dp, headerChromeRim, CircleShape))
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
    ambientBase: Color? = null,
    titleContentProgress: () -> Float = { 1f },
    homeFeedFraction: (() -> Float)? = null,
    homeAmbientColor: () -> Color? = { ambientBase }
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
            LocketLeadingAction(onSpeakerClick, adaptiveBackground, leadingContainerProgress, leadingIconProgress, ambientBase,
                homeFeedFraction, homeAmbientColor) {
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
                    else if (homeFeedFraction != null) Modifier.homeHeaderSurface(homeFeedFraction, homeAmbientColor)
                    else if (adaptiveBackground) Modifier.clip(CircleShape).background(momentChromeTint(ambientBase, Color.White.copy(alpha = 0.075f), lift = 0.055f))
                    else Modifier.clip(CircleShape).background(headerChromeTint(ambientBase)).border(0.8.dp, headerChromeRim, CircleShape))
                .clickable(onClick = onTitleClick)
                .padding(horizontal = if (plainTitle) 4.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!showDropdownArrow) {
                ReferenceIcon(ReferenceGlyph.People, null, Color.White, Modifier.size(24.dp).locketIconFadeThrough(titleContentProgress))
            }
            Text(
                text = title,
                color = Color.White,
                fontSize = if (plainTitle) 21.sp else 18.sp,
                fontWeight = FontWeight.Bold,
                autoSize = compactLabelSize(if (plainTitle) 21.sp else 18.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).locketIconFadeThrough(titleContentProgress)
            )
            if (showDropdownArrow) {
                val rotation = animateFloatAsState(
                    targetValue = if (dropdownExpanded) 180f else 0f,
                    animationSpec = tween(
                        if (dropdownExpanded) LocketMicroMotion.POPUP_ENTER_MS
                        else LocketMicroMotion.POPUP_EXIT_MS
                    ),
                    label = "friendFilterArrow"
                )
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp).graphicsLayer {
                        rotationZ = rotation.value
                        alpha = titleContentProgress().coerceIn(0f, 1f)
                    }
                )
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

// Side actions are drawn in the library overlay itself: the ordinary
// glassEffect portal ignores ancestor alpha and clips transformed bounds.
// Reserve padding around the 54 dp surface for its rim/shadow during fade.
@Composable
private fun BottomSideAction(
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
            modifier = Modifier.size(70.dp).locketHeaderTransition {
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
    val sideGlass = rememberLocketSideNavigationGlass(ambientBase, strongAmbientTint)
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
        LocketGlassTabBar(
            itemCount = 3,
            selectedIndex = selected,
            onSelected = selectTab,
            modifier = Modifier.weight(1f),
            ambientBase = ambientBase,
            strongAmbientTint = strongAmbientTint,
            cameraChrome = currentScreen == "camera" && !strongAmbientTint
        ) { index, isSelected ->
            val tint = if (isSelected) LocketTextWhite else inactive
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
                        containerColor = LocketYellow,
                        contentColor = LocketOnYellow,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FriendFilterSheet(
    friends: List<com.locket.app.model.Friend>,
    selectedFriend: com.locket.app.model.Friend?,
    onSelectFriend: (com.locket.app.model.Friend?) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberLocketSheetExit(sheetState)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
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
                        close { onSelectFriend(null); onDismiss() }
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
                                close { onSelectFriend(friend); onDismiss() }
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
