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
    const val ABI: Int = 7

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

    // ---- Saving (P4.6, P4.7) ----

    /** Saves the open document with its changes through [sink], incremental or whole; 0 or an error code. */
    @JvmStatic external fun saveDocument(
        handle: Long,
        incremental: Boolean,
        sink: ComposeSink,
    ): Int

    // ---- Form filling (P4.7): `form` is the handle of [formInit]; text goes as UTF-16LE bytes ----

    /** PDFium refused a form change. */
    const val ERR_FORM: Int = 110

    /** The form fill environment of a document, 0 when refused; [formExit] before the document closes. */
    @JvmStatic external fun formInit(handle: Long): Long

    @JvmStatic external fun formExit(form: Long)

    @JvmStatic external fun formPageLoaded(
        form: Long,
        page: Long,
    )

    @JvmStatic external fun formPageClosing(
        form: Long,
        page: Long,
    )

    /** Ends an edit in progress (its value goes into the document). */
    @JvmStatic external fun formCommit(form: Long)

    /** [render] with the form layer drawn on top. */
    @JvmStatic external fun renderForm(
        form: Long,
        page: Long,
        startX: Int,
        startY: Int,
        sizeX: Int,
        sizeY: Int,
        width: Int,
        height: Int,
        argb: IntArray,
    ): Int

    @JvmStatic external fun annotCount(page: Long): Int

    /**
     * Widget [index] into `out[0..10]`: type, field flags, left, bottom, right, top (PDF space), checked, max length,
     * option count, annotation flags, field events with JavaScript. False when the annotation is not a widget.
     */
    @JvmStatic external fun formField(
        form: Long,
        page: Long,
        index: Int,
        out: DoubleArray,
    ): Boolean

    /** [what]: [TEXT_NAME], [TEXT_VALUE], [TEXT_EXPORT] or [TEXT_OPTION] ([option]); null when empty. */
    @JvmStatic external fun formFieldText(
        form: Long,
        page: Long,
        index: Int,
        what: Int,
        option: Int,
    ): ByteArray?

    @JvmStatic external fun formOptionSelected(
        form: Long,
        page: Long,
        index: Int,
        option: Int,
    ): Boolean

    @JvmStatic external fun documentScripts(handle: Long): Int

    @JvmStatic external fun formSetText(
        form: Long,
        page: Long,
        index: Int,
        text: ByteArray,
    ): Int

    @JvmStatic external fun formClick(
        form: Long,
        page: Long,
        index: Int,
    ): Int

    @JvmStatic external fun formSelectOption(
        form: Long,
        page: Long,
        index: Int,
        option: Int,
        selected: Boolean,
    ): Int

    const val TEXT_NAME: Int = 0
    const val TEXT_VALUE: Int = 1
    const val TEXT_EXPORT: Int = 2
    const val TEXT_OPTION: Int = 3

    // ---- Annotations (P4.6): by index in the page's /Annots ([annotCount]), PDF space. ----

    /**
     * Annotation [index] into `out[0..8]`: rect (left, bottom, right, top), colour (0xAARRGGBB or -1), border width
     * (-1: none), quad count, ink stroke count, flags. Returns the FPDF_ANNOT_* subtype, -1 when there is none.
     */
    @JvmStatic external fun annotRead(
        page: Long,
        index: Int,
        out: DoubleArray,
    ): Int

    /** Quad points, eight doubles per quad (x1 y1 x2 y2 x3 y3 x4 y4). */
    @JvmStatic external fun annotQuads(
        page: Long,
        index: Int,
    ): DoubleArray?

    /** Ink strokes: per stroke its point count, then x and y of each point. */
    @JvmStatic external fun annotInk(
        page: Long,
        index: Int,
    ): DoubleArray?

    /** Text entry [key] (UTF-8; "Contents", "T", or a name such as "Subtype") as UTF-16LE, null when empty. */
    @JvmStatic external fun annotText(
        page: Long,
        index: Int,
        key: ByteArray,
    ): ByteArray?

    /**
     * Creates an annotation of FPDF_ANNOT_* [subtype] (rect left, bottom, right, top; colour; border [width] when
     * above 0; [quads] for markup; ink strokes of `inkLengths[i]` points in [inkPoints]). Returns its index or -1.
     */
    @JvmStatic external fun annotCreate(
        page: Long,
        subtype: Int,
        rect: DoubleArray,
        argb: Int,
        width: Double,
        quads: DoubleArray?,
        inkPoints: DoubleArray?,
        inkLengths: IntArray?,
    ): Int

    /** Sets text entry [key] (UTF-8) to [value] (UTF-16LE). */
    @JvmStatic external fun annotSetText(
        page: Long,
        index: Int,
        key: ByteArray,
        value: ByteArray,
    ): Boolean

    /** Sets the normal appearance stream (UTF-16LE of 7-bit content), or removes it with null (PDFium redraws it). */
    @JvmStatic external fun annotSetAppearance(
        page: Long,
        index: Int,
        stream: ByteArray?,
    ): Boolean

    /** New colour; with [regenerate] the appearance goes too and PDFium draws it again. */
    @JvmStatic external fun annotSetColor(
        page: Long,
        index: Int,
        argb: Int,
        regenerate: Boolean,
    ): Boolean

    /** Moves rect, quads and ink strokes by ([dx], [dy]) in PDF space. */
    @JvmStatic external fun annotMove(
        page: Long,
        index: Int,
        dx: Double,
        dy: Double,
    ): Boolean

    /** Removes the annotation and its popup; refuses widgets. */
    @JvmStatic external fun annotRemove(
        page: Long,
        index: Int,
    ): Boolean

    /** New rect (left, bottom, right, top in PDF space). */
    @JvmStatic external fun annotSetRect(
        page: Long,
        index: Int,
        rect: DoubleArray,
    ): Boolean

    /** Writes the appearance streams of the page's annotations that have none. */
    @JvmStatic external fun annotRefresh(page: Long)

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
            ERR_FORM -> PdfError.InvalidArgument("the form refused the change")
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
