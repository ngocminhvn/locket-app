plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// Capture profiles locally with a side-by-side package and no push registration.
val profileCapture = providers.gradleProperty("locketXProfileCapture").orNull == "true"
// Both distribution channels enable FCM when a real Firebase config is supplied.
val pushConfigured = !profileCapture && file("google-services.json").isFile
val pushDiagnostic = providers.environmentVariable("LOCKET_FCM_DIAGNOSTIC").orNull == "true"
if (pushConfigured) apply(plugin = "com.google.gms.google-services")

// The default published identity is com.locket.app. Firebase Installations
// signs requests with the installed package name, and the original project's
// API key rejects anything other than com.locket.Locket. SignatureKiller
// rewrites only the FIS X-Android-Package header (--fis-package), so the
// original sender still issues FCM tokens for this renamed package.
// Set LOCKET_APPLICATION_ID=com.locket.Locket to build the original identity.
val applicationIdOverride = if (profileCapture) "com.locket.app.profile" else
    providers.environmentVariable("LOCKET_APPLICATION_ID")
        .orNull?.trim()?.takeIf { it.isNotEmpty() } ?: "com.locket.app"

// Push isolation: the server keeps one chat-notification token per account,
// so only the published identities may register one. Side variants (any
// other applicationId, e.g. com.locket.app.fpsdiag) ship with the FCM
// service/job disabled in the manifest and are blocked again at runtime by
// PushBridge.isPushAllowed.
val pushAllowedIdentity = applicationIdOverride in setOf("com.locket.app", "com.locket.Locket")

android {
    sourceSets.named("main") {
        kotlin.directories += if (pushConfigured) "src/pushDev/kotlin" else "src/pushDisabled/kotlin"
    }
    namespace = "com.locket.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = applicationIdOverride
        manifestPlaceholders["locketXFcmEnabled"] = (pushConfigured && pushAllowedIdentity).toString()
        buildConfigField("boolean", "FCM_DIAGNOSTIC", pushDiagnostic.toString())
        minSdk = 26
        targetSdk = when (providers.gradleProperty("locketTestTarget").orNull) {
            "35" -> 35
            null, "36" -> 36
            else -> error("Only Android targets 35 and 36 are supported")
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val buildNumber = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        versionCode = buildNumber
        val suffix = if (providers.environmentVariable("LOCKET_CHANNEL").orNull == "release") "R" else "dev"
        versionName = "1.0.$buildNumber$suffix"

    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
        if (profileCapture) {
            create("profileCapture") {
                initWith(getByName("release"))
                isDebuggable = false
                isMinifyEnabled = false
                isShrinkResources = false
                signingConfig = signingConfigs.getByName("debug")
                matchingFallbacks += "release"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // com.google.android.recaptcha:recaptcha requires desugared java.util
        // APIs on minSdk 26.
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/LICENSE", "META-INF/LICENSE.txt", "META-INF/NOTICE", "META-INF/NOTICE.txt")
        }
    }
}

dependencies {
    // Keep the legacy registration-token API for compatibility with the observed callable.
    if (pushConfigured) {
        implementation("com.google.firebase:firebase-messaging:25.0.2")
        // FCM transitively resolves a legacy Fragment; Activity Result lint requires >= 1.3.
        implementation("androidx.fragment:fragment:1.8.9")
    }
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-collections-immutable:0.5.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.activity:activity-compose:1.13.1")

    implementation("androidx.compose.foundation:foundation")

    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // Pin the verified Expressive component APIs and behavior independently of the Compose BOM.
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.emoji2:emoji2-emojipicker:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")

    // CameraX
    val cameraxVersion = "1.7.0"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    implementation("androidx.camera:camera-video:$cameraxVersion")
    implementation("androidx.camera:camera-extensions:$cameraxVersion")
    // CameraX exposes ListenableFuture in its public APIs. Provide the actual
    // class on both compile and runtime classpaths (not the empty conflict marker).
    implementation("com.google.guava:guava:33.8.0-android")

    // Coil 3 for Compose image loading; network fetcher is a separate artifact.
    implementation("io.coil-kt.coil3:coil-compose:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    // Bundled offline models; detectors are instantiated only in the still-photo editor.

    // Network & JSON
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.tukaani:xz:1.10")
    implementation("com.google.code.gson:gson:2.15.0")

    // reCAPTCHA Enterprise tokens for the callables whose original client sends
    // a body `recaptcha_token` when Firebase App Check is unavailable.
    implementation("com.google.android.recaptcha:recaptcha:18.8.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    // Authenticated Firestore Listen (existing REST session; no second sign-in).
    implementation("com.google.api.grpc:grpc-google-cloud-firestore-v1:3.44.0")
    implementation("io.grpc:grpc-okhttp:1.81.0")
    val media3Version = "1.11.2"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-transformer:$media3Version")
    implementation("androidx.media3:media3-datasource:$media3Version")
    implementation("androidx.media3:media3-database:$media3Version")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")

    // QR that cho link moi (ZXing core — chi core, khong them lib thua)
    implementation("com.google.zxing:core:3.5.4")

    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")

    // Pure JVM regression tests
    testImplementation("junit:junit:4.13.2")

    // Room: cache that (SQLite) cho moments/ban be/tro chuyen,
    // thay SharedPreferences JSON lam nguon hien thi chinh
    val roomVersion = "2.8.5"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

}
