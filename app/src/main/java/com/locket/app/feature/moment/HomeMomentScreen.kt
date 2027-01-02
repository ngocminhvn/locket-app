package com.locket.app.feature.moment
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import com.locket.app.designsystem.components.mediaDecodeWidth
import com.locket.app.designsystem.components.mediaDescription
import com.locket.app.designsystem.components.mediaSquare

import com.locket.app.designsystem.components.showNotice

import com.locket.app.designsystem.components.LocketXDialog
import com.locket.app.designsystem.components.DialogAction



import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.locket.app.app.LocketXViewModel
import com.locket.app.feature.moment.MomentVideo
import com.locket.app.core.model.Moment
import com.locket.app.designsystem.components.MediaAsyncImage
import com.locket.app.designsystem.components.reportFailure
import com.locket.app.designsystem.motion.LocalMomentGridTransition
import com.locket.app.designsystem.motion.MomentSurface
import com.locket.app.designsystem.motion.momentTransitionModifier
import com.locket.app.designsystem.theme.LocketXTextDim
import com.locket.app.feature.chat.ChatDetailScreen
import com.locket.app.core.media.PhotoRequestPurpose
import com.locket.app.feature.friends.hideFriend
import com.locket.app.core.media.photoRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.locket.app.feature.friends.blockFriend

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeMomentScreen(
    viewModel: LocketXViewModel,
    currentMoment: Moment?,
    deletion: MomentDeletion,
    pages: List<Moment>,
    onNavigate: (String) -> Unit,
    onOpenFriends: () -> Unit,
    onOpenProfile: () -> Unit,
    headerHeight: Dp,
    footerHeight: Dp,
    feedPool: FeedVideoPool,
    isActive: Boolean = true,
    onZoomChange: (Boolean) -> Unit = {},
    openActionsRequested: Boolean = false,
    onActionsRequestConsumed: () -> Unit = {},
    ambientBase: Color? = null
) {
    val context = LocalContext.current
    val gridTransition = LocalMomentGridTransition.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val momentViewCounts by viewModel.momentViewCounts.collectAsStateWithLifecycle()

    // Luot xem (Batch 7a): chi tai cho moment CUA MINH (server 401 cho
    // moment cua ban). Loi -> khong co so lieu -> an chip.
    LaunchedEffect(currentMoment?.id, currentUser.uid, isActive) {
        val moment = currentMoment
        if (isActive && moment != null && moment.userUid == currentUser.uid && momentViewCounts[moment.id] == null) {
            viewModel.refreshMomentViews(moment)
        }
    }

    // Menu tuy chon cua moment dang xem: null = dong; "menu" = danh sach
    // muc; "delete"/"report"/"hide"/"block" = hop thoai xac nhan muc do.
    var menuAction by remember(currentMoment?.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(openActionsRequested, isActive, currentMoment?.id) {
        if (openActionsRequested && isActive && currentMoment != null) {
            menuAction = "menu"
            onActionsRequestConsumed()
        }
    }
    val photoZoom = rememberPhotoZoom(currentMoment?.id, isActive, onZoomChange)
    val momentShape = remember { RoundedCornerShape(46.dp) }
    val pinching = photoZoom.active
    LaunchedEffect(isActive) { if (!isActive) menuAction = null }
    androidx.activity.compose.BackHandler(isActive && pinching) { photoZoom.release() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(headerHeight))

            Spacer(modifier = Modifier.weight(0.86f))

            // Main Moment Squircle Card
            Box(
                modifier = Modifier
                    .mediaSquare(footerHeight + 78.dp)
                    .then(momentTransitionModifier(MomentSurface.Feed, currentMoment?.id, measure = isActive))
                    // Không clip thẻ: zoom tràn ra ngoài như gốc, bo góc nằm
                    // trên chính ảnh/video kể cả khi đang cuộn.
                    .background(Color(0xFF1E1E1E), momentShape)
                    .then(if (currentMoment?.videoUrl.isNullOrBlank()) Modifier.combinedClickable(
                        onLongClickLabel = "Mở tuỳ chọn khoảnh khắc",
                        onLongClick = { if (currentMoment != null && !pinching) menuAction = "menu" },
                        // A single photo tap must not navigate away from the Moment.
                        onClick = { if (pinching) photoZoom.release() }
                    ) else Modifier.semantics {
                        onLongClick(label = "Mở tuỳ chọn video") {
                            if (isActive && !pinching) { menuAction = "menu"; true } else false
                        }
                    })
            ) {
                if (currentMoment != null) {
                    val videoUrl = currentMoment.videoUrl
                    var imageLoading by remember(currentMoment.thumbnailUrl) { mutableStateOf(true) }
                    val imagePx = mediaDecodeWidth()
                    MediaAsyncImage(
                        model = remember(currentMoment.thumbnailUrl, imagePx) {
                            photoRequest(context, currentMoment.thumbnailUrl, imagePx, PhotoRequestPurpose.Ui).build()
                        },
                        contentDescription = remember(currentMoment) { currentMoment.mediaDescription() },
                        modifier = Modifier.fillMaxSize()
                            .then(photoZoom.gestureModifier(isActive && videoUrl.isNullOrBlank()))
                            .then(
                                if (isActive && videoUrl.isNullOrBlank()) photoZoom.imageModifier()
                                else Modifier.clip(momentShape)
                            ),
                        contentScale = ContentScale.Crop,
                        onLoading = { imageLoading = true },
                        onSuccess = {
                            imageLoading = false
                            gridTransition?.painter(MomentSurface.Feed, currentMoment.id, it.painter)
                        },
                        onError = { imageLoading = false }
                    )
                    if (!videoUrl.isNullOrBlank() && isActive && !imageLoading) {
                        key(currentMoment.id) {
                            MomentVideo(videoUrl, Modifier.fillMaxSize(), feedPool = feedPool, captionBlur = currentMoment.overlay?.blur,
                                zoom = photoZoom, onLongPress = { if (!photoZoom.active) menuAction = "menu" })
                        }
                    }

                    // UI fade 300ms khi pinch như gốc ("history zoom fade").
                    val captionAlpha by animateFloatAsState(
                        targetValue = if (pinching) 0f else 1f,
                        animationSpec = tween(300),
                        label = "history zoom fade"
                    )
                    if (captionAlpha > 0f) MomentCaption(currentMoment, Modifier.align(Alignment.BottomCenter)
                        .padding(horizontal = 20.dp, vertical = 20.dp).alpha(captionAlpha),
                        pollViewModel = viewModel, pollEnabled = isActive && !pinching)
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Chưa có khoảnh khắc nào", color = LocketXTextDim)
                    }
                }


            }

            // Keep the measured slot unchanged so the photo and composer stay put.
            // Move only the byline 8 dp closer to the photo.
            Spacer(Modifier.height(18.dp))
            val bylineAlpha by animateFloatAsState(
                targetValue = if (pinching) 0f else 1f,
                animationSpec = tween(300),
                label = "history zoom fade"
            )
            Box(Modifier.fillMaxWidth().height(44.dp).offset(y = (-8).dp).alpha(bylineAlpha),
                contentAlignment = Alignment.Center) {
                if (currentMoment != null) MomentFeedByline(viewModel, currentMoment, currentUser.uid,
                    currentUser.displayName.ifBlank { currentUser.username }, isActive)
            }

            Spacer(modifier = Modifier.weight(1f))

            Spacer(Modifier.height(footerHeight))
        }

        if (menuAction == "menu" && currentMoment != null) {
            MomentActionsSheet(currentMoment, currentMoment.userUid == currentUser.uid,
                onDismiss = { menuAction = null }, onAction = { menuAction = it }, ambientBase = ambientBase)
        }
        if (menuAction == "delete" && currentMoment != null) {
            val moment = currentMoment
            var deleting by remember(moment.id) { mutableStateOf(false) }
            DeleteMomentDialog("Xóa khoảnh khắc?", deleting, onDismiss = { menuAction = null }) { globally ->
                deleting = true
                deletion.begin(pages)
                viewModel.deleteMoment(moment, globally,
                    onSuccess = {
                        deletion.success(moment.id)
                        deleting = false
                        menuAction = null
                    },
                    onError = { err ->
                        deletion.clear()
                        deleting = false
                        com.locket.app.designsystem.components.reportFailure("Lỗi: $err")
                    })
            }
        }
        if (menuAction != null && menuAction != "menu" && menuAction != "delete" && currentMoment != null) {
            val moment = currentMoment
            val isOwn = moment.userUid == currentUser.uid
            val firstName = moment.userName.trim().substringBefore(' ').ifBlank { moment.userUid }
            LocketXDialog(
                onDismissRequest = { menuAction = null },
                title = {
                    Text(
                        text = when (menuAction) {
                            "report" -> "Báo cáo khoảnh khắc?"
                            "hide" -> "Ẩn $firstName?"
                            "block" -> "Chặn $firstName?"
                            else -> "Tùy chọn"
                        },
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    when (menuAction) {
                        "report" -> Text(
                            text = "Khoảnh khắc này sẽ được gửi đi để xem lại. Chủ sở hữu sẽ không được thông báo.",
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        "hide" -> Text(
                            text = "Bạn sẽ không xem Locket của người này nữa và họ sẽ không nhận Locket mới bạn gửi. Họ không được thông báo và hai bạn vẫn ở trong danh sách bạn bè của nhau.",
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        "block" -> Text(
                            text = "Họ sẽ không thể nhắn tin cho bạn, xem các Locket của bạn hoặc gửi lời mời kết bạn nữa. Locket sẽ không thông báo cho họ khi bạn chặn họ.",
                            color = Color.White,
                            fontSize = 15.sp
                        )
                        else -> {}
                    }
                },
                confirmButton = {
                    when (menuAction) {
                        "report" -> DialogAction(destructive = true, onClick = {
                            viewModel.reportMoment(
                                moment = moment,
                                onSuccess = {
                                    showNotice("Đã gửi báo cáo")
                                    menuAction = null
                                },
                                onError = { err ->
                                    com.locket.app.designsystem.components.reportFailure("Lỗi: $err")
                                    menuAction = null
                                }
                            )
                        }) {
                            Text("Báo cáo", fontWeight = FontWeight.Bold)
                        }
                        "hide" -> DialogAction(destructive = true, onClick = {
                            viewModel.hideFriend(
                                userUid = moment.userUid,
                                onSuccess = {
                                    showNotice("Đã ẩn $firstName")
                                    menuAction = null
                                },
                                onError = { err ->
                                    com.locket.app.designsystem.components.reportFailure("Lỗi: $err")
                                    menuAction = null
                                }
                            )
                        }) {
                            Text("Ẩn", fontWeight = FontWeight.Bold)
                        }
                        "block" -> DialogAction(destructive = true, onClick = {
                            viewModel.blockFriend(
                                userUid = moment.userUid,
                                onSuccess = {
                                    showNotice("Đã chặn $firstName")
                                    menuAction = null
                                },
                                onError = { err ->
                                    com.locket.app.designsystem.components.reportFailure("Lỗi: $err")
                                    menuAction = null
                                }
                            )
                        }) {
                            Text("Chặn", fontWeight = FontWeight.Bold)
                        }
                        else -> {}
                    }
                },
                dismissButton = {
                    DialogAction(secondary = true, onClick = { menuAction = null }) {
                        Text("Hủy")
                    }
                }
            )
        }
    }
}
