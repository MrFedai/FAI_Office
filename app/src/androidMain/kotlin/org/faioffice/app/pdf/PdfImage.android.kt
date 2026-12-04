/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import org.faioffice.engines.pdf.PdfBitmap

/**
 * A hardware bitmap: its pixels live in graphics memory only (MASTER_SPEC section 7, "one copy (GPU only)"); the
 * software bitmap it is copied from is freed at once. Where the copy fails (no GPU memory) the software one is kept.
 */
actual fun PdfBitmap.toImageBitmap(): ImageBitmap {
    val software = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
    val hardware = software.copy(Bitmap.Config.HARDWARE, false) ?: return software.asImageBitmap()
    software.recycle()
    return hardware.asImageBitmap()
}

// A hardware bitmap's pixels live in graphics memory, and the render thread may still draw it: the system frees it.
actual fun ImageBitmap.release() = Unit

internal actual val pdfCacheBytes: Long = 64L * 1024 * 1024
