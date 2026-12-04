/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileError
import org.faioffice.core.files.FileRef

/**
 * The PDF engine (PHASE4_PLAN P4.1, P4.2): PDFium behind one platform-neutral API, no PDFium type outside this
 * module. Every call runs on the one engine thread (an actor), so callers may use it from any coroutine; calls are
 * `suspend` and cancellable between calls, so between pages and between tiles. Failures are [PdfResult.Failure]
 * with a typed [PdfError], never a native crash or a leaking exception; a missing native library is
 * [PdfError.NotAvailable] (the app then shows the Phase 3 information page). Cancellation is not an error: a
 * cancelled caller gets its `CancellationException` as usual.
 */
interface PdfEngine {
    /**
     * Opens [ref] through [files] ([FileAccess.readRandom]): PDFium reads the blocks it needs through its read
     * callback while the document is open, so the file is not copied into memory when the provider can seek. The
     * file stays open until the document is closed. A file error is [PdfError.File].
     */
    suspend fun open(
        files: FileAccess,
        ref: FileRef,
        password: String? = null,
    ): PdfResult<PdfDocument>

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

/**
 * One open PDF. Page indices start at 0. Page coordinates (text boxes, link rectangles) are in points from the top
 * left corner of the page as it is shown: its crop box with its /Rotate applied, the space [pageSize] measures.
 */
interface PdfDocument {
    /** At least 1: a file without pages does not open ([PdfError.Damaged]). */
    val pageCount: Int

    /** Page size in PDF points (1/72 inch), as the page is shown (its /Rotate applied). */
    suspend fun pageSize(index: Int): PdfResult<PdfPageSize>

    suspend fun metadata(): PdfResult<PdfMetadata>

    /**
     * Renders the whole page scaled into a [widthPx] x [heightPx] bitmap on white, annotations included. Each side
     * is at most [MAX_BITMAP_SIDE] and the bitmap at most [MAX_BITMAP_PIXELS] pixels.
     */
    suspend fun renderPage(
        index: Int,
        widthPx: Int,
        heightPx: Int,
    ): PdfResult<PdfBitmap>

    /**
     * Renders [region] of the page laid out at [scale] pixels per point (the whole page then measures
     * `pageSize * scale`, rounded), for tiles: parts of the region outside the page stay white. The region obeys the
     * bitmap limits of [renderPage]; [scale] is above 0 and at most [MAX_SCALE].
     */
    suspend fun renderRegion(
        index: Int,
        scale: Double,
        region: PdfRegion,
    ): PdfResult<PdfBitmap>

    /** The text of a page in reading order as PDFium extracts it, with a box per character. */
    suspend fun pageText(index: Int): PdfResult<PdfPageText>

    /** Link annotations of a page: a target page in this document or a URI. */
    suspend fun links(index: Int): PdfResult<List<PdfLink>>

    /** The outline (bookmarks) tree; empty when the document has none. */
    suspend fun outline(): PdfResult<List<PdfOutlineItem>>

    /**
     * Hands memory freed since the last call back to the system (native engines: the malloc arenas, where evicted
     * images leave holes), for a viewer that has just let go of many images and is idle. Runs on the engine thread;
     * a no-op where there is nothing to trim.
     */
    suspend fun trimMemory() = Unit

    /** Closes the document; later calls return [PdfError.Closed]. Closing twice is allowed. */
    suspend fun close()

