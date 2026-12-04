/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.animation.core.animate
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.faioffice.engines.pdf.PdfBitmap
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfPageSize
import org.faioffice.engines.pdf.PdfRegion
import org.faioffice.engines.pdf.PdfResult
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How the zoom follows the viewport: kept at fit width, at fit page, or where the user put it. */
enum class PdfFit { Width, Page, None }

/**
 * Fixed sizes of a canvas: [gapPx] around pages (device pixels), [actualSizeScale] the scale of 100 % (device
 * pixels per point: 96 dpi per density unit), [cacheBytes] the tile cache cap (64 MB, MASTER_SPEC section 7).
 */
data class PdfViewerMetrics(
    val gapPx: Float,
    val actualSizeScale: Float,
    val cacheBytes: Long = PdfViewerState.CACHE_BYTES,
)

/**
 * A tile of a page rendered at [scaleMilli] / 1000 pixels per point, [column] and [row] counted in [TILE_PX] steps
 * from the page's top left corner; or the low-resolution placeholder of the whole page ([PLACEHOLDER]). [source] 0
 * is the viewer's document; the page grid (P4.9) adds the placeholders of inserted files as sources 1, 2, ...
 */
data class TileKey(
    val page: Int,
    val scaleMilli: Int,
    val column: Int,
    val row: Int,
    val source: Int = 0,
) {
    val isPlaceholder: Boolean get() = scaleMilli == PLACEHOLDER

    companion object {
        const val PLACEHOLDER: Int = -1
        const val TILE_PX: Int = 512

        fun placeholder(
            page: Int,
            source: Int = 0,
        ): TileKey = TileKey(page, PLACEHOLDER, 0, 0, source)
    }
}

/** Columns [firstColumn]..[lastColumn] and rows [firstRow]..[lastRow] of a page's tile grid. */
internal data class TileRange(
    val firstColumn: Int,
    val lastColumn: Int,
    val firstRow: Int,
    val lastRow: Int,
)

/**
 * State of the PDF canvas (PHASE4_PLAN P4.3) over an open [document] whose shown page sizes are [pageSizes]:
 * zoom ([scale], device pixels per point), scroll position ([scrollX], [scrollY], content pixels at the top left of
 * the viewport), fit mode, and the tiles. Tiles are rendered at [renderScale], which follows [scale] once a zoom
 * gesture rests ([SETTLE_MS]); until then the canvas draws the tiles it has, scaled, over low-resolution page
 * placeholders. Rendering runs on the engine thread (the document's own actor) and the image conversion on
 * [renderContext]; the main thread only keeps state and draws ([run], the canvas).
 *
 * [metrics] holds the gap, the 100 % scale and the cache cap.
 */
