package com.locket.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.locket.app.model.Moment
import com.locket.app.ui.LocketViewModel
import com.locket.app.ui.theme.LocketYellow
import kotlinx.coroutines.delay

/** Count only settled, visible content. Never send a server receipt here. */
@Composable
internal fun RecordCatchUpView(viewModel: LocketViewModel, owner: String, moment: Moment,
    ready: Boolean, active: Boolean) {
    if (!ready || !active || owner.isBlank() || moment.userUid == owner || moment.isLocal) return
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val generation = remember(owner, viewModel) { viewModel.sessionManager.avatarGeneration }
    LaunchedEffect(owner, generation, moment.id, ready, active, resumed) {
        if (resumed) {
            delay(350L)
            viewModel.recordCatchUpView(owner, generation, moment.id)
        }
    }
}

@Composable
internal fun CatchUpCard(count: Int, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp)
        .clip(RoundedCornerShape(26.dp)).background(Color(0xFF342C20))
        .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Xem bù", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Text("$count khoảnh khắc gần đây chưa ghi nhận đã xem trên máy này",
                color = Color.LightGray, fontSize = 12.sp)
        }
        Button(onClick = onClick, colors = ButtonDefaults.buttonColors(
            containerColor = LocketYellow, contentColor = Color.Black)) { Text("Xem") }
    }
}
