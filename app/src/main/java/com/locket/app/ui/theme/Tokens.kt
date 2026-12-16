package com.locket.app.ui.theme

import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/** Shared spacing scale derived from the values already used across screens. */
internal object LocketSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
    val xxxl = 32.dp
}

/** Preserve the library's current component radii when installing the theme. */
internal val LocketShapes = Shapes()
