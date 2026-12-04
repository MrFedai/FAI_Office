/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import org.faioffice.app.theme.FaiTheme
import org.faioffice.app.theme.ThemeMode
import org.faioffice.app.theme.colorsFor
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals

/** The canvas draws the rendered tiles where the page is and the theme background around it (P4.3). */
class PdfCanvasTest {
    private fun Image.pixel(
        x: Int,
        y: Int,
    ): Int = Bitmap.makeFromImage(this).getColor(x, y)

    @Test
    fun drawsTilesOnThePageAndTheBackgroundAround() {
        val document = FakePdfDocument(List(10) { A4 })
        var state: PdfViewerState? = null
        // Renders and conversion stay on the scene's thread here (no gate, no dispatcher): one thread, no races.
        val scene =
            ImageComposeScene(400, 600, Density(1f)) {
                FaiTheme(ThemeMode.Light) {
                    val scope = rememberCoroutineScope()
                    val canvas =
                        remember {
                            PdfViewerState(
                                document,
                                List(10) { A4 },
                                scope,
                                PdfViewerMetrics(gapPx = 8f, actualSizeScale = PdfViewerState.POINTS_TO_DP),
                                renderContext = EmptyCoroutineContext,
                            ).also { state = it }
                        }
                    PdfCanvas(canvas, Modifier.fillMaxSize())
                }
            }
        try {
            scene.render()
            val shown = checkNotNull(state)
            shown.requestVisible()
            val image = scene.render()
            val pageCentreY = (8 + shown.layout.pageHeight(0, shown.scale) / 2).toInt()
            assertEquals(FakePdfDocument.TILE, image.pixel(200, pageCentreY), "tile colour at the page centre")
            assertEquals(FakePdfDocument.TILE, image.pixel(12, 12), "tile colour at the page's top left")
            assertEquals(colorsFor(false).bg.toArgb(), image.pixel(3, 300), "background in the gap left of the page")
            assertEquals(true, shown.visibleReady)
        } finally {
            scene.close()
        }
    }
}
