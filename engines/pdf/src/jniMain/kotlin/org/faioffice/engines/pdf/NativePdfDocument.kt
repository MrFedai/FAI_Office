/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.CompletableDeferred
import kotlin.math.roundToLong

/**
 * One document of [NativePdfEngine]. Its state is touched only on [PdfiumEngineThread]. The last few loaded pages
 * stay loaded ([PAGE_CACHE]), so the tiles of one page do not parse it again each time; they are closed before the
 * document.
 */
@Suppress("TooManyFunctions") // one function per document call and its helpers
internal class NativePdfDocument(
    private val engine: NativePdfEngine,
    // Engine thread only; 0 once closed.
    private var handle: Long,
    override val pageCount: Int,
) : PdfDocument,
    PdfFormFilling,
    PdfAnnotating,
    PdfSavable {
    /** Completed when the document closes; a document opened through a FileRef holds its file until then. */
    val closed = CompletableDeferred<Unit>()

    // P4.7: the form fill environment, made once for a document with an AcroForm; engine thread only.
    private var form: NativeForm? =
        if (PdfiumNative.formType(handle) == PdfiumNative.FORM_ACRO) {
            PdfiumNative.formInit(handle).takeIf { it != 0L }?.let(::NativeForm)
        } else {
            null
        }

    /** The bridge handle for [NativePdfEditor] (engine thread only); 0 once closed. */
    val handleOnEngineThread: Long get() = handle

    // Page index to page handle, least recently used first.
    private val pages = LinkedHashMap<Int, Long>(PAGE_CACHE + 1, LOAD_FACTOR, true)

    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> =
        PdfiumEngineThread.result {
            invalid(index)?.let { return@result PdfResult.Failure(it) }
            val size = DoubleArray(2)
            if (PdfiumNative.pageSize(handle, index, size)) {
                PdfResult.Success(PdfPageSize(size[0], size[1]))
            } else {
                PdfResult.Failure(PdfError.PageNotFound)
            }
        }

    override suspend fun metadata(): PdfResult<PdfMetadata> =
        PdfiumEngineThread.result {
            if (handle == 0L) return@result PdfResult.Failure(PdfError.Closed)

            fun meta(tag: String) = PdfiumNative.utf16(PdfiumNative.metaText(handle, tag.encodeToByteArray()))

            val version = PdfiumNative.fileVersion(handle)
            PdfResult.Success(
                PdfMetadata(
                    title = meta("Title"),
                    author = meta("Author"),
                    subject = meta("Subject"),
                    keywords = meta("Keywords"),
                    creator = meta("Creator"),
                    producer = meta("Producer"),
                    creationDate = meta("CreationDate"),
                    modificationDate = meta("ModDate"),
                    version = if (version > 0) "${version / VERSION_DIGIT}.${version % VERSION_DIGIT}" else null,
                    formType = PdfiumNative.formTypeOf(PdfiumNative.formType(handle)),
                    signatureCount = PdfiumNative.signatureCount(handle).coerceAtLeast(0),
                ),
            )
        }

    override suspend fun renderPage(
        index: Int,
        widthPx: Int,
        heightPx: Int,
    ): PdfResult<PdfBitmap> {
        bitmapLimits(widthPx, heightPx)?.let { return PdfResult.Failure(it) }
        return withPage(index) { page ->
            render(page, PdfRegion(0, 0, widthPx, heightPx), widthPx, heightPx)
        }
    }

    override suspend fun renderRegion(
        index: Int,
        scale: Double,
        region: PdfRegion,
    ): PdfResult<PdfBitmap> {
        if (!scale.isFinite() || scale <= 0.0 || scale > PdfDocument.MAX_SCALE) {
            return PdfResult.Failure(PdfError.InvalidArgument("scale $scale is outside (0, ${PdfDocument.MAX_SCALE}]"))
        }
        bitmapLimits(region.width, region.height)?.let { return PdfResult.Failure(it) }
        return withPage(index) { page ->
            val geometry = geometry(page)
            val sizeX = (geometry.width * scale).roundToLong().coerceAtLeast(1)
            val sizeY = (geometry.height * scale).roundToLong().coerceAtLeast(1)
            if (sizeX > MAX_LAYOUT || sizeY > MAX_LAYOUT) {
                PdfResult.Failure(PdfError.InvalidArgument("page laid out at $sizeX x $sizeY px"))
            } else {
                render(page, region, sizeX.toInt(), sizeY.toInt())
            }
        }
    }

    @Suppress("MagicNumber") // the bridge's array layout, see PdfiumNative.pageChars
    override suspend fun pageText(index: Int): PdfResult<PdfPageText> =
        withPage(index) { page ->
            val geometry = geometry(page)
            val chars = PdfiumNative.pageChars(page) ?: return@withPage PdfResult.Failure(PdfError.Damaged)
            val count = chars.size / CHAR_FIELDS
            val codePoints = IntArray(count)
            val boxes = DoubleArray(count * BOX_FIELDS)
            for (i in 0 until count) {
                val at = i * CHAR_FIELDS
                codePoints[i] = chars[at].toInt()
                val box = geometry.rect(chars[at + 1], chars[at + 2], chars[at + 3], chars[at + 4])
                box.copyInto(boxes, i * BOX_FIELDS)
            }
            PdfResult.Success(PdfPageText(codePoints, boxes))
        }

    @Suppress("MagicNumber") // the bridge's array layout, see PdfiumNative.linkRect
    override suspend fun links(index: Int): PdfResult<List<PdfLink>> =
        withPage(index) { page ->
            val geometry = geometry(page)
            val position = IntArray(1)
            val rect = DoubleArray(BOX_FIELDS)
            val links = mutableListOf<PdfLink>()
            while (links.size < MAX_LINKS) {
                val link = PdfiumNative.nextLink(page, position)
                if (link == 0L) break
                if (!PdfiumNative.linkRect(link, rect)) continue
                val box = geometry.rect(rect[0], rect[1], rect[2], rect[3])
                links +=
                    PdfLink(
                        rect = PdfRect(box[0], box[1], box[2], box[3]),
                        pageIndex = PdfiumNative.linkPage(handle, link).takeIf { it in 0 until pageCount },
                        uri = PdfiumNative.ascii(PdfiumNative.linkUri(handle, link)),
                    )
            }
            PdfResult.Success(links)
        }

    override suspend fun outline(): PdfResult<List<PdfOutlineItem>> =
        PdfiumEngineThread.result {
            if (handle == 0L) return@result PdfResult.Failure(PdfError.Closed)
            PdfResult.Success(OutlineReader().children(0L, 0))
        }

    override suspend fun trimMemory() = PdfiumEngineThread.run { PdfiumNative.trimMemory() }

    // ---- Annotations (P4.6): NativeAnnotations does the work on the cached pages. ----

    private val annotating = NativeAnnotations(this)

    override suspend fun annotations(page: Int) = annotating.annotations(page)

    override suspend fun addAnnotation(
        page: Int,
        draft: PdfAnnotationDraft,
    ) = annotating.addAnnotation(page, draft)

    override suspend fun moveAnnotation(
        page: Int,
        index: Int,
        dx: Double,
        dy: Double,
    ) = annotating.moveAnnotation(page, index, dx, dy)

    override suspend fun recolorAnnotation(
        page: Int,
        index: Int,
        color: Int,
    ) = annotating.recolorAnnotation(page, index, color)

    override suspend fun setAnnotationText(
        page: Int,
        index: Int,
        text: String,
    ) = annotating.setAnnotationText(page, index, text)

    override suspend fun removeAnnotation(
        page: Int,
        index: Int,
    ) = annotating.removeAnnotation(page, index)

    // ---- Form filling (P4.7) and saving (one path for annotations and filled fields) ----

    override suspend fun form(): PdfResult<PdfForm> = withForm(PdfResult.Success(PdfForm.EMPTY)) { it.read(formPages) }

    override suspend fun setText(
        id: PdfFieldId,
        text: String,
    ): PdfResult<PdfForm> = withForm(NO_FORM) { it.setText(formPages, id, text) }

    override suspend fun setChecked(
        id: PdfFieldId,
        checked: Boolean,
    ): PdfResult<PdfForm> = withForm(NO_FORM) { it.setChecked(formPages, id, checked) }

    override suspend fun selectOptions(
        id: PdfFieldId,
        indices: Set<Int>,
    ): PdfResult<PdfForm> = withForm(NO_FORM) { it.selectOptions(formPages, id, indices) }

    override suspend fun resetForm(): PdfResult<PdfForm> =
        withForm(PdfResult.Success(PdfForm.EMPTY)) { it.reset(formPages) }

    override suspend fun save(incremental: Boolean): PdfResult<PdfBytes> =
        PdfiumEngineThread.result {
            if (handle == 0L) return@result PdfResult.Failure(PdfError.Closed)
            form?.let { PdfiumNative.formCommit(it.handle) }
            val sink = ComposeSink()
            val code = PdfiumNative.saveDocument(handle, incremental, sink)
            if (code != 0) return@result PdfResult.Failure(PdfiumNative.error(code))
            form?.saved(formPages)
            PdfResult.Success(PdfBytes(sink.blocks))
        }

    /** On the engine thread: [block] with the form, [none] without one, Closed once closed. */
    private suspend fun withForm(
        none: PdfResult<PdfForm>,
        block: (NativeForm) -> PdfResult<PdfForm>,
    ): PdfResult<PdfForm> =
        PdfiumEngineThread.result {
            val form = form
            when {
                handle == 0L -> PdfResult.Failure(PdfError.Closed)
                form == null -> none
                else -> block(form)
            }
        }

    private val formPages =
        object : FormPages {
            override val document: Long get() = handle
            override val pageCount: Int get() = this@NativePdfDocument.pageCount

            override fun page(index: Int): Long = this@NativePdfDocument.page(index)

            override fun geometry(page: Long): PageGeometry = this@NativePdfDocument.geometry(page)
        }

    override suspend fun close() = PdfiumEngineThread.run { closeOnEngineThread() }

    fun closeOnEngineThread() {
        if (handle == 0L) return
        pages.values.forEach(::release)
        pages.clear()
        form?.let { PdfiumNative.formExit(it.handle) }
        form = null
        PdfiumNative.closeDocument(handle)
        handle = 0L
        engine.forget(this)
        closed.complete(Unit)
    }

    /** Engine thread: the outline below a bookmark, guarded against loops and absurd trees in hostile files. */
    private inner class OutlineReader {
        private val seen = mutableSetOf<Long>()

        fun children(
            parent: Long,
            depth: Int,
        ): List<PdfOutlineItem> {
            if (depth >= MAX_OUTLINE_DEPTH) return emptyList()
            val items = mutableListOf<PdfOutlineItem>()
            var bookmark = PdfiumNative.bookmarkFirstChild(handle, parent)
            while (bookmark != 0L && seen.size < MAX_OUTLINE_ITEMS && seen.add(bookmark)) {
                items +=
                    PdfOutlineItem(
                        title = PdfiumNative.utf16(PdfiumNative.bookmarkTitle(bookmark)).orEmpty(),
                        pageIndex = PdfiumNative.bookmarkPage(handle, bookmark).takeIf { it in 0 until pageCount },
                        uri = PdfiumNative.ascii(PdfiumNative.bookmarkUri(handle, bookmark)),
                        children = children(bookmark, depth + 1),
                    )
                bookmark = PdfiumNative.bookmarkNextSibling(handle, bookmark)
            }
            return items
        }
    }

    /** On the engine thread: [block] with the loaded page [index], or the error that prevented loading it. */
    internal suspend fun <T> withPage(
        index: Int,
        block: (Long) -> PdfResult<T>,
    ): PdfResult<T> =
        PdfiumEngineThread.result {
            invalid(index)?.let { return@result PdfResult.Failure(it) }
            val page = page(index)
            if (page == 0L) PdfResult.Failure(PdfError.PageNotFound) else block(page)
        }

    /** Engine thread: the page handle from the cache or freshly loaded (0 when it cannot be loaded). */
    private fun page(index: Int): Long {
        pages[index]?.let { return it }
        val page = PdfiumNative.loadPage(handle, index)
        if (page == 0L) return 0L
        form?.let { PdfiumNative.formPageLoaded(it.handle, page) }
        pages[index] = page
        if (pages.size > PAGE_CACHE) {
            val eldest = pages.entries.first()
            pages.remove(eldest.key)
            release(eldest.value)
        }
        return page
    }

    /** Engine thread: closes a loaded page, telling the form layer first. */
    private fun release(page: Long) {
        form?.let { PdfiumNative.formPageClosing(it.handle, page) }
        PdfiumNative.closePage(page)
    }

    /** Engine thread: after an annotation change of a loaded [page] the form layer takes a fresh view of it. */
    fun annotationsChanged(page: Long) {
        form?.let {
            PdfiumNative.formPageClosing(it.handle, page)
            PdfiumNative.formPageLoaded(it.handle, page)
        }
    }

    private fun render(
        page: Long,
        region: PdfRegion,
        sizeX: Int,
        sizeY: Int,
    ): PdfResult<PdfBitmap> {
        val argb = IntArray(region.width * region.height)
        val form = form
        val code =
            if (form != null) {
                PdfiumNative.renderForm(
                    form.handle,
                    page,
                    region.left,
                    region.top,
                    sizeX,
                    sizeY,
                    region.width,
                    region.height,
                    argb,
                )
            } else {
                PdfiumNative.render(page, region.left, region.top, sizeX, sizeY, region.width, region.height, argb)
            }
        if (code != 0) return PdfResult.Failure(PdfiumNative.error(code))
        return PdfResult.Success(PdfBitmap(region.width, region.height, argb))
    }

    @Suppress("MagicNumber") // the bridge's array layout, see PdfiumNative.pageGeometry
    internal fun geometry(page: Long): PageGeometry {
        val g = DoubleArray(GEOMETRY_FIELDS)
        PdfiumNative.pageGeometry(page, g)
        return PageGeometry(g[0], g[1], g[2], g[3], g[4].toInt(), g[5], g[6])
    }

    private fun invalid(index: Int): PdfError? =
        when {
            handle == 0L -> PdfError.Closed
            index !in 0 until pageCount -> PdfError.PageNotFound
            else -> null
        }

    private companion object {
        const val PAGE_CACHE = 4
        const val LOAD_FACTOR = 0.75f
        const val VERSION_DIGIT = 10
        const val CHAR_FIELDS = 5
        const val BOX_FIELDS = 4
        const val GEOMETRY_FIELDS = 7
        const val MAX_LINKS = 10_000
        const val MAX_OUTLINE_ITEMS = 10_000
        const val MAX_OUTLINE_DEPTH = 32
        val NO_FORM = PdfResult.Failure(PdfError.InvalidArgument("the document has no fillable form"))

        /** Largest side of a page laid out for rendering: 2^24 px, well inside PDFium's int coordinates. */
        const val MAX_LAYOUT = 1L shl 24

        fun bitmapLimits(
            width: Int,
            height: Int,
        ): PdfError? {
            val side = 1..PdfDocument.MAX_BITMAP_SIDE
            return if (width !in side || height !in side || width.toLong() * height > PdfDocument.MAX_BITMAP_PIXELS) {
                PdfError.InvalidArgument("bitmap $width x $height is outside the limits")
            } else {
                null
            }
        }
    }
}