@Stable
class PdfViewerState(
    val document: PdfDocument,
    private val pageSizes: List<PdfPageSize>,
    private val scope: CoroutineScope,
    metrics: PdfViewerMetrics,
    private val renderContext: CoroutineContext = Dispatchers.Default,
    private val toImage: (PdfBitmap) -> ImageBitmap = { it.toImageBitmap() },
    private val releaseImage: (ImageBitmap) -> Unit = { it.release() },
) {
    private val actualSizeScale = metrics.actualSizeScale
    val layout: PdfPageLayout = PdfPageLayout(pageSizes, metrics.gapPx)
    val pageCount: Int get() = layout.pageCount

    var viewportWidth: Float by mutableFloatStateOf(0f)
        private set
    var viewportHeight: Float by mutableFloatStateOf(0f)
        private set
    var scale: Float by mutableFloatStateOf(1f)
        private set
    var scrollX: Float by mutableFloatStateOf(0f)
        private set
    var scrollY: Float by mutableFloatStateOf(0f)
        private set
    var fit: PdfFit by mutableStateOf(PdfFit.Width)
        private set

    /** Scale the tiles are rendered at, in thousandths (0 until the viewport is known). */
    var renderMilli: Int by mutableIntStateOf(0)
        private set

    /** The previous [renderMilli]: its tiles are drawn under the current ones until those arrive. */
    internal var previousMilli: Int = 0
        private set

    val renderScale: Float get() = renderMilli / MILLI

    /** Bumped whenever the cache gains an image: the canvas reads it to redraw. */
    var tileVersion: Int by mutableIntStateOf(0)
        private set

    /** True when every visible tile at the current scale is drawn: the page is complete on screen. */
    var visibleReady: Boolean by mutableStateOf(false)
        private set

    /** Images released so far (tests); the trim after them waits until none has been for [TRIM_DELAY_MS]. */
    internal var released: Int = 0
        private set

    /** Engine memory trims asked for so far (tests). */
    internal var trims: Int = 0
        private set
    private var trimJob: Job? = null

    // Evicted and unstored images are released at once (their pixels are native memory), not left to the collector;
    // once the viewer is quiet the engine hands the freed memory back to the system (scheduleTrim).
    private val release: (ImageBitmap) -> Unit = { image ->
        releaseImage(image)
        released++
        scheduleTrim()
    }
    internal val cache: TileCache<TileKey, ImageBitmap> =
        TileCache(metrics.cacheBytes, release = release) { it.width.toLong() * it.height * BYTES_PER_PIXEL }
    internal val loader: TileLoader<TileKey, ImageBitmap> =
        TileLoader(
            scope,
            cache,
            load = ::render,
            onLoaded = {
                tileVersion++
                updateReady()
            },
            release = release,
        )
    private var visibleTiles: List<TileKey> = emptyList()

    /**
     * Pages whose thumbnails show now (the thumbnail panel, P4.4b). Their thumbnail is the page placeholder
     * ([TileKey.placeholder], [PLACEHOLDER_PX]): asked for after the visible tiles and kept in the one tile cache,
     * so the panel adds no second cache and at most the placeholders of the pages it shows.
     */
    var thumbnailPages: List<Int> by mutableStateOf(emptyList())

    /** Bytes held by the tile cache now. */
    val cacheBytes: Long get() = cache.bytes

    /** The page at the middle of the viewport. */
    val currentPage: Int get() = layout.pageAt(scrollY + viewportHeight / 2, scale)

    val minScale: Float
        get() = max(MIN_SCALE, layout.fitPageScale(0, viewportWidth, viewportHeight) * MIN_FIT_FACTOR)

    val maxScale: Float
        get() =
            min(
                PdfDocument.MAX_SCALE.toFloat(),
                max(actualSizeScale * MAX_ACTUAL_FACTOR, layout.fitWidthScale(viewportWidth) * MAX_FIT_FACTOR),
            )

    /** The canvas measured [width] x [height] device pixels; the fit mode, if any, follows. */
    fun setViewport(
        width: Float,
        height: Float,
    ) {
        if (width <= 0f || height <= 0f || (width == viewportWidth && height == viewportHeight)) return
        val page = currentPage
        val first = viewportWidth == 0f
        viewportWidth = width
        viewportHeight = height
        when (fit) {
            PdfFit.Width -> setScale(layout.fitWidthScale(width), Offset(width / 2, 0f))
            PdfFit.Page -> showPage(page, layout.fitPageScale(page, width, height))
            PdfFit.None -> clamp()
        }
        pendingStart?.let {
            pendingStart = null
            moveTo(it)
        }
        // The first layout renders at once: nothing to settle.
        if (first) settle()
    }

    private var pendingStart: PdfViewerPosition? = null

    /** Shows [start] (a saved [position]): now when the viewport is known, else at the first layout. */
    fun startAt(start: PdfViewerPosition) {
        if (viewportWidth > 0f) moveTo(start) else pendingStart = start
    }

    /** Where the reader is now, for saving ([startAt] restores it). */
    val position: PdfViewerPosition
        get() {
            val page = currentPage
            val offsetPt = (scrollY - layout.pageTop(page, scale)) / scale
            return PdfViewerPosition(page, offsetPt, fit, scale / actualSizeScale)
        }

    private fun moveTo(target: PdfViewerPosition) {
        val page = target.page.coerceIn(0, pageCount - 1)
        when (target.fit) {
            PdfFit.Page -> {
                fit = PdfFit.Page
                showPage(page, layout.fitPageScale(page, viewportWidth, viewportHeight))
                return
            }

            PdfFit.Width -> {
                fitWidth()
            }

            PdfFit.None -> {
                zoomTo(actualSizeScale * target.zoom)
            }
        }
        scrollY = layout.pageTop(page, scale) + target.offsetPt * scale
        clamp()
    }

    /** Scrolls by ([dx], [dy]) content pixels; answers what was consumed (less at the ends). */
    fun scrollBy(
        dx: Float,
        dy: Float,
    ): Offset {
        val x = scrollX
        val y = scrollY
        scrollX += dx
        scrollY += dy
        clamp()
        return Offset(scrollX - x, scrollY - y)
    }

    fun scrollToPage(page: Int) {
        scrollY = layout.pageTop(page.coerceIn(0, pageCount - 1), scale) - layout.gapPx
        clamp()
    }

    /**
     * The thumbnail of [page]: its placeholder from the one tile cache, null until rendered (ask for it through
     * [thumbnailPages]). Reading it follows new tiles, so a thumbnail shows once its render lands.
     */
    fun thumbnail(page: Int): ImageBitmap? {
        tileVersion
        return cache[TileKey.placeholder(page)]
    }

    /**
     * Placeholders the page grid shows now (P4.9), of any source: asked for after the panel's thumbnails and kept in
     * the same tile cache, so the grid adds no second cache either.
     */
    var gridThumbnails: List<TileKey> by mutableStateOf(emptyList())

    // Inserted files of the page grid: source n is extraSources[n - 1] (document and shown page sizes).
    private var extraSources: List<Pair<PdfDocument, List<PdfPageSize>>> = emptyList()

    private fun sizesOf(source: Int): List<PdfPageSize>? =
        if (source == 0) pageSizes else extraSources.getOrNull(source - 1)?.second

    /**
     * The page grid's inserted files, in source order from 1. Placeholders of sources that are no longer listed leave
     * the cache at once (their documents are about to close).
     */
    fun setGridSources(sources: List<Pair<PdfDocument, List<PdfPageSize>>>) {
        val kept = sources.size
        extraSources = sources
        cache.keys().filter { it.source > kept }.forEach { cache.remove(it) }
        if (sources.isEmpty()) gridThumbnails = emptyList()
    }

    /** The placeholder of [page] of [source] for the page grid; null until rendered (ask through [gridThumbnails]). */
    fun thumbnail(
        page: Int,
        source: Int,
    ): ImageBitmap? {
        tileVersion
        return cache[TileKey.placeholder(page, source)]
    }

    /** Page Down / Page Up: one viewport height less one gap ([pages] negative goes up). */
    fun scrollByScreens(pages: Int) {
        scrollBy(0f, pages * max(viewportHeight - layout.gapPx, 1f))
    }

    /**
     * The page under [point] (viewport pixels) and the point on it in page points from its top left corner (the
     * space of link rectangles); null between or beside pages.
     */
    fun pagePointAt(point: Offset): PdfPagePoint? {
        if (viewportWidth <= 0f) return null
        val y = scrollY + point.y
        val page = layout.pageAt(y, scale)
        val xPt = (scrollX + point.x - layout.pageLeft(page, scale, viewportWidth)) / scale
        val yPt = (y - layout.pageTop(page, scale)) / scale
        if (xPt < 0f || yPt < 0f || xPt > layout.widthPt(page) || yPt > layout.heightPt(page)) return null
        return PdfPagePoint(page, xPt.toDouble(), yPt.toDouble())
    }

    /** Multiplies the zoom by [factor], keeping the point at [anchor] (viewport pixels) where it is. */
    fun zoomBy(
        factor: Float,
        anchor: Offset,
    ) = zoomTo(scale * factor, anchor)

    fun zoomTo(
        target: Float,
        anchor: Offset = Offset(viewportWidth / 2, viewportHeight / 2),
    ) {
        fit = PdfFit.None
        setScale(target, anchor)
    }

    fun fitWidth() {
        fit = PdfFit.Width
        setScale(layout.fitWidthScale(viewportWidth), Offset(viewportWidth / 2, 0f))
    }

    fun fitPage() {
        fit = PdfFit.Page
        val page = currentPage
        showPage(page, layout.fitPageScale(page, viewportWidth, viewportHeight))
    }

    fun actualSize() = zoomTo(actualSizeScale)

    /** Double tap: zoomed in goes back to fit width, otherwise zooms in around [anchor]; animated. */
    suspend fun toggleZoom(anchor: Offset) {
        val fitWidth = layout.fitWidthScale(viewportWidth)
        if (scale > fitWidth * ZOOMED_IN) {
            animateZoom(fitWidth, anchor)
            fitWidth()
        } else {
            animateZoom(fitWidth * DOUBLE_TAP_FACTOR, anchor)
        }
    }

    private suspend fun animateZoom(
        target: Float,
        anchor: Offset,
    ) {
        animate(scale, target.coerceIn(minScale, maxScale)) { value, _ -> zoomTo(value, anchor) }
    }

    /**
     * Keeps state and tiles in step while the canvas is shown: the render scale follows the zoom once it rests, and
     * every change of position, zoom or viewport asks the loader for what is visible now (cancelling the rest).
     */
    suspend fun run() =
        coroutineScope {
            launch {
                snapshotFlow { scale }.collectLatest { value ->
                    if (renderMilli == 0) return@collectLatest
                    delay(SETTLE_MS)
                    settle(value)
                }
            }
            snapshotFlow {
                RequestInputs(scrollX, scrollY, scale, renderMilli, viewportWidth, viewportHeight, thumbnailPages) to
                    gridThumbnails
            }.collect { requestVisible() }
        }

    /**
     * The document's [page] changed (P4.6: an annotation was added, moved, recoloured or deleted): its tiles and
     * placeholder leave the cache and are rendered again.
     */
    fun invalidatePage(page: Int) = redrawPages(setOf(page))

    /** Stops all rendering and drops the cached images (the canvas left the screen). */
    fun dispose() {
        loader.reset()
        cache.clear()
        visibleTiles = emptyList()
    }

    private data class RequestInputs(
        val x: Float,
        val y: Float,
        val scale: Float,
        val milli: Int,
        val width: Float,
        val height: Float,
        val thumbnails: List<Int>,
    )

    /**
     * Asks the loader for the placeholders and tiles of the visible pages, then the placeholders of the shown
     * thumbnails ([thumbnailPages]), then the neighbours' placeholders.
     */
    internal fun requestVisible() {
        if (viewportWidth <= 0f || renderMilli == 0) return
        val pages = layout.pagesBetween(scrollY, scrollY + viewportHeight, scale)
        val wanted = ArrayList<TileKey>()
        for (page in pages) wanted += TileKey.placeholder(page)
        val tiles = ArrayList<TileKey>()
        for (page in pages) {
            val range = visibleTiles(page, renderMilli) ?: continue
            for (row in range.firstRow..range.lastRow) {
                for (column in range.firstColumn..range.lastColumn) tiles += TileKey(page, renderMilli, column, row)
            }
        }
        wanted += tiles
        for (page in thumbnailPages) {
            if (page in 0 until pageCount && page !in pages) wanted += TileKey.placeholder(page)
        }
        for (key in gridThumbnails) {
            if (key !in wanted && sizesOf(key.source)?.getOrNull(key.page) != null) wanted += key
        }
        if (!pages.isEmpty()) {
            val before = max(0, pages.first - PREFETCH_PAGES) until pages.first
            val after = pages.last + 1..min(pageCount - 1, pages.last + PREFETCH_PAGES)
            for (page in after) wanted += TileKey.placeholder(page)
            for (page in before.reversed()) wanted += TileKey.placeholder(page)
        }
        visibleTiles = tiles
        loader.request(wanted)
        updateReady()
    }

    /** The tiles of [page] at [milli] / 1000 px per pt that intersect the viewport; null when none does. */
    internal fun visibleTiles(
        page: Int,
        milli: Int,
    ): TileRange? {
        val left = layout.pageLeft(page, scale, viewportWidth)
        val top = layout.pageTop(page, scale)
        val x0 = max(0f, scrollX - left)
        val x1 = min(layout.pageWidth(page, scale), scrollX + viewportWidth - left)
        val y0 = max(0f, scrollY - top)
        val y1 = min(layout.pageHeight(page, scale), scrollY + viewportHeight - top)
        if (x1 <= x0 || y1 <= y0) return null
        val toRender = milli / MILLI / scale
        val tile = TileKey.TILE_PX.toFloat()
        val columns = ceil(renderedWidth(page, milli) / tile).toInt()
        val rows = ceil(renderedHeight(page, milli) / tile).toInt()
        return TileRange(
            floor(x0 * toRender / tile).toInt().coerceIn(0, columns - 1),
            (ceil(x1 * toRender / tile).toInt() - 1).coerceIn(0, columns - 1),
            floor(y0 * toRender / tile).toInt().coerceIn(0, rows - 1),
            (ceil(y1 * toRender / tile).toInt() - 1).coerceIn(0, rows - 1),
        )
    }

    /** Width in pixels of [page] laid out at [milli] / 1000 px per pt, rounded as the engine rounds it. */
    internal fun renderedWidth(
        page: Int,
        milli: Int,
    ): Int = max(1, (pageSizes[page].widthPt * milli / MILLI_D).roundToInt())

    internal fun renderedHeight(
        page: Int,
        milli: Int,
    ): Int = max(1, (pageSizes[page].heightPt * milli / MILLI_D).roundToInt())

    /** Pixel size of the placeholder of [page] of [source]: its longer side [PLACEHOLDER_PX]. */
    internal fun placeholderSize(
        page: Int,
        source: Int = 0,
    ): Pair<Int, Int> {
        val size = sizesOf(source)?.getOrNull(page) ?: return 1 to 1
        val factor = PLACEHOLDER_PX / max(size.widthPt, size.heightPt)
        return max(1, (size.widthPt * factor).roundToInt()) to max(1, (size.heightPt * factor).roundToInt())
    }

    private suspend fun render(key: TileKey): ImageBitmap? {
        // withContext throws if cancelled on the way back even when the block finished: the image made by then is
        // released here instead of waiting for the collector.
        var made: ImageBitmap? = null
        try {
            withContext(renderContext) {
                val result =
                    if (key.isPlaceholder) {
                        val (w, h) = placeholderSize(key.page, key.source)
                        val owner = if (key.source == 0) document else extraSources.getOrNull(key.source - 1)?.first
                        owner?.renderPage(key.page, w, h)
                    } else {
                        val left = key.column * TileKey.TILE_PX
                        val top = key.row * TileKey.TILE_PX
                        val width = min(TileKey.TILE_PX, renderedWidth(key.page, key.scaleMilli) - left)
                        val height = min(TileKey.TILE_PX, renderedHeight(key.page, key.scaleMilli) - top)
                        val region = PdfRegion(left, top, width, height)
                        document.renderRegion(key.page, key.scaleMilli / MILLI_D, region)
                    }
                made = (result as? PdfResult.Success)?.value?.let(toImage)
            }
        } catch (e: CancellationException) {
            made?.let(release)
            throw e
        }
        return made
    }

    /**
     * After images were released: once none has been for [TRIM_DELAY_MS] and no render is running, asks the engine
     * to hand the freed memory back to the system (malloc arenas keep it otherwise). One trim per quiet spell; the
     * trim itself runs on the engine thread.
     */
    private fun scheduleTrim() {
        if (trimJob?.isActive == true) return
        trimJob =
            scope.launch {
                var seen = -1
                while (seen != released || loader.inFlight.isNotEmpty()) {
                    seen = released
                    delay(TRIM_DELAY_MS)
                }
                trims++
                document.trimMemory()
                // Released while trimming: another quiet spell is due.
                if (released != seen) {
                    trimJob = null
                    scheduleTrim()
                }
            }
    }

    private fun updateReady() {
        visibleReady = renderMilli == milliOf(scale) && visibleTiles.isNotEmpty() && visibleTiles.all { it in cache }
    }

    private fun settle(value: Float = scale) {
        val milli = milliOf(value)
        if (milli == renderMilli) return
        previousMilli = renderMilli
        renderMilli = milli
    }

    /** Sets the scale keeping the content point under [anchor] (viewport pixels) in place. */
    private fun setScale(
        target: Float,
        anchor: Offset,
    ) {
        val old = scale
        val new = if (viewportWidth > 0f) target.coerceIn(minScale, maxScale) else target
        val ay = scrollY + anchor.y
        val page = layout.pageAt(ay, old)
        val inPagePt = (ay - layout.pageTop(page, old)) / old
        val fromCentrePt = (scrollX + anchor.x - layout.contentWidth(old, viewportWidth) / 2) / old
        scale = new
        scrollY = layout.pageTop(page, new) + inPagePt * new - anchor.y
        scrollX = layout.contentWidth(new, viewportWidth) / 2 + fromCentrePt * new - anchor.x
        clamp()
    }

    /** Scale [target] with [page] centred in the viewport. */
    private fun showPage(
        page: Int,
        target: Float,
    ) {
        scale = target.coerceIn(minScale, maxScale)
        scrollY = layout.pageTop(page, scale) - (viewportHeight - layout.pageHeight(page, scale)) / 2
        scrollX = (layout.contentWidth(scale, viewportWidth) - viewportWidth) / 2
        clamp()
    }

    private fun clamp() {
        scrollX = scrollX.coerceIn(0f, max(0f, layout.contentWidth(scale, viewportWidth) - viewportWidth))
        scrollY = scrollY.coerceIn(0f, max(0f, layout.contentHeight(scale) - viewportHeight))
    }

    /**
     * P4.7: what [pages] show changed (a form field was filled in): their images leave the cache, renders still
     * running are dropped (they may show the old value), and the visible ones are asked for again.
     */
    fun redrawPages(pages: Set<Int>) {
        if (pages.isEmpty()) return
        loader.reset()
        cache.keys().filter { it.source == 0 && it.page in pages }.forEach { cache.remove(it) }
        tileVersion++
        requestVisible()
    }

    companion object {
        /**
         * MASTER_SPEC section 7: decoded page / tile cache at most 64 MB; per platform ([pdfCacheBytes]): the desktop
         * keeps 40 MB so the process stays within the 300 MB viewing budget (owner, 04.12.2026).
         */
        val CACHE_BYTES: Long = pdfCacheBytes

        /** A zoom gesture is at rest after this long without change; tiles are then rendered at the new scale. */
        const val SETTLE_MS: Long = 150

        /** Quiet time after the last released image before the engine trims memory. */
        const val TRIM_DELAY_MS: Long = 500

        /** Longer side of a page placeholder, in pixels. */
        const val PLACEHOLDER_PX: Double = 192.0

        /** Placeholders rendered ahead above and below the visible pages. */
        const val PREFETCH_PAGES: Int = 2

        /** 100 % = 96 dpi: device pixels per point per density unit. */
        const val POINTS_TO_DP: Float = 96f / 72f

        private const val MILLI = 1000f
        private const val MILLI_D = 1000.0
        private const val MIN_SCALE = 0.01f
        private const val MIN_FIT_FACTOR = 0.5f
        private const val MAX_ACTUAL_FACTOR = 8f
        private const val MAX_FIT_FACTOR = 4f
        private const val ZOOMED_IN = 1.05f
        private const val DOUBLE_TAP_FACTOR = 2.5f

        internal fun milliOf(scale: Float): Int = max(1, (scale * MILLI).roundToInt())
    }
}

/** Loads the shown size of every page (an engine call each, on the engine thread). Null when one fails. */
suspend fun PdfDocument.pageSizes(): List<PdfPageSize>? =
    List(pageCount) { index -> (pageSize(index) as? PdfResult.Success)?.value ?: return null }
