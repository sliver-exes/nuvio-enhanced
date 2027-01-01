package com.nuvio.app.core.ui

import coil3.ImageLoader
import coil3.decode.BitmapFactoryDecoder
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.Options

/**
 * Decodes animated GIF/WebP as a single still frame (BitmapFactory never animates), so a cover
 * that must not animate does not run an AnimatedImageDrawable. Any other type falls through to
 * the regular decoders (SVG, static formats).
 */
internal object FirstFrameDecoderFactory : Decoder.Factory {
    private val delegate = BitmapFactoryDecoder.Factory()

    override fun create(
        result: SourceFetchResult,
        options: Options,
        imageLoader: ImageLoader,
    ): Decoder? {
        val mime = result.mimeType
        return if (mime == "image/gif" || mime == "image/webp") {
            delegate.create(result, options, imageLoader)
        } else {
            null
        }
    }
}
