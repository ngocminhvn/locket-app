# Source map

Generated from the working tree after the feature-first refactor (2026-12-17).
Paths are relative to `app/src/main/java/com/locket/app/`. Package names keep the
`com.locket.app` prefix; only the brand name in identifiers became LocketX.

## `(root)/` (1 files)

- `MainActivity.kt`

## `app/` (2 files)

- `LocketXApplication.kt`
- `LocketXViewModel.kt`

## `app/navigation/` (3 files)

- `HomePagerScreen.kt`
- `ReactionBurst.kt`
- `RootNavigation.kt`

## `app/session/` (2 files)

- `AccountSwitcherDialog.kt`
- `SessionActions.kt`

## `core/common/` (3 files)

- `ChatTimeFormat.kt`
- `DiagnosticRedaction.kt`
- `JsonObjectExtensions.kt`

## `core/database/` (4 files)

- `LocketXCache.kt`
- `LocketXDao.kt`
- `LocketXDatabase.kt`
- `LocketXEntities.kt`

## `core/media/` (7 files)

- `AdaptiveVideoEncoding.kt`
- `AvatarImages.kt`
- `MomentPhotoEncoding.kt`
- `MotionPhotoImport.kt`
- `NativeVideoMirror.kt`
- `PhotoRequests.kt`
- `SquareVideoGlBridge.kt`

## `core/model/` (9 files)

- `AvatarFallback.kt`
- `Birthday.kt`
- `CaptionOverlays.kt`
- `CaptionWeatherSymbol.kt`
- `LinkCaption.kt`
- `Models.kt`
- `MomentVideoLimits.kt`
- `UploadCaption.kt`
- `WeatherStyle.kt`

## `core/nativebridge/` (1 files)

- `RustLocketXCore.kt`

## `core/network/` (27 files)

- `ApiTransport.kt`
- `AuthApi.kt`
- `ChatActionsApi.kt`
- `ChatApi.kt`
- `DeleteConfirmation.kt`
- `FeedApi.kt`
- `FirestoreFields.kt`
- `FirestoreListen.kt`
- `FriendsApi.kt`
- `GroupChatApi.kt`
- `LocketXApiClient.kt`
- `MediaUploadApi.kt`
- `MomentAudience.kt`
- `NotificationTokenPayload.kt`
- `PostMomentResponse.kt`
- `ProfileApi.kt`
- `ProfileNameCache.kt`
- `PublicLocketXInvite.kt`
- `PushApi.kt`
- `RealtimeApi.kt`
- `RecaptchaTokens.kt`
- `ResumableVideoUpload.kt`
- `RollcallApi.kt`
- `SocialApi.kt`
- `StreakApi.kt`
- `ThumbnailDigest.kt`
- `VideoUploadPolicy.kt`

## `core/storage/` (4 files)

- `AvatarProfiles.kt`
- `OwnAvatarStore.kt`
- `SecureSessionTokens.kt`
- `SessionManager.kt`

## `designsystem/ambient/` (3 files)

- `AmbientPalette.kt`
- `HomeAmbientBackground.kt`
- `MomentColors.kt`

## `designsystem/components/` (10 files)

- `FailureDetails.kt`
- `FeedBottomBar.kt`
- `HeaderChrome.kt`
- `LocketXInputField.kt`
- `LocketXScaffold.kt`
- `LocketXStates.kt`
- `LocketXTopBar.kt`
- `ProfileAvatar.kt`
- `ShutterButton.kt`
- `SkeletonAsyncImage.kt`

## `designsystem/glass/` (2 files)

- `LiquidGlass.kt`
- `LocketXNavigationGlass.kt`

## `designsystem/icons/` (1 files)

- `LocketXReferenceIcons.kt`

## `designsystem/motion/` (3 files)

- `LocketXMotion.kt`
- `LocketXSheetMotion.kt`
- `MomentGridTransition.kt`

## `designsystem/theme/` (5 files)

- `Color.kt`
- `FontStylePrefs.kt`
- `Theme.kt`
- `Tokens.kt`
- `Type.kt`

## `feature/auth/` (2 files)

- `LoginScreen.kt`
- `WelcomeScreen.kt`

## `feature/camera/` (8 files)

- `Camera2Backend.kt`
- `Camera2Support.kt`
- `CameraEnginePreference.kt`
- `CameraLook.kt`
- `CameraScreen.kt`
- `CameraSettings.kt`
- `CameraXSupport.kt`
- `RecentPhotoStack.kt`

## `feature/caption/` (20 files)