/**
 * A loaded page's box in PDF space ([left], [bottom], [right], [top]), its /Rotate in quarter turns clockwise and its
 * shown size. Maps PDF space to page points from the top left of the page as shown.
 */
internal class PageGeometry(
    private val left: Double,
    private val bottom: Double,
    private val right: Double,
    private val top: Double,
    rotation: Int,
    val width: Double,
    val height: Double,
) {
    private val quarterTurns = Math.floorMod(rotation, QUARTER_TURNS)

    /** Box of a rectangle given in PDF space as `[left, top, right, bottom]` of the shown page; all zero stays zero. */
    fun rect(
        x0: Double,
        y0: Double,
        x1: Double,
        y1: Double,
    ): DoubleArray {
        if (x0 == 0.0 && y0 == 0.0 && x1 == 0.0 && y1 == 0.0) return DoubleArray(BOX)
        val ax = mapX(x0, y0)
        val ay = mapY(x0, y0)
        val bx = mapX(x1, y1)
        val by = mapY(x1, y1)
        return doubleArrayOf(minOf(ax, bx), minOf(ay, by), maxOf(ax, bx), maxOf(ay, by))
    }

    /** A point of the shown page in PDF space (the inverse of [rect]'s mapping): `[x, y]`. */
    fun pdf(
        x: Double,
        y: Double,
    ): DoubleArray =
        when (quarterTurns) {
            1 -> doubleArrayOf(y + left, x + bottom)
            2 -> doubleArrayOf(right - x, y + bottom)
            QUARTER_TURNS - 1 -> doubleArrayOf(right - y, top - x)
            else -> doubleArrayOf(x + left, top - y)
        }

    /** A point in PDF space on the shown page: `[x, y]`. */
    fun shown(
        x: Double,
        y: Double,
    ): DoubleArray = doubleArrayOf(mapX(x, y), mapY(x, y))

    private fun mapX(
        x: Double,
        y: Double,
    ): Double =
        when (quarterTurns) {
            1 -> y - bottom
            2 -> right - x
            QUARTER_TURNS - 1 -> top - y
            else -> x - left
        }

    private fun mapY(
        x: Double,
        y: Double,
    ): Double =
        when (quarterTurns) {
            1 -> x - left
            2 -> y - bottom
            QUARTER_TURNS - 1 -> right - x
            else -> top - y
        }

    private companion object {
        const val QUARTER_TURNS = 4
        const val BOX = 4
    }
}
