package com.locket.app.feature.auth

import com.locket.app.designsystem.components.showNotice


import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.LocketXDisabledBg
import com.locket.app.designsystem.theme.LocketXModalBg
import com.locket.app.designsystem.theme.LocketXSheetSurface
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow

@Composable
fun WelcomeScreen(
    onNavigateToLogin: () -> Unit,
    onSavedAccounts: (() -> Unit)? = null
) {
    val context = LocalContext.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(LocketXBlack)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.weight(0.5f))

            // Phone Mockup Graphic with Widgets (Matches media_1795768729287_9b00558c.jpg)
            Box(
                modifier = Modifier
                    .width(196.dp)
                    .height(352.dp)
                    .clip(RoundedCornerShape(42.dp))
                    .background(LocketXModalBg)
                    .border(5.5.dp, Color(0xFF48484A), RoundedCornerShape(42.dp))
                    .padding(14.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            // 2x2 Photo Widget with yellow border
                            Box(
                                modifier = Modifier
                                    .size(78.dp)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(LocketXSheetSurface)
                                    .border(2.5.dp, LocketXYellow, RoundedCornerShape(22.dp))
                            ) {
                                MediaAsyncImage(
                                    model = "https://picsum.photos/seed/locketwidget/300/300",
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            }

                            // 4 Small App Icons
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SmallAppIcon()
                                    SmallAppIcon()
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SmallAppIcon()
                                    SmallAppIcon()
                                }
                            }
                        }

                        // App rows
                        for (r in 0 until 3) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                for (c in 0 until 4) {
                                    SmallAppIcon()
                                }
                            }
                        }
                    }

                    // Bottom Dock inside phone mockup
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(LocketXSheetSurface)
                    )
                }
            }

            Spacer(modifier = Modifier.weight(0.5f))

            // Logo & App Name: 💛 LocketX (Matches media_1795768729287_9b00558c.jpg)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(LocketXYellow),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "💛",
                        fontSize = 24.sp
                    )
                }
                Text(
                    text = "LocketX",
                    color = Color.White,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Black
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Tagline: "Ảnh trực tiếp từ bạn bè,\nngay trên màn hình chính"
            Text(
                text = "Ảnh trực tiếp từ bạn bè,\nngay trên màn hình chính",
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                lineHeight = 26.sp
            )

            Spacer(modifier = Modifier.weight(0.8f))

            // "Tạo một tài khoản" Button -> DISABLED THEO YÊU CẦU CỦA USER
            Button(
                onClick = {
                    showNotice("Tính năng đăng ký tạm đóng, vui lòng Đăng nhập tài khoản Locket", warning = true)
                },
                enabled = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp),
                colors = ButtonDefaults.buttonColors(
                    disabledContainerColor = LocketXDisabledBg,
                    disabledContentColor = LocketXTextDim
                ),
                shape = RoundedCornerShape(29.dp)
            ) {
                Text(
                    text = "Tạo một tài khoản",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            // "Đăng nhập" Button (Active)
            Text(
                text = "Đăng nhập",
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .clickable(onClick = onNavigateToLogin)
                    .padding(horizontal = 28.dp, vertical = 12.dp)
            )

            if (onSavedAccounts != null) {
                TextButton(onClick = onSavedAccounts) { Text("Chuyển tài khoản đã lưu", color = LocketXYellow) }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SmallAppIcon() {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(LocketXSheetSurface)
    )
}
