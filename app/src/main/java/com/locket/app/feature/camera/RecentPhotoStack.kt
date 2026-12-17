package com.locket.app.feature.camera

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.locket.app.designsystem.icons.ReferenceGlyph
import com.locket.app.designsystem.icons.ReferenceIcon

/**
 * The original app's gallery button: a stack of the two newest photos in the
 * device library. Nothing is copied or persisted; only two 128 px thumbnails
 * are kept in RAM, keyed by account uid so a previous account's stack never
 * shows for the next one.
 */
object RecentPhotoStackStore {
    private val _state = MutableStateFlow<Pair<String, List<Bitmap>>?>(null)
    val state: StateFlow<Pair<String, List<Bitmap>>?> = _state.asStateFlow()

    private val loadMutex = Mutex()

    /** Full library access only; Android 14 "selected photos" does not count. */
    fun hasFullAccess(context: Context): Boolean {
        val permission = when {
            Build.VERSION.SDK_INT >= 33 -> Manifest.permission.READ_MEDIA_IMAGES
            else -> Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun hasLimitedAccess(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 34 &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            ) == PackageManager.PERMISSION_GRANTED

    /** The exact permission set the original requests. */
    fun permissionsToRequest(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun primaryPermission(): String = permissionsToRequest().first()

    suspend fun refresh(context: Context, uid: String) {
        if (uid.isBlank() || !hasFullAccess(context)) {
            _state.value = null
            return
        }
        loadMutex.withLock {
            // Permission or account may have changed while waiting.
            if (!hasFullAccess(context)) {
                _state.value = null
                return
            }
            val loaded = try {
                withContext(Dispatchers.IO) { loadNewestTwo(context) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (loaded == null) {
                // A failed reload keeps the previous stack for this account,
                // matching the original; it never shows another account's.
                if (_state.value?.first != uid) _state.value = null
                return
            }
            if (!hasFullAccess(context)) {
                _state.value = null
                return
            }
            val old = _state.value
            val unchanged = old?.first == uid && old.second.size == loaded.size &&
                old.second.zip(loaded).all { (a, b) -> a.sameAs(b) }
            // Keeping the identical list avoids a pointless crossfade.
            if (!unchanged) _state.value = uid to loaded
        }
    }

    private fun loadNewestTwo(context: Context): List<Bitmap> {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = if (Build.VERSION.SDK_INT >= 29) {
            "${MediaStore.Images.Media.IS_PENDING} = 0"
        } else {
            null
        }
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC, " +
            "${MediaStore.Images.Media._ID} DESC"
        val cursor = if (Build.VERSION.SDK_INT >= 30) {
            val args = Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
                putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 2)
            }
            context.contentResolver.query(collection, projection, args, null)
        } else {
            context.contentResolver.query(collection, projection, selection, null, sortOrder)
        }
        val uris = mutableListOf<Uri>()
        cursor?.use {
            val idColumn = it.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            while (uris.size < 2 && it.moveToNext()) {
                uris += ContentUris.withAppendedId(collection, it.getLong(idColumn))
            }
        }
        return uris.map { uri -> loadThumbnail(context, uri) }
    }

    private fun loadThumbnail(context: Context, uri: Uri): Bitmap = when {
        Build.VERSION.SDK_INT >= 29 ->
            context.contentResolver.loadThumbnail(uri, Size(128, 128), null)
        else -> decodeSampledWithExif(context, uri)
    }

    private fun decodeSampledWithExif(context: Context, uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 128) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: error("Cannot decode $uri")
        val orientation = context.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postScale(-1f, 1f); matrix.postRotate(270f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postScale(-1f, 1f); matrix.postRotate(90f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            else -> return decoded
        }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (rotated !== decoded) decoded.recycle()
        return rotated
    }
}

@Composable
fun RecentPhotoStackButton(photos: List<Bitmap>, modifier: Modifier = Modifier) {
    val hasStack = photos.size >= 2
    val iconAlpha by animateFloatAsState(
        targetValue = if (hasStack) 0f else 1f,
        animationSpec = tween(220),
        label = "library arrival"
    )
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(hasStack) {
        if (hasStack) {
            reveal.animateTo(1f, spring(dampingRatio = 0.76277006f, stiffness = 110f))
        } else {
            reveal.snapTo(0f)
        }
    }
    // Crossfade when the newest photos change under an already visible stack.
    var displayed by remember { mutableStateOf(photos) }
    var previous by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
    val listAlpha = remember { Animatable(1f) }
    LaunchedEffect(photos) {
        if (photos !== displayed) {
            previous = displayed
            displayed = photos
            listAlpha.snapTo(0f)
            listAlpha.animateTo(1f, tween(220))
        }
    }
    val stackAlpha = 1f - iconAlpha
    Box(modifier.size(44.dp)) {
        if (iconAlpha > 0f) {
            Canvas(Modifier.size(44.dp).alpha(iconAlpha)) {
                val dp = size.width / 44f
                withTransform({
                    translate(-4f * dp, -4f * dp)
                    rotate(-12f, Offset(size.width / 2f, size.height / 2f))
                }) {
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(size.width / 2f - 17.5f * dp, size.height / 2f - 17.5f * dp),
                        size = ComposeSize(35f * dp, 35f * dp),
                        cornerRadius = CornerRadius(8.5f * dp),
                        style = Stroke(width = 3f * dp)
                    )
                }
            }
            ReferenceIcon(
                ReferenceGlyph.Gallery, null, Color.White,
                Modifier.size(44.dp).alpha(iconAlpha)
            )
        }
        if (stackAlpha > 0f) {
            if (previous.size >= 2 && listAlpha.value < 1f) {
                PhotoStackCanvas(previous, reveal.value, stackAlpha * (1f - listAlpha.value))
            }
            if (displayed.size >= 2) {
                PhotoStackCanvas(displayed, reveal.value, stackAlpha * listAlpha.value)
            }
        }
    }
}

@Composable
private fun PhotoStackCanvas(photos: List<Bitmap>, reveal: Float, alpha: Float) {
    val images = remember(photos) { photos.map { it.asImageBitmap() } }
    Canvas(Modifier.size(44.dp).alpha(alpha)) {
        val dp = size.width / 44f
        val inset = 2f * dp
        val photoPx = 40f * dp
        val corner = CornerRadius(7f * dp)
        val center = Offset(size.width / 2f, size.height / 2f)
        // Second newest behind, shifted up-left and rotated as it reveals.
        withTransform({
            translate(-8f * dp * reveal, -6f * dp * reveal)
            rotate(-12f, center)
        }) {
            drawStackPhoto(images[1], inset, photoPx, corner)
        }
        // Newest in front, with the black gap separating the two photos.
        drawStackPhoto(images[0], inset, photoPx, corner)
        drawRoundRect(
            color = Color.Black,
            topLeft = Offset(inset, inset),
            size = ComposeSize(photoPx, photoPx),
            cornerRadius = corner,
            style = Stroke(width = 3f * dp)
        )
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStackPhoto(
    image: ImageBitmap,
    inset: Float,
    photoPx: Float,
    corner: CornerRadius
) {
    val path = Path().apply {
        addRoundRect(
            androidx.compose.ui.geometry.RoundRect(
                Rect(Offset(inset, inset), ComposeSize(photoPx, photoPx)), corner
            )
        )
    }
    clipPath(path) {
        val side = minOf(image.width, image.height)
        drawImage(
            image = image,
            srcOffset = IntOffset((image.width - side) / 2, (image.height - side) / 2),
            srcSize = IntSize(side, side),
            dstOffset = IntOffset(inset.toInt(), inset.toInt()),
            dstSize = IntSize(photoPx.toInt(), photoPx.toInt())
        )
    }
}
