package com.locket.app.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.locket.app.designsystem.theme.LocketXBlack

/**
 * Persistent chrome for the authenticated main routes. The content slot may
 * switch between the pager and grid, without recreating the navigation slots.
 * Full-screen detail routes stay outside.
 */
@Composable
internal fun LocketXScaffold(
    topBar: @Composable BoxScope.() -> Unit,
    bottomBar: @Composable BoxScope.() -> Unit,
    overlay: @Composable BoxScope.() -> Unit = {},
    content: @Composable BoxScope.() -> Unit
) {
    Box(Modifier.fillMaxSize().background(LocketXBlack)) {
        content()
        topBar()
        bottomBar()
        overlay()
    }
}