    companion object {
        const val MAX_BITMAP_SIDE: Int = 16_384
        const val MAX_BITMAP_PIXELS: Int = 64 * 1024 * 1024

        /** 64 px per point: a 4 608 dpi view, past any zoom the viewer offers. */
        const val MAX_SCALE: Double = 64.0
    }
}

data class PdfPageSize(
    val widthPt: Double,
    val heightPt: Double,
)

/** A window of a page laid out at some scale, in pixels from the top left corner of the page. */
data class PdfRegion(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

/** A rectangle in page points from the top left corner of the shown page; [left] <= [right], [top] <= [bottom]. */
data class PdfRect(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top

    fun contains(
        x: Double,
        y: Double,
    ): Boolean = x in left..right && y in top..bottom
}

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

/**
 * Text of one page: PDFium's characters in its reading order, including the spaces and line breaks it adds. Each
 * character is one Unicode code point ([codePoints]) with a box ([box]); characters PDFium adds have an empty box.
 */
class PdfPageText(
    val codePoints: IntArray,
    private val boxes: DoubleArray,
) {
    init {
        require(boxes.size == codePoints.size * 4) { "${boxes.size / 4} boxes for ${codePoints.size} characters" }
    }

    val charCount: Int get() = codePoints.size

    /** The characters as a string (UTF-16; a character outside the BMP takes two units). */
    val text: String by lazy { buildString { codePoints.forEach { appendCodePoint(this, it) } } }

    fun box(index: Int): PdfRect =
        PdfRect(boxes[index * 4], boxes[index * 4 + 1], boxes[index * 4 + 2], boxes[index * 4 + 3])

    private companion object {
        const val MAX_CODE_POINT = 0x10FFFF
        const val SUPPLEMENTARY = 0x10000
        const val HIGH_SURROGATE = 0xD800
        const val LOW_SURROGATE = 0xDC00
        const val SURROGATE_BITS = 10
        const val SURROGATE_MASK = 0x3FF
        const val REPLACEMENT = '�'

        /** Appends [codePoint] as UTF-16; anything that is not a code point becomes U+FFFD. */
        fun appendCodePoint(
            out: StringBuilder,
            codePoint: Int,
        ) {
            when {
                codePoint !in 0..MAX_CODE_POINT -> {
                    out.append(REPLACEMENT)
                }

                codePoint < SUPPLEMENTARY -> {
                    out.append(codePoint.toChar())
                }

                else -> {
                    val offset = codePoint - SUPPLEMENTARY
                    out.append((HIGH_SURROGATE + (offset shr SURROGATE_BITS)).toChar())
                    out.append((LOW_SURROGATE + (offset and SURROGATE_MASK)).toChar())
                }
            }
        }
    }
}

/** Link target: a page of this document ([pageIndex]) or an external [uri]; null where the link has neither. */
data class PdfLink(
    val rect: PdfRect,
    val pageIndex: Int?,
    val uri: String?,
)

data class PdfOutlineItem(
    val title: String,
    val pageIndex: Int?,
    val uri: String?,
    val children: List<PdfOutlineItem> = emptyList(),
)

/** Document information; text entries are null when the file has none. [version] is "1.7" and the like. */
data class PdfMetadata(
    val title: String?,
    val author: String?,
    val subject: String?,
    val keywords: String?,
    val creator: String?,
    val producer: String?,
    val creationDate: String?,
    val modificationDate: String?,
    val version: String?,
    val formType: PdfFormType,
    val signatureCount: Int,
)

enum class PdfFormType {
    None,
    AcroForm,

    /** XFA form with a PDF page fallback (the pages show). */
    XfaWithFallback,

    /** XFA only: the pages are a placeholder; opening answers [PdfError.Unsupported]. */
    XfaOnly,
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

fun <T> PdfResult<T>.getOrNull(): T? = (this as? PdfResult.Success)?.value

fun PdfResult<*>.errorOrNull(): PdfError? = (this as? PdfResult.Failure)?.error

/** Typed engine errors. */
sealed interface PdfError {
    /** No PDFium on this platform or build (Web before Phase 10, library missing): show the information page. */
    data class NotAvailable(
        val reason: String,
    ) : PdfError

    /** The file could not be opened or read by path ([PdfEngine.openFile]). */
    data object FileNotReadable : PdfError

    /** The file layer failed while opening or reading ([PdfEngine.open]). */
    data class File(
        val error: FileError,
    ) : PdfError

    /** Not a PDF, damaged beyond repair, or a document without pages. */
    data object Damaged : PdfError

    /** The document needs a password and none was given. */
    data object PasswordRequired : PdfError

    /** The given password opens neither as user nor as owner. */
    data object WrongPassword : PdfError

    /** The document uses something the engine does not handle. */
    data class Unsupported(
        val feature: Feature,
    ) : PdfError

    enum class Feature {
        /** An encryption (security handler) PDFium does not support. */
        SecurityHandler,

        /** An XFA-only form: its pages are only a placeholder and PDFium is built without XFA. */
        XfaForm,
    }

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
    override suspend fun open(
        files: FileAccess,
        ref: FileRef,
        password: String?,
    ): PdfResult<PdfDocument> = PdfResult.Failure(PdfError.NotAvailable(reason))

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
