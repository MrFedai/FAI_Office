/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/**
 * The JNI bridge (src/native/fai_pdf_jni.c, library `faipdf`), shared by Android and the desktop JVM: the same
 * source folder is compiled into both targets. Only [PdfiumEngineThread] may call it. Strings go as NUL-free UTF-8
 * byte arrays (the bridge adds the terminator); PDFium's text comes back as UTF-16LE bytes, URIs as 7-bit bytes.
 * Handles (document, page, link, bookmark) are opaque non-zero values, 0 means none or failure.
 * Changing a signature means raising [ABI] and FAI_BRIDGE_ABI in the C source together.
 */
@Suppress("TooManyFunctions") // one function per bridge entry point
internal object PdfiumNative {
    const val ABI: Int = 4

    // FPDF_GetLastError() codes (fpdfview.h) and the bridge's own codes.
    const val ERR_UNKNOWN: Int = 1
    const val ERR_FILE: Int = 2
    const val ERR_FORMAT: Int = 3
    const val ERR_PASSWORD: Int = 4
    const val ERR_SECURITY: Int = 5
    const val ERR_PAGE: Int = 6
    const val ERR_OUT_OF_MEMORY: Int = 100
    const val ERR_BITMAP: Int = 101
    const val ERR_ARGUMENT: Int = 102
    const val ERR_IMPORT: Int = 103
    const val ERR_SAVE: Int = 104
    const val ERR_WRITE: Int = 105

    // FORMTYPE_* (fpdf_formfill.h).
    const val FORM_NONE: Int = 0
    const val FORM_ACRO: Int = 1
    const val FORM_XFA_FULL: Int = 2
    const val FORM_XFA_FOREGROUND: Int = 3

    @JvmStatic external fun abiVersion(): Int

    @JvmStatic external fun initLibrary()

    @JvmStatic external fun destroyLibrary()

    /** Hands the malloc arenas' free memory back to the system (glibc's malloc_trim; a no-op elsewhere). */
    @JvmStatic external fun trimMemory()

    /** Returns a handle, or 0 with the error code in `error[0]`. */
    @JvmStatic external fun openFile(
        path: ByteArray,
        password: ByteArray?,
        error: IntArray,
    ): Long

    /** The bridge copies [data]; returns a handle, or 0 with the error code in `error[0]`. */
    @JvmStatic external fun openBytes(
        data: ByteArray,
        password: ByteArray?,
        error: IntArray,
    ): Long

    /**
     * Opens [size] bytes read through [source] (PDFium's FPDF_LoadCustomDocument): blocks are asked for while the
     * document is open, so [source] must stay readable until [closeDocument]. Returns a handle, or 0 with the error
     * code in `error[0]`.
     */
    @JvmStatic external fun openCustom(
        size: Long,
        source: ReaderSource,
        password: ByteArray?,
        error: IntArray,
    ): Long

    @JvmStatic external fun closeDocument(handle: Long)

    @JvmStatic external fun pageCount(handle: Long): Int

    @JvmStatic external fun formType(handle: Long): Int

    @JvmStatic external fun signatureCount(handle: Long): Int

    /** PDF version times ten (17 for 1.7), 0 when unknown. */
    @JvmStatic external fun fileVersion(handle: Long): Int

    /** Info dictionary entry [tag] (UTF-8) as UTF-16LE, null when absent or empty. */
    @JvmStatic external fun metaText(
        handle: Long,
        tag: ByteArray,
    ): ByteArray?

    /** Writes width and height in points into `size[0..1]`; false if the page does not exist. */
    @JvmStatic external fun pageSize(
        handle: Long,
        index: Int,
        size: DoubleArray,
    ): Boolean

    /** First child of [bookmark] (0: of the outline root), 0 when none. */
    @JvmStatic external fun bookmarkFirstChild(
        handle: Long,
        bookmark: Long,
    ): Long

    @JvmStatic external fun bookmarkNextSibling(
        handle: Long,
        bookmark: Long,
    ): Long

