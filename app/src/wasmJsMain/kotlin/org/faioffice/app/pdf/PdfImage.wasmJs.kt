/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.faioffice.engines.pdf.PdfBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

// The Web has no PDF engine before Phase 10 (P4.2 stub); the conversion is here so the canvas compiles everywhere.
actual fun PdfBitmap.toImageBitmap(): ImageBitmap =
    Image
        .makeRaster(
            ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE),
            argbToBgraBytes(argb),
            width * BYTES_PER_PIXEL,
        ).toComposeImageBitmap()
