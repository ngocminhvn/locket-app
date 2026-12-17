package com.locket.app.feature.caption

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.locket.app.designsystem.motion.rememberLocketXSheetExit

/** Wrap short content and cap tall pickers without resizing the modal window. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CaptionPickerSheet(
    onDismiss: () -> Unit,
    compact: Boolean = false,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.(close: (() -> Unit) -> Unit) -> Unit
) {
    // Only constrain the sheet content; the modal window must retain its full height.
    val contentMax = (LocalConfiguration.current.screenHeightDp.dp *
        (if (compact) 0.54f else 0.76f) - 29.dp).coerceAtLeast(0.dp)
    val close = rememberLocketXSheetExit(sheetState)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF242424),
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        dragHandle = {
            Box(
                Modifier.padding(top = 13.dp, bottom = 12.dp)
                    .size(width = 34.dp, height = 4.dp)
                    .background(Color.White.copy(alpha = 0.20f), CircleShape)
            )
        },
        content = {
            Column(Modifier.fillMaxWidth().heightIn(max = contentMax)) {
                content(close)
            }
        }
    )
}
