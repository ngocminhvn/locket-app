package com.locket.app.integration.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import com.locket.app.app.LocketXApplication
import com.locket.app.designsystem.components.LoadingRows
import com.locket.app.designsystem.components.LocketXEmptyState
import com.locket.app.designsystem.components.rememberShimmer
import com.locket.app.designsystem.components.skeleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.locket.app.core.model.Friend
import com.locket.app.designsystem.components.AvatarAsyncImage
import com.locket.app.designsystem.theme.LocketXAvatarBg
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.LocketXOnYellow
import com.locket.app.designsystem.theme.LocketXSearchBg
import com.locket.app.designsystem.theme.LocketXSheetBg
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXTheme
import com.locket.app.designsystem.theme.LocketXYellow

class WidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(id)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID || info?.provider != ComponentName(this, LocketXWidgetProvider::class.java)) {
            finish()
            return
        }
        val session = (application as LocketXApplication).sessionManager
        val owner = session.currentUser.uid
        val loggedIn = session.isLoggedIn && owner.isNotBlank()
        val choose: (String) -> Unit = { uid ->
            if (session.isLoggedIn && session.currentUser.uid == owner) {
                session.writeAux(owner, "widget_friend:$id", uid)
                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                LocketXWidgetUpdater.updateAll(this)
                // Configuration is complete: fetch once, never start a periodic schedule.
                WidgetRefreshJob.schedule(this, immediate = true, automatic = false)
            }
            finish()
        }
        setContent {
            LocketXTheme {
                Surface(Modifier.fillMaxSize(), color = LocketXBlack) {
                    if (loggedIn) {
                        val friends by produceState<List<Friend>?>(null, owner) {
                            value = withContext(Dispatchers.IO) {
                                session.getFriends().filter { it.uid.isNotBlank() && it.uid != owner }
                                    .distinctBy { it.uid }.sortedBy { it.displayName.ifBlank { it.username } }
                            }
                        }
                        val rows = friends
                        if (rows == null) Box(Modifier.statusBarsPadding()) { LoadingRows() }
                        else WidgetFriendPicker(owner, rows, { finish() }, choose)
                    }
                    else Column(Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Hãy đăng nhập LocketX trước khi thêm widget.", color = Color.White)
                        Button(onClick = { finish() }) { Text("OK") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WidgetFriendPicker(owner: String, friends: List<Friend>, onBack: () -> Unit, onChoose: (String) -> Unit) {
    var query by rememberSaveable(owner) { mutableStateOf("") }
    var selection by rememberSaveable(owner) { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val choice = friends.firstOrNull { it.uid == selection }
    val name = choice?.let { it.displayName.ifBlank { it.username } } ?: "Tất cả bạn bè"
    fun select(uid: String) {
        selection = uid
        focus.clearFocus()
        query = ""
    }
    val filtered = remember(friends, query) {
        val term = query.trim()
        friends.filter { it.displayName.contains(term, ignoreCase = true) || it.username.contains(term, ignoreCase = true) }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Quay lại", tint = Color.White)
            }
            Text("Chọn bạn cho widget", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        if (!WindowInsets.isImeVisible && androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp >= 560) {
            key(owner, selection) { WidgetPreview(owner, selection, choice) }
            Text(name, Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp),
                color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
            placeholder = { Text("Tìm bạn bè", color = LocketXTextDim) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = LocketXTextDim) },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = LocketXSearchBg,
                unfocusedContainerColor = LocketXSearchBg,
                focusedBorderColor = LocketXYellow,
                unfocusedBorderColor = Color.Transparent
            )
        )
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 16.dp)) {
            if (query.isBlank() || "Tất cả bạn bè".contains(query.trim(), ignoreCase = true)) {
                item(key = "all") { WidgetFriendRow(null, selection.isBlank()) { select("") } }
            }
            items(filtered, key = { "friend:" + it.uid }) { friend ->
                WidgetFriendRow(friend, selection == friend.uid) { select(friend.uid) }
            }
            if (filtered.isEmpty() && query.isNotBlank() && !"Tất cả bạn bè".contains(query.trim(), ignoreCase = true)) {
                item { LocketXEmptyState(Icons.Default.Search, "Không tìm thấy bạn bè", compact = true) }
            }
        }
        Button(onClick = { onChoose(selection) }, enabled = selection.isBlank() || choice != null,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = LocketXYellow, contentColor = LocketXOnYellow)) {
            Text("Thêm widget", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun WidgetFriendRow(friend: Friend?, chosen: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(if (chosen) LocketXYellow.copy(alpha = .13f) else LocketXSheetBg)
            .semantics { selected = chosen }.clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape)
            .background(if (friend == null) LocketXYellow else LocketXAvatarBg),
            contentAlignment = Alignment.Center) {
            if (friend != null) {
                com.locket.app.designsystem.components.AvatarAsyncImage(friend.avatarUrl, null, Modifier.fillMaxSize(), name = friend.displayName.ifBlank { friend.username }, uid = friend.uid)
            } else {
                Icon(Icons.Default.People, null, tint = LocketXOnYellow, modifier = Modifier.size(24.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(friend?.let { it.displayName.ifBlank { it.username }.ifBlank { it.uid } } ?: "Tất cả bạn bè",
            modifier = Modifier.weight(1f), color = if (chosen) LocketXYellow else Color.White,
            fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (chosen) Icon(Icons.Default.Check, null, tint = LocketXYellow)
    }
}

@Composable
private fun WidgetPreview(owner: String, selection: String, friend: Friend?) {
    val context = LocalContext.current.applicationContext
    var preview by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(owner, selection) {
        try {
            kotlinx.coroutines.delay(90)
            preview = LocketXWidgetUpdater.cachedPreview(context, owner, selection)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missing or corrupt cache must not prevent adding the widget.
        } finally {
            loading = false
        }
    }
    val shimmer = rememberShimmer(loading)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.size(150.dp).clip(RoundedCornerShape(24.dp)).background(LocketXSheetBg)
            .skeleton(shimmer), contentAlignment = Alignment.Center) {
            val image = preview
            when {
                image != null -> Image(image.asImageBitmap(), "Xem trước widget", Modifier.fillMaxSize())
                loading -> Unit
                friend != null -> AvatarAsyncImage(friend.avatarUrl, null,
                    Modifier.size(72.dp).clip(CircleShape), name = friend.displayName.ifBlank { friend.username }, uid = friend.uid)
                else -> Icon(Icons.Default.People, null, Modifier.size(56.dp), tint = LocketXYellow)
            }
        }
    }
}
