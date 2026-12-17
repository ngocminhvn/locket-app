package com.locket.app.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.LocketXAnimatedScreenDialog
import com.locket.app.designsystem.theme.LocketXGold
import com.locket.app.designsystem.theme.LocketXGoldBanner
import com.locket.app.designsystem.theme.LocketXGoldHighlightStart
import com.locket.app.designsystem.theme.LocketXOnYellow

@Composable
internal fun FreeFeaturesScreen(onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Repository created_at: 2026-11-27T09:10:35Z (GitHub).
    val features = listOf(
        Triple("🚫", "Không có quảng cáo!", "Không chèn quảng cáo trong ứng dụng"),
        Triple("🎥", "Video LocketXX", "Ghi lại các video clip ngắn!"),
        Triple("👀", "Lượt xem LocketX", "Xem hoạt động trên ảnh của bạn khi máy chủ cung cấp dữ liệu"),
        Triple("🖼️", "Tải lên từ cuộn camera", "Chia sẻ các kỷ niệm từ thư viện của bạn"),
        Triple("❤️‍🔥", "Thêm bạn bè", "Kết bạn theo giới hạn của máy chủ LocketX"),
        Triple("💛", "Biểu tượng ứng dụng tùy chỉnh", "Trang trí Màn hình chính của bạn"),
        Triple("💬", "Gửi phụ đề", "Thêm nội dung trên các ảnh của bạn"),
        Triple("🎨", "Khung widget", "Trang trí widget của bạn"),
        Triple("🖌️", "Chủ đề máy ảnh", "Tùy chỉnh màu sắc giao diện camera")
    )
    LocketXAnimatedScreenDialog(onDismiss = onDismiss) { close, _ ->
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF050403), Color(0xFF181306), Color(0xFF4A3504))))) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                        IconButton(onClick = close, modifier = Modifier.align(Alignment.TopEnd)) {
                            Icon(Icons.Default.Close, "Đóng", tint = Color.White.copy(alpha = 0.65f))
                        }
                        Box(Modifier.align(Alignment.Center).padding(top = 18.dp).size(76.dp)
                            .clip(RoundedCornerShape(22.dp)).background(LocketXGoldBanner)
                            .border(4.dp, Color(0xFF494125), RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Favorite, null, tint = LocketXGold, modifier = Modifier.size(48.dp))
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Text("LocketX Gold", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = LocketXGoldHighlightStart)
                    Text("Miễn phí", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = LocketXGold,
                        modifier = Modifier.padding(top = 10.dp))
                    Text("Dự án ra đời ngày 27/11/2026", color = Color(0xFFC8B98B), fontSize = 15.sp,
                        modifier = Modifier.padding(top = 8.dp, bottom = 36.dp))
                    features.forEachIndexed { i, (emoji, title, description) ->
                        val shape = RoundedCornerShape(
                            topStart = if (i == 0) 24.dp else 5.dp,
                            topEnd = if (i == 0) 24.dp else 5.dp,
                            bottomStart = if (i == features.lastIndex) 24.dp else 5.dp,
                            bottomEnd = if (i == features.lastIndex) 24.dp else 5.dp)
                        Row(Modifier.fillMaxWidth().clip(shape).background(Color.White.copy(alpha = 0.09f))
                            .padding(horizontal = 16.dp, vertical = 11.dp).heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                            Text(emoji, fontSize = 32.sp, modifier = Modifier.width(38.dp), textAlign = TextAlign.Center)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color(0xFFF3EFE6))
                                Text(description, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = Color(0xFFB6AD98))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    Text("Và nhiều tính năng khác nữa...", fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFC8B98B), modifier = Modifier.padding(vertical = 18.dp))
                    Text("Bản tùy chỉnh miễn phí; không phải gói thuê bao Gold chính thức.", color = Color(0xFFB6AD98),
                        fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 12.dp))
                }
                Button(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ngocminhvn/locket-app/issues/new"))) }
                        .onFailure { com.locket.app.designsystem.components.reportFailure("Không mở được GitHub") }
                }, modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 6.dp).height(56.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = LocketXGold, contentColor = LocketXOnYellow),
                    shape = CircleShape) {
                    Text("Yêu cầu một tính năng", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ngocminhvn/locket-app"))) }
                        .onFailure { com.locket.app.designsystem.components.reportFailure("Không mở được GitHub") }
                }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("GitHub · Miễn phí", color = Color(0xFFC8B98B), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
