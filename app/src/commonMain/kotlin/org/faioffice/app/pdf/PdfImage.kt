/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.ui.graphics.ImageBitmap
import org.faioffice.engines.pdf.PdfBitmap

/**
 * The engine's pixels as an image the canvas draws, made off the main thread; the [PdfBitmap] array is garbage
 * afterwards, so the cache holds one copy of each tile. Android: a hardware bitmap (pixels in graphics memory
 * only); Skia platforms: a raster bitmap whose pixels are one native copy (no intermediate image).
 */
expect fun PdfBitmap.toImageBitmap(): ImageBitmap

/**
 * Frees the pixels of an image made by [toImageBitmap] now instead of when the garbage collector finds it (P4.3:
 * the tile cache's evictions). Called on the main thread once the image is out of the cache, so no later frame
 * draws it; a frame already recorded keeps its own reference to the pixels. Android leaves hardware bitmaps to the
 * system (the render thread may still hold them).
 */
expect fun ImageBitmap.release()

private const val SHIFT_GREEN = 8
private const val SHIFT_RED = 16
private const val SHIFT_ALPHA = 24

/**
 * `0xAARRGGBB` pixels as bytes in B, G, R, A order: Skia's native 32-bit layout on little-endian machines
 * (`ColorType.BGRA_8888`), every platform the app runs on. Written into [out] (at least 4 bytes per pixel), so a
 * converter can reuse one array instead of making a new one per tile.
 */
internal fun argbToBgraBytes(
    argb: IntArray,
    out: ByteArray = ByteArray(argb.size * BYTES_PER_PIXEL),
): ByteArray {
    require(out.size >= argb.size * BYTES_PER_PIXEL) { "${out.size} bytes for ${argb.size} pixels" }
    var o = 0
    for (pixel in argb) {
        out[o] = pixel.toByte()
        out[o + 1] = (pixel ushr SHIFT_GREEN).toByte()
        out[o + 2] = (pixel ushr SHIFT_RED).toByte()
        out[o + 3] = (pixel ushr SHIFT_ALPHA).toByte()
        o += BYTES_PER_PIXEL
    }
    return out
}

internal const val BYTES_PER_PIXEL = 4

/** The tile cache cap on this platform ([PdfViewerState.CACHE_BYTES]): at most the 64 MB of MASTER_SPEC section 7. */
internal expect val pdfCacheBytes: Long
