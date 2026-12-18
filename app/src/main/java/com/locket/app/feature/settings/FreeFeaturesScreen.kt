package com.locket.app.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.R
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
        Triple("🚫", "Không quảng cáo, không tracker", "Không chèn quảng cáo, không theo dõi bạn trong ứng dụng"),
        Triple("🖼️", "Tải lên từ cuộn camera", "Chia sẻ kỷ niệm từ thư viện, không giới hạn kiểu Gold"),
        Triple("🎥", "Video dài, ảnh chất lượng cao", "Quay và gửi video, ảnh giữ chất lượng tốt nhất có thể"),
        Triple("💬", "Phụ đề đủ loại", "Nhạc, thời tiết, bình chọn, đánh giá, liên kết, trạng thái..."),
        Triple("🎞️", "Photobooth 304 khung", "Khung ảnh vui nhộn chụp và gửi ngay cho bạn bè"),
        Triple("💛", "Biểu tượng ứng dụng tùy chỉnh", "22 biểu tượng Locket X Edition trang trí Màn hình chính của bạn"),
        Triple("🎨", "Khung widget + chủ đề máy ảnh", "Trang trí widget và màu sắc giao diện camera theo ý bạn"),
        Triple("🔤", "Kiểu chữ tùy chọn", "Đổi font chữ toàn ứng dụng trong Mod Center"),
        Triple("👥", "Đa tài khoản", "Chuyển nhanh giữa các tài khoản Locket trên cùng máy"),
        Triple("⚡", "Phím tắt màn hình chính", "Nhấn giữ biểu tượng để mở camera hoặc đăng Rollcall ngay"),
        Triple("🔐", "Đổi mật khẩu trong ứng dụng", "Đổi mật khẩu và khôi phục qua email, không cần ứng dụng gốc"),
        Triple("📷", "QR hồ sơ như bản gốc", "Mã QR vàng, chia sẻ Messenger, Zalo, Instagram Stories"),
        Triple("🔍", "Zoom moment mượt như gốc", "Chụm hai ngón phóng to, xoay ảnh ngay trên thẻ"),
        Triple("👀", "Lượt xem và hoạt động", "Xem ai đã xem, ai đã thả cảm xúc trên ảnh của bạn")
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
                        val appIcon = remember(context) {
                            context.getDrawable(R.mipmap.ic_launcher)?.toBitmap(228, 228)?.asImageBitmap()
                        }
                        Box(Modifier.align(Alignment.Center).padding(top = 18.dp).size(76.dp)
                            .clip(RoundedCornerShape(22.dp)).background(LocketXGoldBanner)
                            .border(4.dp, Color(0xFF494125), RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
                            if (appIcon != null) Image(appIcon, "Biểu tượng LocketX", Modifier.fillMaxSize())
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Text("LocketX", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = LocketXGoldHighlightStart)
                    Text("Miễn phí · Mã nguồn mở", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = LocketXGold,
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
                    Text("LocketX là bản tùy chỉnh miễn phí, mã nguồn mở; không phải ứng dụng Locket chính thức và không phải gói thuê bao Gold.", color = Color(0xFFB6AD98),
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