- `CaptionClockFace.kt`
- `CaptionClockTime.kt`
- `CaptionColorPalette.kt`
- `CaptionHttp.kt`
- `CaptionLocationData.kt`
- `CaptionPickerSheet.kt`
- `CaptionSnapshot.kt`
- `CaptionWeatherData.kt`
- `CaptionWeatherFace.kt`
- `CustomCaptionSheet.kt`
- `DecorativeCaptionCatalog.kt`
- `LocationCaptionCatalog.kt`
- `LocationCaptionDialog.kt`
- `MomentMusicPreviewSheet.kt`
- `MusicCaptionCatalog.kt`
- `MusicCaptionDialog.kt`
- `SpotifyCaption.kt`
- `SpotifyNowPlaying.kt`
- `WeatherDecoration.kt`
- `WidgetCaptionRenderer.kt`

## `feature/capture/` (9 files)

- `BoothTemplates.kt`
- `CreativeCapture.kt`
- `CreativePhotoEditor.kt`
- `DevelopingMediaOverlay.kt`
- `GalleryPhotoCrop.kt`
- `MomentReviewComponents.kt`
- `MomentReviewSlots.kt`
- `ReviewedMomentSend.kt`
- `StillPhotoStudio.kt`

## `feature/chat/` (13 files)

- `ChatComponents.kt`
- `ChatDetailScreen.kt`
- `ChatMessageBubble.kt`
- `ChatMomentIndex.kt`
- `ChatSync.kt`
- `ConversationsScreen.kt`
- `GroupChatComponents.kt`
- `GroupMemberPicker.kt`
- `GroupMemberProfiles.kt`
- `GroupMessageBubble.kt`
- `GroupUnread.kt`
- `GroupsBrowseDialog.kt`
- `SocialJson.kt`

## `feature/feed/` (6 files)

- `FeedSync.kt`
- `HomeGridScreen.kt`
- `MomentDelta.kt`
- `MomentIndex.kt`
- `MomentPrefetch.kt`
- `MomentPrefetchPlan.kt`

## `feature/friends/` (3 files)

- `FriendFilterSheet.kt`
- `FriendsScreen.kt`
- `SocialSync.kt`

## `feature/history/` (8 files)

- `HistoryIndex.kt`
- `HistoryScreen.kt`
- `MemoryCalendar.kt`
- `PendingMomentPreviews.kt`
- `RewindExportDialog.kt`
- `RewindHistory.kt`
- `RewindPicks.kt`
- `RewindVideoExporter.kt`

## `feature/moment/` (11 files)

- `DeleteMomentDialog.kt`
- `FeedOverlays.kt`
- `HomeMomentScreen.kt`
- `MomentActionsSheet.kt`
- `MomentActivity.kt`
- `MomentActivityActions.kt`
- `MomentEmojiSheet.kt`
- `MomentFeedByline.kt`
- `MomentOverlayPill.kt`
- `MomentVideo.kt`
- `PhotoZoom.kt`

## `feature/profile/` (9 files)

- `BirthdayEditDialog.kt`
- `BlockedUsersSheet.kt`
- `GeneralProfileSettings.kt`
- `ProfileComponents.kt`
- `ProfileEditDialogs.kt`
- `ProfileQrShare.kt`
- `ProfileScreen.kt`
- `ProfileSettingsRow.kt`
- `ProfileSync.kt`

## `feature/rollcall/` (2 files)

- `RollcallBrowseDialog.kt`
- `RollcallUpload.kt`

## `feature/settings/` (7 files)

- `AppPermissionSettings.kt`
- `AppearancePrefs.kt`
- `AppearanceSheet.kt`
- `FreeFeaturesScreen.kt`
- `ModCenterDialogs.kt`
- `ModCenterSettings.kt`
- `WidgetFramePreview.kt`

## `feature/streak/` (3 files)

- `StreakRecovery.kt`
- `StreakRecoverySetting.kt`
- `StreakSync.kt`

## `feature/upload/` (6 files)

- `MomentMediaTransfer.kt`
- `MomentOutboxJob.kt`
- `MomentUploadRecovery.kt`
- `MomentUploadStore.kt`
- `UploadCoordinator.kt`
- `VideoUploadSettings.kt`

## `integration/push/` (4 files)

- `ChatNotificationJob.kt`
- `FriendRequestPushJob.kt`
- `NotificationAppearance.kt`
- `PushRoute.kt`

## `integration/update/` (1 files)

- `UpdateManager.kt`

## `integration/widget/` (7 files)

- `LocketXWidgetProvider.kt`
- `LocketXWidgetUpdater.kt`
- `MomentBadgeStore.kt`
- `WidgetConfigActivity.kt`
- `WidgetFrameRenderer.kt`
- `WidgetRefreshJob.kt`
- `WidgetRefreshReceiver.kt`

## Other source sets

- `app/src/pushDev/` — Firebase push variant (`integration/push/`).
- `app/src/pushDisabled/` — no-FCM fallback with the same class names.
- `app/src/profileCapture/` — profile-capture variant selected by `-PlocketXProfileCapture=true`.
- `app/src/test/` — unit tests mirroring the main packages.
- `rust-core/src/` — Rust native core; JNI symbols target `core.nativebridge.RustLocketXCore`.
