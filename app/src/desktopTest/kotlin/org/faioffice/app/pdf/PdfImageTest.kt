/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import org.faioffice.engines.pdf.PdfBitmap
import kotlin.test.Test
import kotlin.test.assertEquals

/** Engine pixels become a Skia bitmap with their own copy, so reused conversion arrays never show through (P4.3). */
class PdfImageTest {
    @Test
    fun pixelsKeepTheirColoursAndEachImageItsOwnCopy() {
        val red = 0xFFFF0000.toInt()
        val green = 0xFF00FF00.toInt()
        val blue = 0xFF0000FF.toInt()
        val first = PdfBitmap(2, 1, intArrayOf(red, green)).toImageBitmap()
        // Same size: converted through the same reused array.
        val second = PdfBitmap(2, 1, intArrayOf(blue, blue)).toImageBitmap()
        val pixels = first.toPixelMap()
        assertEquals(Color.Red, pixels[0, 0])
        assertEquals(Color.Green, pixels[1, 0])
        assertEquals(Color.Blue, second.toPixelMap()[1, 0])
        first.release()
        second.release()
    }
}
