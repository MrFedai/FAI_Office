/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/**
 * The PDF engine (PHASE4_PLAN P4.1): PDFium behind one platform-neutral API, no PDFium type outside this module.
 * Every call runs on the one engine thread, so callers may use it from any coroutine. A missing native library is a
 * [PdfError.NotAvailable] result, never a crash: the app then shows the Phase 3 information page.
 *
 * P4.1 opens from a path or from bytes; P4.2 adds opening a Phase 3 FileRef through PDFium's read callback.
 */
interface PdfEngine {
    /** Opens the PDF at [path] (a local file path). */
    suspend fun openFile(
        path: String,
        password: String? = null,
    ): PdfResult<PdfDocument>

    /** Opens a PDF held in memory; the engine keeps its own copy of [bytes] while the document is open. */
    suspend fun openBytes(
        bytes: ByteArray,
        password: String? = null,
    ): PdfResult<PdfDocument>

    /** Closes every document still open from this engine and releases its hold on the library. */
    suspend fun close()
}

/** One open PDF. Page indices start at 0. */
interface PdfDocument {
    val pageCount: Int

    /** Page size in PDF points (1/72 inch), as the page is shown (its /Rotate applied). */
    suspend fun pageSize(index: Int): PdfResult<PdfPageSize>

    /**
     * Renders the whole page scaled into a [widthPx] x [heightPx] bitmap on white, annotations included. Each side
     * is at most [MAX_BITMAP_SIDE] and the bitmap at most [MAX_BITMAP_PIXELS] pixels.
     */
    suspend fun renderPage(
        index: Int,
        widthPx: Int,
        heightPx: Int,
    ): PdfResult<PdfBitmap>

    /** Closes the document; later calls return [PdfError.Closed]. Closing twice is allowed. */
    suspend fun close()

    companion object {
        const val MAX_BITMAP_SIDE: Int = 16_384
        const val MAX_BITMAP_PIXELS: Int = 64 * 1024 * 1024
    }
}

data class PdfPageSize(
    val widthPt: Double,
    val heightPt: Double,
)

/** Pixels row by row from the top left, each `0xAARRGGBB` (opaque: the page is rendered on white). */
class PdfBitmap(
    val width: Int,
    val height: Int,
    val argb: IntArray,
) {
    init {
        require(argb.size == width * height) { "argb holds ${argb.size} pixels, not $width x $height" }
    }

    fun pixel(
        x: Int,
        y: Int,
    ): Int = argb[y * width + x]
}

/** Result of every engine call: a value or a typed error, never a leaking exception. */
sealed interface PdfResult<out T> {
    data class Success<out T>(
        val value: T,
    ) : PdfResult<T>

    data class Failure(
        val error: PdfError,
    ) : PdfResult<Nothing>
}

/** Typed engine errors; P4.2 splits them further (wrong password, truncated file). */
sealed interface PdfError {
    /** No PDFium on this platform or build (Web before Phase 10, library missing): show the information page. */
    data class NotAvailable(
        val reason: String,
    ) : PdfError

    /** The file could not be opened or read. */
    data object FileNotReadable : PdfError

    /** Not a PDF, or damaged beyond repair. */
    data object Damaged : PdfError

    /** The document needs a password, or the given one is wrong. */
    data object PasswordRequired : PdfError

    /** A security handler PDFium does not support. */
    data object UnsupportedSecurity : PdfError

    /** The page is missing or cannot be loaded. */
    data object PageNotFound : PdfError

    data object OutOfMemory : PdfError

    /** The document or the engine was closed. */
    data object Closed : PdfError

    data class InvalidArgument(
        val message: String,
    ) : PdfError

    data class Unknown(
        val code: Int,
    ) : PdfError
}

/** The engine of this platform: PDFium through JNI on Android and the desktop JVM, a stub on the Web. */
expect fun createPdfEngine(): PdfEngine

/** Engine of a platform or build without PDFium: every call answers [PdfError.NotAvailable]. */
class UnavailablePdfEngine(
    private val reason: String,
) : PdfEngine {
    override suspend fun openFile(
        path: String,
        password: String?,
    ): PdfResult<PdfDocument> = PdfResult.Failure(PdfError.NotAvailable(reason))

    override suspend fun openBytes(
        bytes: ByteArray,
        password: String?,
    ): PdfResult<PdfDocument> = PdfResult.Failure(PdfError.NotAvailable(reason))

    override suspend fun close() = Unit
}
