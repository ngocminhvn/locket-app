package com.locket.app

import android.content.Context
import com.locket.app.feature.capture.GalleryImage
import com.locket.app.feature.capture.SquareCrop
import com.locket.app.feature.camera.decodePostedPhoto
import com.locket.app.core.media.encodeMomentThumbnail
import kotlinx.coroutines.runBlocking
import androidx.test.core.app.ActivityScenario
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.locket.app.core.nativebridge.RustLocketXCore
import com.locket.app.feature.camera.jpegBytesToSquareBitmap
import com.locket.app.integration.widget.WidgetFrameRenderer
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaSmokeTest {
    @Test fun launchAndRecreateWithoutPermissionDialog() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("startup_permissions", Context.MODE_PRIVATE)
        val previous = if (prefs.contains("requested")) prefs.getBoolean("requested", false) else null
        try {
            prefs.edit().putBoolean("requested", true).commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.recreate()
                scenario.onActivity { activity ->
                    val content = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
                    assertTrue(content.childCount > 0)
                }
            }
        } finally {
            val editor = prefs.edit()
            if (previous == null) editor.remove("requested") else editor.putBoolean("requested", previous)
            editor.commit()
        }
    }

    @Test fun galleryCropUsesOriginalPixelsAndPreviewsEncodedBytes() {
        val source = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.RED)
        Canvas(source).drawRect(1200f, 0f, 2400f, 1200f, Paint().apply { color = Color.BLUE })
        val bytes = ByteArrayOutputStream().use {
            check(source.compress(Bitmap.CompressFormat.PNG, 100, it))
            it.toByteArray()
        }
        source.recycle()
        val image = GalleryImage { bytes.inputStream() }
        val editor = image.editor(800).bitmap
        assertTrue(editor.width <= 800)
        for (x in listOf(0, editor.width - editor.height)) {
            val selected = image.select(editor, SquareCrop(x, 0, editor.height))
            assertEquals(1200, selected.bitmap.width)
            assertNull(selected.original)
            val payload = runBlocking { encodeMomentThumbnail(selected.bitmap, selected.original) }
            val preview = decodePostedPhoto(payload, 1200)
            val posted = android.graphics.BitmapFactory.decodeByteArray(payload, 0, payload.size)
            assertTrue(preview.sameAs(posted))
            val pixel = preview.getPixel(600, 600)
            assertTrue(if (x == 0) Color.red(pixel) > 200 else Color.blue(pixel) > 200)
            selected.bitmap.recycle()
            preview.recycle()
            posted.recycle()
        }
        editor.recycle()
    }

    @Test fun uneditedSquareKeepsOriginalBytes() {
        val source = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.GREEN)
        val bytes = ByteArrayOutputStream().use {
            check(source.compress(Bitmap.CompressFormat.PNG, 100, it))
            it.toByteArray()
        }
        source.recycle()
        val image = GalleryImage { bytes.inputStream() }
        val editor = image.editor(800).bitmap
        val selected = image.select(editor, SquareCrop(0, 0, 96))
        val payload = runBlocking { encodeMomentThumbnail(selected.bitmap, selected.original) }
        assertArrayEquals(bytes, payload)
        editor.recycle()
    }

    @Test fun exifRotationMapsEditorCropToOriginal() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = java.io.File.createTempFile("rotation", ".jpg", context.cacheDir)
        try {
            val source = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888)
            source.eraseColor(Color.RED)
            Canvas(source).drawRect(800f, 0f, 1600f, 800f, Paint().apply { color = Color.BLUE })
            file.outputStream().use { check(source.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            source.recycle()
            android.media.ExifInterface(file.path).apply {
                setAttribute(android.media.ExifInterface.TAG_ORIENTATION, "6")
                saveAttributes()
            }
            val image = GalleryImage.from(context, android.net.Uri.fromFile(file))
            val editor = image.editor(800).bitmap
            assertEquals(editor.width * 2, editor.height)
            val bottom = image.select(editor, SquareCrop(0, editor.width, editor.width))
            assertEquals(800, bottom.bitmap.width)
            assertTrue(Color.blue(bottom.bitmap.getPixel(400, 400)) > 200)
            bottom.bitmap.recycle()
            editor.recycle()
        } finally { file.delete() }
    }

    @Test fun feedReusesOnlyAnIdlePlayer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val pool = com.locket.app.feature.moment.FeedVideoPool()
            val player = androidx.media3.exoplayer.ExoPlayer.Builder(instrumentation.targetContext).build()
            pool.giveBack(player)
            assertSame(player, pool.take())
            assertNull(pool.take())
            pool.giveBack(player)
            pool.setActive(false)
            assertNull(pool.take())
        }
    }

    @Test fun cameraCropAndMirror() {
        val source = Bitmap.createBitmap(128, 64, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.RED)
        Canvas(source).drawRect(64f, 0f, 128f, 64f, Paint().apply { color = Color.BLUE })
        val bytes = ByteArrayOutputStream().use {
            check(source.compress(Bitmap.CompressFormat.JPEG, 100, it))
            it.toByteArray()
        }
        source.recycle()
        val image = jpegBytesToSquareBitmap(bytes, 0, true)
        try {
            assertEquals(64, image.width)
            assertEquals(64, image.height)
            assertTrue(Color.blue(image.getPixel(16, 32)) > 200)
            assertTrue(Color.red(image.getPixel(48, 32)) > 200)
        } finally {
            image.recycle()
        }
    }

    @Test fun widgetFrameAppliesToRemoteViews() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val frame = WidgetFrameRenderer.render(1, 160f, 24f, WidgetFrameRenderer.settings(context))
        try {
            assertEquals(0, Color.alpha(frame.getPixel(80, 80)))
            assertTrue(Color.alpha(frame.getPixel(80, 1)) > 0)
            instrumentation.runOnMainSync {
                val views = RemoteViews(context.packageName, R.layout.widget_locketx)
                views.setImageViewBitmap(R.id.widget_image, frame)
                val root = views.apply(context, FrameLayout(context))
                assertNotNull(root.findViewById<ImageView>(R.id.widget_image).drawable)
            }
        } finally {
            frame.recycle()
        }
    }

    @Test fun nativeFeedPreservesIdentityAndUnicode() {
        val body = """{"result":{"status":200,"sync_token":"tok","data":{"data":[
            {"canonical_uid":"m1","user":"u1","thumbnail_url":"https://t/1","caption":"Ảnh 🌙",
             "date":{"_seconds":1765500000,"_nanoseconds":123456789}},
            {"canonical_uid":"m1","user":"u1","thumbnail_url":"https://t/1","date":{"_seconds":1}}
        ]}}}"""
        val feed = RustLocketXCore.parseFeed(body.toByteArray(), 1765500010L)
        assertEquals("tok", feed.syncToken)
        val item = feed.moments.single()
        assertEquals("m1", item.id)
        assertEquals("u1", item.userUid)
        assertEquals("Ảnh 🌙", item.caption)
        assertEquals(123, item.timestampSubsecondMs)
    }
}
