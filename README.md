<div align="center">

# 💛 LocketX for Android

**An open-source, unofficial native Android client for LocketX Camera.**

Built with Kotlin, Jetpack Compose and Rust.

[![Download APK](https://img.shields.io/badge/Download-APK-FFB703?style=for-the-badge&logo=android&logoColor=black)](https://ngocminhvn.github.io/locket-app/)

[![Build](https://github.com/ngocminhvn/locket-app/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/ngocminhvn/locket-app/actions/workflows/build.yml)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](https://github.com/ngocminhvn/locket-app)
[![Kotlin](https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Rust](https://img.shields.io/badge/Rust-000000?logo=rust&logoColor=white)](https://www.rust-lang.org/)
[![License](https://img.shields.io/badge/License-GPL--3.0--only-blue)](LICENSE)

[Download](https://ngocminhvn.github.io/locket-app/) · [Features](#features) · [Report a bug](https://github.com/ngocminhvn/locket-app/issues)

</div>

---

## About

An independent native Android client for the existing LocketX service. Sign in with an existing LocketX account; registration is not supported. Android 8.0+ (API 26).

## Download

[Download the latest APK](https://ngocminhvn.github.io/locket-app/) — no personal Firebase or Cloudflare setup is needed for the distributed APK.

| Channel | Version | Check in Mod Center |
| --- | --- | --- |
| Release | `1.0.<build>R` | Tap the app version |
| Dev | `1.0.<build>dev` | Long-press the app version |

Automatic update checks are Release-only. Dev and Release use the same repository signing certificate. The updater pins the actual repository release certificate, checks package/version and download SHA-256, and leaves final signature enforcement to Android. Older builds using runtime certificate comparison may need one manual update with the same repository signing key. If you installed a build that checks the former /locket/ Pages URL, download and install a current signed APK over it once to migrate the updater.

## Features

- CameraX photo/video capture, instant preview, adaptive WebP and gallery import.
- Moments, photo grid, captions, reactions, memories, Rollcall and Rewind.
- Friends, group chats, Firestore realtime and configurable home-screen widgets.
- Compose glass navigation, Mod Center, camera settings and font customization.
- Kotlin + Rust/JNI, Room/SQLite, Coil, Media3, R8 and baseline profile.
- Rust pixel kernel for the photo editor and effects, typed JSON parsing,
  adaptive WebP quality prediction and lifecycle-aware UI state.

## Contributing

See [AGENT.md](AGENT.md) for architecture and development rules. Report reproducible issues with the app version and device details; redact credentials and private data.

## License

The project's own licensable code is [GPL-3.0-only](LICENSE). Earlier grants and third-party licenses remain valid. This is an unofficial client, not affiliated with LocketX Camera.

## Topics

[`locket`](https://github.com/topics/locket) · [`locket-camera`](https://github.com/topics/locket-camera) · [`locket-widget`](https://github.com/topics/locket-widget) · [`android`](https://github.com/topics/android) · [`android-app`](https://github.com/topics/android-app) · [`kotlin`](https://github.com/topics/kotlin) · [`rust`](https://github.com/topics/rust) · [`jni`](https://github.com/topics/jni) · [`jetpack-compose`](https://github.com/topics/jetpack-compose) · [`material3`](https://github.com/topics/material3) · [`camerax`](https://github.com/topics/camerax) · [`firebase`](https://github.com/topics/firebase) · [`firestore`](https://github.com/topics/firestore) · [`room-database`](https://github.com/topics/room-database) · [`open-source`](https://github.com/topics/open-source) · [`unofficial-client`](https://github.com/topics/unofficial-client) · [`gpl-3`](https://github.com/topics/gpl-3)
