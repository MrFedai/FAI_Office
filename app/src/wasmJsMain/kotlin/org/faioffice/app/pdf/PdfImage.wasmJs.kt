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

// The Web has no PDF engine before Phase 10 (P4.2 stub); the conversion is here so the canvas compiles everywhere.
// As on the desktop: one copy of the pixels, in a Skia bitmap the cache releases on eviction.
actual fun PdfBitmap.toImageBitmap(): ImageBitmap {
    val bitmap = Bitmap()
    val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
    if (!bitmap.installPixels(info, argbToBgraBytes(argb), width * BYTES_PER_PIXEL)) {
        bitmap.close()
        error("Skia refused a $width x $height bitmap")
    }
    bitmap.setImmutable()
    return bitmap.asComposeImageBitmap()
}

actual fun ImageBitmap.release() = asSkiaBitmap().close()

internal actual val pdfCacheBytes: Long = 64L * 1024 * 1024
