/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
@file:Suppress("MagicNumber")

package org.faioffice.app.pdf

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.faioffice.engines.pdf.PdfPageSize
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The canvas state (P4.3): only visible work is asked for, scrolling away cancels renders in flight, the cache stays
 * under its cap, renders never run on the caller's (main) thread, zoom keeps its anchor, rotated pages lie on their
 * side, fit width / fit page follow the viewport.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PdfViewerStateTest {
    private val gap = 8f
    private val hundred = List(100) { A4 }

    private fun state(
        document: FakePdfDocument,
        sizes: List<PdfPageSize>,
        scope: CoroutineScope,
        cacheBytes: Long = PdfViewerState.CACHE_BYTES,
        renderContext: CoroutineContext = EmptyCoroutineContext,
    ) = PdfViewerState(
        document,
        sizes,
        scope,
        PdfViewerMetrics(gapPx = gap, actualSizeScale = PdfViewerState.POINTS_TO_DP, cacheBytes = cacheBytes),
        renderContext = renderContext,
        toImage = { ImageBitmap(it.width, it.height) },
    )

    // Renders run in backgroundScope: runCurrent() runs them (advanceUntilIdle() does not wait for background work).
    private fun TestScope.shown(
        document: FakePdfDocument,
        sizes: List<PdfPageSize> = hundred,
        cacheBytes: Long = PdfViewerState.CACHE_BYTES,
    ) = state(document, sizes, backgroundScope, cacheBytes).apply {
        setViewport(600f, 800f)
        requestVisible()
    }

    @Test
    fun onlyVisibleTilesAndNearbyPlaceholdersAreRendered() =
        runTest {
            val document = FakePdfDocument(hundred)
            val state = shown(document)
            runCurrent()
            assertEquals(PdfFit.Width, state.fit)
            assertEquals(0..0, state.layout.pagesBetween(state.scrollY, state.scrollY + 800f, state.scale))
            assertEquals(setOf(0), document.regions.map { it.first }.toSet(), "tiles of the visible page only")
            assertEquals(4, document.regions.size, "a 584 x 827 px page is 2 x 2 tiles of 512")
            assertEquals(setOf(0, 1, 2), document.pages.toSet(), "placeholders: visible page and two ahead")
            assertTrue(state.visibleReady)
        }

    @Test
    fun scrollingAwayCancelsRendersInFlight() =
        runTest {
            val document = FakePdfDocument(hundred, gate = CompletableDeferred())
            val state = shown(document)
            runCurrent()
            assertEquals(2, state.loader.inFlight.size)
            assertTrue(state.loader.inFlight.all { it.page == 0 })

            state.scrollToPage(50)
            state.requestVisible()
            runCurrent()
            assertEquals(2, document.cancelled.get(), "both page 0 renders were cancelled")
            assertTrue(state.loader.inFlight.all { it.page == 50 }, "now working on page 50: ${state.loader.inFlight}")

            document.gate?.complete(Unit)
            runCurrent()
            assertTrue(state.cache.keys().all { it.page in 48..52 }, "nothing of page 0 was stored")
            assertTrue(state.visibleReady)
        }

    @Test
    fun theCacheStaysUnderItsCapWhileScrollingTheWholeDocument() =
        runTest {
            val cap = 6L * 1024 * 1024
            val document = FakePdfDocument(hundred)
            val state = shown(document, cacheBytes = cap)
            runCurrent()
            var steps = 0
            while (state.scrollBy(0f, 300f).y > 0f) {
                state.requestVisible()
                runCurrent()
                assertTrue(state.cacheBytes <= cap, "cache ${state.cacheBytes} bytes over the cap at ${state.scrollY}")
                assertTrue(state.visibleReady, "visible tiles complete at ${state.scrollY}")
                steps++
            }
            assertTrue(steps > 200, "scrolled to the end in $steps steps")
            assertTrue(state.cache.evictions > 0)
            assertTrue(state.cache.keys().none { it.page < 90 && !it.isPlaceholder }, "early tiles were evicted")
        }

    @Test
    fun evictionsAreTrimmedOnceTheViewerIsQuiet() =
        runTest {
            val document = FakePdfDocument(hundred)
            val state = shown(document, cacheBytes = 3L * 1024 * 1024)
            runCurrent()
            assertEquals(0, state.released, "nothing evicted before scrolling")
            for (page in 1..5) {
                state.scrollToPage(page)
                state.requestVisible()
                runCurrent()
                advanceTimeBy(PdfViewerState.TRIM_DELAY_MS / 2)
            }
            assertTrue(state.released > 0, "scrolling five pages through a 3 MB cache evicts")
            assertEquals(0, document.trims.get(), "no trim while images are still being let go of")

            // A render held in flight past the quiet time postpones the trim until it is done.
            val gate = CompletableDeferred<Unit>()
            document.gate = gate
            state.scrollToPage(40)
            state.requestVisible()
            runCurrent()
            advanceTimeBy(PdfViewerState.TRIM_DELAY_MS * 4)
            assertEquals(0, document.trims.get(), "no trim while a render is running")

            gate.complete(Unit)
            runCurrent()
            advanceTimeBy(PdfViewerState.TRIM_DELAY_MS * 4)
            runCurrent()
            assertEquals(1, document.trims.get(), "one trim per quiet spell")
            assertEquals(1, state.trims)
        }

    @Test
    fun rendersRunOffTheCallersThread() =
        runBlocking {
            val main = Thread.currentThread().name
            val document = FakePdfDocument(hundred)
            val state = state(document, hundred, this, renderContext = Dispatchers.Default)
            state.setViewport(600f, 800f)
            state.requestVisible()
            withTimeout(10_000) { while (!state.visibleReady) delay(5) }
            assertTrue(document.threads.isNotEmpty())
            assertFalse(main in document.threads, "rendered on $main: ${document.threads}")
            state.dispose()
        }

    @Test
    fun zoomKeepsThePointUnderTheAnchor() =
        runTest {
            val state = shown(FakePdfDocument(hundred))
            state.scrollBy(0f, 2000f)
            val anchor = Offset(200f, 300f)

            fun pointUnder(): Pair<Int, Pair<Float, Float>> {
                val y = state.scrollY + anchor.y
                val page = state.layout.pageAt(y, state.scale)
                val left = state.layout.pageLeft(page, state.scale, state.viewportWidth)
                val x = state.scrollX + anchor.x
                return page to ((x - left) / state.scale to (y - state.layout.pageTop(page, state.scale)) / state.scale)
            }
            val before = pointUnder()
            state.zoomBy(2.5f, anchor)
            val after = pointUnder()
            assertEquals(PdfFit.None, state.fit)
            assertEquals(before.first, after.first)
            assertTrue(abs(before.second.first - after.second.first) < 0.01f, "$before -> $after")
            assertTrue(abs(before.second.second - after.second.second) < 0.01f, "$before -> $after")
        }

    @Test
    fun fitWidthAndFitPageFollowTheViewport() =
        runTest {
            val state = shown(FakePdfDocument(hundred))
            assertEquals((600f - 2 * gap) / 595f, state.scale)
            state.setViewport(900f, 800f)
            assertEquals((900f - 2 * gap) / 595f, state.scale, "fit width follows a resize")

            state.fitPage()
            val page = state.currentPage
            assertTrue(state.layout.pageHeight(page, state.scale) <= 800f - 2 * gap + 0.01f)
            val top = state.layout.pageTop(page, state.scale) - state.scrollY
            assertTrue(top >= gap - 0.01f, "the whole page shows: top at $top")

            state.zoomTo(state.scale * 3)
            state.setViewport(700f, 800f)
            assertEquals(PdfFit.None, state.fit, "a user zoom stays when the window changes")
            state.fitWidth()
            assertEquals((700f - 2 * gap) / 595f, state.scale)
        }

    @Test
    fun aRotatedPageIsLaidOutAndTiledOnItsSide() =
        runTest {
            // Page 1 as the engine reports it after /Rotate 90: wider than high.
            val sizes = listOf(A4, PdfPageSize(842.0, 595.0), A4)
            val document = FakePdfDocument(sizes)
            val state = shown(document, sizes)
            assertEquals((600f - 2 * gap) / 842f, state.scale, "fit width takes the widest (rotated) page")
            state.scrollToPage(1)
            state.requestVisible()
            runCurrent()
            val tiles = document.regions.filter { it.first == 1 }.map { it.second }
            val milli = state.renderMilli
            assertEquals(state.renderedWidth(1, milli), tiles.maxOf { it.left + it.width })
            assertEquals(state.renderedHeight(1, milli), tiles.maxOf { it.top + it.height })
            assertTrue(state.renderedWidth(1, milli) > state.renderedHeight(1, milli))
        }

    @Test
    fun aSavedPositionComesBackAtTheFirstLayout() =
        runTest {
            // Process death (P4.4): the screen saved page, offset and zoom; a new state starts there.
            val before = shown(FakePdfDocument(hundred))
            before.zoomTo(before.scale * 2)
            before.scrollToPage(41)
            before.scrollBy(0f, 120f)
            val saved = before.position
            assertEquals(PdfFit.None, saved.fit)

            val after = state(FakePdfDocument(hundred), hundred, backgroundScope)
            after.startAt(saved)
            after.setViewport(600f, 800f)
            assertTrue(abs(after.scale - before.scale) < 0.001f, "zoom ${after.scale} vs ${before.scale}")
            assertTrue(abs(after.scrollY - before.scrollY) < 0.5f, "offset ${after.scrollY} vs ${before.scrollY}")
            assertEquals(before.currentPage, after.currentPage)

            val fitPage = state(FakePdfDocument(hundred), hundred, backgroundScope)
            fitPage.startAt(PdfViewerPosition(page = 7, fit = PdfFit.Page))
            fitPage.setViewport(600f, 800f)
            assertEquals(PdfFit.Page, fitPage.fit)
            assertEquals(7, fitPage.currentPage)
        }
}
