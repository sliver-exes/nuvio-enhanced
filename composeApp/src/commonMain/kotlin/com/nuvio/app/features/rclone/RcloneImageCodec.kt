package com.nuvio.app.features.rclone

import androidx.compose.ui.graphics.ImageBitmap

/** JPEG bytes of a decoded frame, for the thumbnail cache; null when the platform cannot encode it. */
internal expect fun encodeJpeg(image: ImageBitmap, quality: Int): ByteArray?
