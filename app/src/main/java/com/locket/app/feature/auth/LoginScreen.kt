package com.locket.app.feature.auth

import androidx.compose.ui.graphics.graphicsLayer

import android.widget.Toast
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locket.app.app.LocketXViewModel
import com.locket.app.app.session.loginWithDirectToken
import com.locket.app.app.session.loginWithEmail
import com.locket.app.app.session.sendPhoneOtp
import com.locket.app.app.session.verifyPhoneOtp
import com.locket.app.designsystem.components.clearReportedFailures
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.rememberLocketXContentEntrance
import com.locket.app.designsystem.theme.LocketXBlack
import com.locket.app.designsystem.theme.LocketXDisabledBg
import com.locket.app.designsystem.theme.LocketXOnYellow
import com.locket.app.designsystem.theme.LocketXPlaceholderText
import com.locket.app.designsystem.theme.LocketXSearchBg
import com.locket.app.designsystem.theme.LocketXSheetSurface
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.designsystem.theme.LocketXYellow

@Composable
fun LoginScreen(
    viewModel: LocketXViewModel,
    onBack: () -> Unit,
    onLoginSuccess: () -> Unit
) {
    val context = LocalContext.current

    var isPhoneMode by remember { mutableStateOf(false) }
    var showTokenInput by remember { mutableStateOf(false) }

    // Step: 1 = Enter identifier, 2 = Enter password / OTP
    var step by remember { mutableStateOf(1) }

    var emailInput by remember { mutableStateOf(viewModel.sessionManager.savedEmail ?: "") }
    var phoneInput by remember { mutableStateOf("+84") }
    var passwordInput by remember { mutableStateOf("") }
    var otpInput by remember { mutableStateOf("") }
    var tokenInput by remember { mutableStateOf("") }

    var isLoading by remember { mutableStateOf(false) }
    var loginActive by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { loginActive = false; com.locket.app.designsystem.components.clearReportedFailures() } }

    fun continueLogin() {
        if (!loginActive || isLoading) return
        if (showTokenInput) {
            viewModel.loginWithDirectToken(tokenInput.trim(), "user_me") {
                Toast.makeText(context, "Đăng nhập thành công!", Toast.LENGTH_SHORT).show()
                onLoginSuccess()
            }
        } else if (step == 1) {
            if (!isPhoneMode) {
                step = 2
            } else {
                isLoading = true
                viewModel.sendPhoneOtp(
                    phone = phoneInput.trim(),
                    onSuccess = {
                        isLoading = false
                        step = 2
                        Toast.makeText(context, "Đã gửi mã xác thực tới $phoneInput", Toast.LENGTH_SHORT).show()
                    },
                    onError = { err ->
                        isLoading = false
                        com.locket.app.designsystem.components.reportFailure("Lỗi gửi mã: $err", onRetry = { if (loginActive && !isLoading) continueLogin() })
                    }
                )
            }
        } else {
            // Step 2: Call real LocketX API
            isLoading = true
            if (!isPhoneMode) {
                viewModel.loginWithEmail(
                    email = emailInput.trim(),
                    pass = passwordInput,
                    onSuccess = {
                        isLoading = false
                        Toast.makeText(context, "Đăng nhập thành công! 💛", Toast.LENGTH_SHORT).show()
                        onLoginSuccess()
                    },
                    onError = { err ->
                        isLoading = false
                        com.locket.app.designsystem.components.reportFailure("Lỗi đăng nhập: $err", onRetry = { if (loginActive && !isLoading) continueLogin() })
                    }
                )
            } else {
                viewModel.verifyPhoneOtp(
                    phone = phoneInput.trim(),
                    code = otpInput.trim(),
                    onSuccess = {
                        isLoading = false
                        Toast.makeText(context, "Đăng nhập thành công! 💛", Toast.LENGTH_SHORT).show()
                        onLoginSuccess()
                    },
                    onError = { err ->
                        isLoading = false
                        com.locket.app.designsystem.components.reportFailure("Lỗi OTP: $err", onRetry = { if (loginActive && !isLoading) continueLogin() })
                    }
                )
            }
        }
    }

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
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top Bar: Circular Back button (Matches media_1795768737699_40ac5e46.png)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(LocketXSheetSurface)
                        .clickable {
                            if (step > 1) {
                                step = 1
                            } else {
                                onBack()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "Quay lại",
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(44.dp))

            // Main Title (Matches media_1795768737699_40ac5e46.png)
            val titleText = when {
                showTokenInput -> "Nhập Firebase ID Token"
                step == 2 && !isPhoneMode -> "Nhập mật khẩu của bạn"
                step == 2 && isPhoneMode -> "Nhập mã gồm 6 chữ số"
                isPhoneMode -> "Số điện thoại của bạn là gì?"
                else -> "Email của bạn là gì?"
            }

            Text(
                text = titleText,
                color = Color.White,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(26.dp))

            // Only the newly selected form fades in; never duplicate credential inputs.
            val formEntrance = rememberLocketXContentEntrance(Triple(showTokenInput, step, isPhoneMode))
            Column(Modifier.fillMaxWidth().graphicsLayer { alpha = formEntrance.value },
                horizontalAlignment = Alignment.CenterHorizontally) {
            if (showTokenInput) {
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    placeholder = { Text("Dán Bearer token...", color = LocketXTextDim) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(130.dp),
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = LocketXYellow,
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = LocketXSearchBg,
                        unfocusedContainerColor = LocketXSearchBg
                    ),
                    maxLines = 5
                )
            } else if (step == 1) {
                if (!isPhoneMode) {
                    OutlinedTextField(
                        value = emailInput,
                        onValueChange = { emailInput = it },
                        placeholder = { Text("Địa chỉ email", color = LocketXPlaceholderText, fontSize = 16.sp) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp),
                        shape = RoundedCornerShape(22.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = LocketXYellow,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = LocketXSearchBg,
                            unfocusedContainerColor = LocketXSearchBg
                        ),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Email,
                            imeAction = ImeAction.Next
                        ),
                        keyboardActions = KeyboardActions(onNext = { if (!isLoading && emailInput.contains("@")) continueLogin() }),
                        singleLine = true
                    )
                } else {
                    OutlinedTextField(
                        value = phoneInput,
                        onValueChange = { phoneInput = it },
                        placeholder = { Text("Số điện thoại (+84...)", color = LocketXPlaceholderText, fontSize = 16.sp) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp),
                        shape = RoundedCornerShape(22.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = LocketXYellow,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = LocketXSearchBg,
                            unfocusedContainerColor = LocketXSearchBg
                        ),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Phone,
                            imeAction = ImeAction.Next
                        ),
                        keyboardActions = KeyboardActions(onNext = { if (!isLoading && phoneInput.length >= 9) continueLogin() }),
                        singleLine = true
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                // Toggle Pill Button (Matches media_1795768737699_40ac5e46.png)
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .background(LocketXSearchBg)
                        .clickable { isPhoneMode = !isPhoneMode }
                        .padding(horizontal = 22.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = if (!isPhoneMode) "Sử dụng số điện thoại" else "Sử dụng email",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            } else {
                // Step 2: Password or OTP
                if (!isPhoneMode) {
                    var passwordVisible by remember { mutableStateOf(false) }
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it },
                        placeholder = { Text("Mật khẩu", color = LocketXPlaceholderText, fontSize = 16.sp) },
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (passwordVisible) "Ẩn mật khẩu" else "Hiện mật khẩu",
                                    tint = LocketXTextDim
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp),
                        shape = RoundedCornerShape(22.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = LocketXYellow,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = LocketXSearchBg,
                            unfocusedContainerColor = LocketXSearchBg
                        ),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { if (!isLoading && passwordInput.isNotBlank()) continueLogin() }),
                        singleLine = true
                    )
                } else {
                    OutlinedTextField(
                        value = otpInput,
                        onValueChange = { otpInput = it.filter(Char::isDigit).take(6) },
                        placeholder = { Text("Mã xác thực gồm 6 số", color = LocketXPlaceholderText, fontSize = 16.sp) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp),
                        shape = RoundedCornerShape(22.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = LocketXYellow,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = LocketXSearchBg,
                            unfocusedContainerColor = LocketXSearchBg
                        ),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { if (!isLoading && otpInput.length >= 6) continueLogin() }),
                        singleLine = true
                    )
                }
            }

            }
            Spacer(modifier = Modifier.weight(1f))

            // Legal Disclaimer Text (Matches media_1795768737699_40ac5e46.png)
            val annotatedLegalText = buildAnnotatedString {
                append("Bằng cách nhấn vào nút Tiếp tục, bạn đồng ý với chúng tôi ")
                withStyle(style = SpanStyle(color = Color.White, fontWeight = FontWeight.SemiBold)) {
                    append("Điều khoản dịch vụ")
                }
                append(" và ")
                withStyle(style = SpanStyle(color = Color.White, fontWeight = FontWeight.SemiBold)) {
                    append("Chính sách quyền riêng tư")
                }
            }

            Text(
                text = annotatedLegalText,
                color = LocketXTextDim,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                lineHeight = 19.sp,
                modifier = Modifier.padding(horizontal = 14.dp)
            )

            Spacer(modifier = Modifier.height(18.dp))

            // "Tiếp tục ->" Button (Matches media_1795768737699_40ac5e46.png)
            val isValid = when {
                showTokenInput -> tokenInput.isNotBlank()
                step == 1 && !isPhoneMode -> emailInput.isNotBlank() && emailInput.contains("@")
                step == 1 && isPhoneMode -> phoneInput.length >= 9
                step == 2 && !isPhoneMode -> passwordInput.isNotBlank()
                step == 2 && isPhoneMode -> otpInput.length >= 6
                else -> false
            }

            val sendsPhoneCode = !showTokenInput && step == 1 && isPhoneMode
            Button(
                onClick = { continueLogin() },
                enabled = isValid && !isLoading,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = LocketXYellow,
                    contentColor = LocketXOnYellow,
                    disabledContainerColor = if (sendsPhoneCode) LocketXYellow else LocketXDisabledBg,
                    disabledContentColor = if (sendsPhoneCode) LocketXOnYellow else LocketXPlaceholderText
                ),
                shape = RoundedCornerShape(29.dp)
            ) {
                if (isLoading) {
                    com.locket.app.designsystem.components.DelayedProgress(
                        modifier = Modifier.size(24.dp),
                        color = if (isValid) Color.Black else Color.White,
                        strokeWidth = 2.5.dp
                    )
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Tiếp tục",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Direct Token Shortcut
            Text(
                text = if (!showTokenInput) "Hoặc dán Firebase ID Token trực tiếp" else "Quay lại đăng nhập thông thường",
                color = LocketXTextDim,
                fontSize = 13.sp,
                modifier = Modifier
                    .clickable { showTokenInput = !showTokenInput }
                    .padding(8.dp)
            )
        }
    }
}