    @JvmStatic external fun bookmarkTitle(bookmark: Long): ByteArray?

    /** Target page index, -1 when the bookmark leads to no page of this document. */
    @JvmStatic external fun bookmarkPage(
        handle: Long,
        bookmark: Long,
    ): Int

    @JvmStatic external fun bookmarkUri(
        handle: Long,
        bookmark: Long,
    ): ByteArray?

    /** Loads a page; 0 when missing or unloadable. Every loaded page is closed before its document. */
    @JvmStatic external fun loadPage(
        handle: Long,
        index: Int,
    ): Long

    @JvmStatic external fun closePage(page: Long)

    /** Box in PDF space (left, bottom, right, top), /Rotate in quarter turns, shown width and height: `out[0..6]`. */
    @JvmStatic external fun pageGeometry(
        page: Long,
        out: DoubleArray,
    )

    /** Renders the page laid out at [sizeX] x [sizeY] px, window from ([startX], [startY]); 0 or an error code. */
    @JvmStatic external fun render(
        page: Long,
        startX: Int,
        startY: Int,
        sizeX: Int,
        sizeY: Int,
        width: Int,
        height: Int,
        argb: IntArray,
    ): Int

    /** Five doubles per character: code point, then left, bottom, right, top in PDF space. Null on failure. */
    @JvmStatic external fun pageChars(page: Long): DoubleArray?

    /** Next link after `pos[0]` (0 to start), advancing it; 0 at the end. */
    @JvmStatic external fun nextLink(
        page: Long,
        pos: IntArray,
    ): Long

    /** Link rectangle in PDF space into `out[0..3]`: left, bottom, right, top. */
    @JvmStatic external fun linkRect(
        link: Long,
        out: DoubleArray,
    ): Boolean

    @JvmStatic external fun linkPage(
        handle: Long,
        link: Long,
    ): Int

    @JvmStatic external fun linkUri(
        handle: Long,
        link: Long,
    ): ByteArray?

    /**
     * Builds a new document (P4.9): output page i is page `pages[i]` of the document handle `sources[sourceOf[i]]`,
     * turned `turns[i]` quarter turns clockwise on top of its own /Rotate, and saves it whole through [sink]
     * ([ComposeSink.write], called from C). The source documents do not change. Returns 0 or an error code.
     */
    @JvmStatic external fun compose(
        sources: LongArray,
        sourceOf: IntArray,
        pages: IntArray,
        turns: IntArray,
        sink: ComposeSink,
    ): Int

    /** The typed error for bridge code [code]; [passwordGiven] tells a wrong password from a missing one. */
    fun error(
        code: Int,
        passwordGiven: Boolean = false,
    ): PdfError =
        when (code) {
            ERR_FILE -> PdfError.FileNotReadable
            ERR_FORMAT -> PdfError.Damaged
            ERR_PASSWORD -> if (passwordGiven) PdfError.WrongPassword else PdfError.PasswordRequired
            ERR_SECURITY -> PdfError.Unsupported(PdfError.Feature.SecurityHandler)
            ERR_PAGE -> PdfError.PageNotFound
            ERR_OUT_OF_MEMORY, ERR_BITMAP, ERR_WRITE -> PdfError.OutOfMemory
            ERR_IMPORT -> PdfError.Damaged
            ERR_ARGUMENT -> PdfError.InvalidArgument("page or document outside the request")
            else -> PdfError.Unknown(code)
        }

    fun formTypeOf(code: Int): PdfFormType =
        when (code) {
            FORM_ACRO -> PdfFormType.AcroForm
            FORM_XFA_FULL -> PdfFormType.XfaOnly
            FORM_XFA_FOREGROUND -> PdfFormType.XfaWithFallback
            else -> PdfFormType.None
        }

    fun utf16(bytes: ByteArray?): String? = bytes?.toString(Charsets.UTF_16LE)?.takeIf { it.isNotEmpty() }

    fun ascii(bytes: ByteArray?): String? = bytes?.toString(Charsets.ISO_8859_1)?.takeIf { it.isNotEmpty() }
}
