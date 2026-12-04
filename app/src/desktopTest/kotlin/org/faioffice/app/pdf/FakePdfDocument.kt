/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.faioffice.engines.pdf.PdfBitmap
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfLink
import org.faioffice.engines.pdf.PdfMetadata
import org.faioffice.engines.pdf.PdfOutlineItem
import org.faioffice.engines.pdf.PdfPageSize
import org.faioffice.engines.pdf.PdfPageText
import org.faioffice.engines.pdf.PdfRegion
import org.faioffice.engines.pdf.PdfResult
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** A4 portrait in points. */
internal val A4 = PdfPageSize(595.0, 842.0)

/**
 * A document whose pages render as solid [tileColor] (regions) and [placeholderColor] (whole pages). With [gate]
 * every render waits for it, so tests can hold renders in flight; it records what was asked, on which thread, and
 * how many renders were cancelled while waiting.
 */
internal class FakePdfDocument(
    private val sizes: List<PdfPageSize>,
    private val tileColor: Int = TILE,
    private val placeholderColor: Int = PLACEHOLDER,
    var gate: CompletableDeferred<Unit>? = null,
) : PdfDocument {
    val regions: MutableList<Pair<Int, PdfRegion>> = Collections.synchronizedList(mutableListOf())
    val pages: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    val threads: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    val cancelled = AtomicInteger()
    val trims = AtomicInteger()

    override val pageCount: Int get() = sizes.size

    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> = PdfResult.Success(sizes[index])

    override suspend fun renderPage(
        index: Int,
        widthPx: Int,
        heightPx: Int,
    ): PdfResult<PdfBitmap> {
        pages += index
        return render(widthPx, heightPx, placeholderColor)
    }

    override suspend fun renderRegion(
        index: Int,
        scale: Double,
        region: PdfRegion,
    ): PdfResult<PdfBitmap> {
        regions += index to region
        return render(region.width, region.height, tileColor)
    }

    private suspend fun render(
        width: Int,
        height: Int,
        color: Int,
    ): PdfResult<PdfBitmap> {
        threads += Thread.currentThread().name
        try {
            gate?.await()
        } catch (e: CancellationException) {
            cancelled.incrementAndGet()
            throw e
        }
        return PdfResult.Success(PdfBitmap(width, height, IntArray(width * height) { color }))
    }

    override suspend fun metadata(): PdfResult<PdfMetadata> = unsupported

    override suspend fun pageText(index: Int): PdfResult<PdfPageText> = unsupported

    override suspend fun links(index: Int): PdfResult<List<PdfLink>> = unsupported

    override suspend fun outline(): PdfResult<List<PdfOutlineItem>> = unsupported

    override suspend fun trimMemory() {
        trims.incrementAndGet()
    }

    val closes = AtomicInteger()

    override suspend fun close() {
        closes.incrementAndGet()
    }

    companion object {
        const val TILE: Int = 0xFFCC2200.toInt()
        const val PLACEHOLDER: Int = 0xFF0044CC.toInt()
        private val unsupported = PdfResult.Failure(PdfError.InvalidArgument("fake document"))
    }
}
