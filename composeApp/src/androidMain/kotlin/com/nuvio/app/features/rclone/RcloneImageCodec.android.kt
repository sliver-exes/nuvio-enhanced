package com.nuvio.app.features.rclone

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.ByteArrayOutputStream

internal actual fun encodeJpeg(image: ImageBitmap, quality: Int): ByteArray? = runCatching {
    val out = ByteArrayOutputStream()
    if (image.asAndroidBitmap().compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null
}.getOrNull()
