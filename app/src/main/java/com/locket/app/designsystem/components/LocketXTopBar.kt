package com.locket.app.designsystem.components

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.designsystem.icons.ReferenceGlyph
import com.locket.app.designsystem.icons.ReferenceIcon
import com.locket.app.designsystem.motion.LocketXMicroMotion
import com.locket.app.designsystem.theme.compactLabelSize
import com.locket.app.designsystem.theme.momentChromeTint

/** Standalone back action; the caller owns its position and navigation. */
@Composable
fun LocketXBackButton(
    onClick: () -> Unit,
    adaptiveBackground: Boolean = true,
    containerProgress: () -> Float = { 1f },
    iconProgress: () -> Float = { 1f },
    ambientBase: Color? = null
) {
    LocketXLeadingAction(onClick, adaptiveBackground, containerProgress, iconProgress, ambientBase) {
        Icon(Icons.Default.ArrowBack, "Quay lại", tint = Color.White, modifier = Modifier.fillMaxSize())
    }
}

internal fun headerActionSurface(
    adaptiveBackground: Boolean = false,
    ambientBase: Color? = null,
    homeFeedFraction: (() -> Float)? = null,
    homeAmbientColor: () -> Color? = { ambientBase },
    drawRim: Boolean = true
): Modifier = when {
    homeFeedFraction != null -> Modifier.homeHeaderSurface(homeFeedFraction, homeAmbientColor, drawRim)
    adaptiveBackground -> Modifier.clip(CircleShape)
        .background(momentChromeTint(ambientBase, Color.White.copy(alpha = 0.075f), lift = 0.055f))
    else -> Modifier.clip(CircleShape).background(headerChromeTint(ambientBase))
        .then(if (drawRim) Modifier.border(0.8.dp, headerChromeRim, CircleShape) else Modifier)
}

@Composable
internal fun LocketXLeadingAction(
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
            .locketXHeaderTransition(containerProgress)
            .then(headerActionSurface(adaptiveBackground, ambientBase, homeFeedFraction, homeAmbientColor))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.size(26.dp).locketXIconFadeThrough(iconProgress), contentAlignment = Alignment.Center) {
            icon()
        }
    }
}

@Composable
fun LocketXTopBar(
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
            LocketXBackButton(
                onClick = onLeadingBack,
                adaptiveBackground = adaptiveBackground,
                containerProgress = leadingContainerProgress,
                iconProgress = leadingIconProgress,
                ambientBase = ambientBase
            )
        } else {
            LocketXLeadingAction(onSpeakerClick, adaptiveBackground, leadingContainerProgress, leadingIconProgress, ambientBase,
                homeFeedFraction, homeAmbientColor) {
                ReferenceIcon(ReferenceGlyph.Horn, "Rollcall", Color.White, Modifier.fillMaxSize())
            }
        }

        // Equal side slots keep the center title stable, including long names.
        Box(Modifier.weight(1f).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .height(46.dp)
                .locketXHeaderTransition(transitionProgress)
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
                ReferenceIcon(ReferenceGlyph.People, null, Color.White, Modifier.size(24.dp).locketXIconFadeThrough(titleContentProgress))
            }
            Text(
                text = title,
                color = Color.White,
                fontSize = if (plainTitle) 21.sp else 18.sp,
                fontWeight = FontWeight.Bold,
                autoSize = compactLabelSize(if (plainTitle) 21.sp else 18.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).locketXIconFadeThrough(titleContentProgress)
            )
            if (showDropdownArrow) {
                val rotation = animateFloatAsState(
                    targetValue = if (dropdownExpanded) 180f else 0f,
                    animationSpec = tween(
                        if (dropdownExpanded) LocketXMicroMotion.POPUP_ENTER_MS
                        else LocketXMicroMotion.POPUP_EXIT_MS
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
        if (showAvatar) LocketXProfileAvatar(
            avatarUrl, onAvatarClick,
            emptySurface = headerActionSurface(adaptiveBackground, ambientBase, homeFeedFraction, homeAmbientColor, drawRim = false)
        )
        else Spacer(Modifier.size(46.dp))
    }
}
