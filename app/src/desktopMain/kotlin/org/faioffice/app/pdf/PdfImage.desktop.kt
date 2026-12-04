/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import org.faioffice.engines.pdf.PdfBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

/**
 * One native copy per tile: the bytes go straight into a Skia bitmap (installPixels copies them into native memory
 * the bitmap owns). Image.makeRaster + toComposeImageBitmap made a second native copy and left the first to the
 * garbage collector, which on a quiet heap kept hundreds of MB of tile pixels alive (P4.3 budget run).
 */
actual fun PdfBitmap.toImageBitmap(): ImageBitmap {
    val bytes = BgraBuffers.take(width * height * BYTES_PER_PIXEL)
    try {
        argbToBgraBytes(argb, bytes)
        val bitmap = Bitmap()
        val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        if (!bitmap.installPixels(info, bytes, width * BYTES_PER_PIXEL)) {
            bitmap.close()
            error("Skia refused a $width x $height bitmap")
        }
        bitmap.setImmutable()
        return bitmap.asComposeImageBitmap()
    } finally {
        BgraBuffers.give(bytes)
    }
}

actual fun ImageBitmap.release() = asSkiaBitmap().close()

/**
 * Conversion arrays kept for reuse, each exactly one image's size (Skia copies the whole array): a handful, since at
 * most two tiles convert at a time (TileLoader), so tiles do not leave a megabyte of garbage each on the heap.
 */
private object BgraBuffers {
    private const val KEEP = 4
    private val free = ArrayDeque<ByteArray>()

    fun take(size: Int): ByteArray =
        synchronized(this) { free.firstOrNull { it.size == size }?.also { free.remove(it) } } ?: ByteArray(size)

    fun give(buffer: ByteArray) =
        synchronized(this) {
            free.addFirst(buffer)
            while (free.size > KEEP) free.removeLast()
        }
}

// 40 MB: PDF viewing within the 300 MB desktop RAM budget (native Ubuntu, 64 MB gave 320 MB PSS; owner 04.12.2026).
internal actual val pdfCacheBytes: Long = 40L * 1024 * 1024
