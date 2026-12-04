/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfPageText
import org.faioffice.engines.pdf.PdfRect
import org.faioffice.engines.pdf.PdfTextPosition
import org.faioffice.engines.pdf.PdfTextSelection
import org.faioffice.engines.pdf.charIndexAt
import org.faioffice.engines.pdf.getOrNull
import org.faioffice.engines.pdf.hasText
import org.faioffice.engines.pdf.rects
import org.faioffice.engines.pdf.text
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** One end of a selection a finger can drag (the handles on a touch screen). */
enum class SelectionEnd { Start, End }

/**
 * Text selection of the PDF viewer (PHASE4_PLAN P4.5) over [document]: the selection itself ([selection], from the
 * engine's [PdfTextSelection]), the page texts it needs and the rectangles to highlight. Pointer positions come in as
 * page points ([PdfPagePoint]); a page's text is read on the engine thread through [scope] the first time it is
 * needed and kept for at most [MAX_TEXTS] pages (the pages being selected on), so a long document is never held whole.
 * A gesture on a page without text sets [noTextPage] (the viewer says "No text on this page").
 */
@Stable
@Suppress("TooManyFunctions") // one function per gesture, plus the page text cache behind them
class PdfSelectionState(
    val document: PdfDocument,
    private val scope: CoroutineScope,
    private val textContext: CoroutineContext = EmptyCoroutineContext,
) {
    var selection: PdfTextSelection? by mutableStateOf(null)
        private set

    /** The page a selection gesture last landed on without text; null once a gesture finds text. */
    var noTextPage: Int? by mutableStateOf(null)
        private set

    /** The selection was made by touch: its handles show (a mouse selection has none). */
    var touchHandles: Boolean by mutableStateOf(false)

    /** Bumped when a page text arrives: the highlight is drawn again. */
    var textVersion: Int by mutableIntStateOf(0)
        private set

    private val texts = LinkedHashMap<Int, PdfPageText>()
    private val waiting = HashMap<Int, (PdfPageText) -> Unit>()
    private val rectCache = HashMap<Int, List<PdfRect>>()

    /** The latest point a drag asked for: an older one whose text arrives late is not applied. */
    private var latest: PdfPagePoint? = null

    val hasSelection: Boolean get() = selection != null

    /** The text of [page] if it is already here (null otherwise: [load] it). */
    fun cachedText(page: Int): PdfPageText? = texts[page]

    /** The text of [page]: from the small cache, otherwise read from the engine; null when it cannot be read. */
    suspend fun load(page: Int): PdfPageText? {
        texts[page]?.let { return it }
        val text = document.pageText(page).getOrNull() ?: return null
        texts[page] = text
        while (texts.size > MAX_TEXTS) {
            val oldest = texts.keys.first { it !in pinnedPages() }
            texts.remove(oldest)
            rectCache.remove(oldest)
        }
        textVersion++
        return text
    }

    /** The two ends of the selection keep their pages' texts (handles and copy). */
    private fun pinnedPages(): Set<Int> = selection?.let { setOf(it.start.page, it.end.page) }.orEmpty()

    /**
     * Runs [block] with the text of [page] now when it is here, otherwise once it arrives; one read per page, and of
     * the requests made meanwhile only the latest runs.
     */
    private fun withText(
        page: Int,
        block: (PdfPageText) -> Unit,
    ) {
        val cached = texts[page]
        if (cached != null) {
            block(cached)
            return
        }
        val reading = waiting.containsKey(page)
        waiting[page] = block
        if (!reading) read(page)
    }

    /** Reads [page] ahead (the highlight of a page scrolled into view) without replacing a waiting request. */
    private fun prefetch(page: Int) {
        if (texts.containsKey(page) || waiting.containsKey(page)) return
        waiting[page] = {}
        read(page)
    }

    private fun read(page: Int) {
        scope.launch(textContext) {
            val text = load(page)
            val block = waiting.remove(page)
            if (text != null) block?.invoke(text)
        }
    }

    /** Selects the word at [point] (double click, long press). */
    fun selectWord(point: PdfPagePoint) {
        latest = point
        withText(point.page) { text ->
            if (latest !== point) return@withText
            val index = hit(point, text) ?: return@withText
            set(PdfTextSelection.word(point.page, text, index))
        }
    }

    /** Starts a selection at the character at [point] (a mouse drag past the slop). */
    fun startAt(point: PdfPagePoint) {
        latest = point
        withText(point.page) { text ->
            if (latest !== point) return@withText
            val index = hit(point, text) ?: return@withText
            val position = PdfTextPosition(point.page, index)
            set(PdfTextSelection(position, position))
        }
    }

    /**
     * Moves the moving end ([PdfTextSelection.focus]) to the character at [point] (a drag, Shift + click, a handle);
     * starts a selection there when there is none.
     */
    fun extendTo(point: PdfPagePoint) {
        val current = selection ?: return startAt(point)
        latest = point
        withText(point.page) { text ->
            if (latest !== point) return@withText
            // A page without text between selected pages keeps the selection where it was.
            val index = text.charIndexAt(point.xPt, point.yPt) ?: return@withText
            set(PdfTextSelection(selection?.anchor ?: current.anchor, PdfTextPosition(point.page, index)))
        }
    }

    /** A handle is taken: the other end becomes the anchor, so dragging moves [end]. */
    fun grab(end: SelectionEnd) {
        val current = selection ?: return
        selection =
            when (end) {
                SelectionEnd.Start -> PdfTextSelection(current.end, current.start)
                SelectionEnd.End -> PdfTextSelection(current.start, current.end)
            }
    }

    /** Shows [value] (a selection made elsewhere: screenshots, a restored state) once its pages' texts are here. */
    fun show(value: PdfTextSelection) {
        withText(value.start.page) { withText(value.end.page) { set(value) } }
    }

    /** Select all on [page]. */
    fun selectPage(page: Int) {
        withText(page) { text ->
            val whole = PdfTextSelection.wholePage(page, text)
            if (whole == null) {
                noTextPage = page
            } else {
                set(whole)
            }
        }
    }

    fun clear() {
        latest = null
        selection = null
        rectCache.clear()
    }

    /** The highlight rectangles of [page] (page points); empty while its text is on its way. */
    fun rectsOn(page: Int): List<PdfRect> {
        val current = selection ?: return emptyList()
        if (page !in current.pages) return emptyList()
        rectCache[page]?.let { return it }
        val text = texts[page]
        if (text == null) {
            prefetch(page)
            return emptyList()
        }
        return text.rects(current.rangeOn(page, text.charCount)).also { rectCache[page] = it }
    }

    /** The box of the character at one end, for its handle; null while its text is not here. */
    fun endBox(end: SelectionEnd): Pair<Int, PdfRect>? {
        val current = selection ?: return null
        val position = if (end == SelectionEnd.Start) current.start else current.end
        val text = texts[position.page] ?: return null
        if (position.index !in 0 until text.charCount) return null
        return position.page to text.box(position.index)
    }

    /** The selected text, every selected page read in turn (pages between the ends are read, not kept). */
    suspend fun selectedText(): String {
        val current = selection ?: return ""
        return current.text { page -> texts[page] ?: document.pageText(page).getOrNull() }
    }

    private fun hit(
        point: PdfPagePoint,
        text: PdfPageText,
    ): Int? {
        if (!text.hasText) {
            noTextPage = point.page
            return null
        }
        noTextPage = null
        return text.charIndexAt(point.xPt, point.yPt)
    }

    private fun set(value: PdfTextSelection) {
        rectCache.clear()
        selection = value
    }

    companion object {
        /** Page texts kept at once: the two ends of a selection and the pages a drag crosses. */
        const val MAX_TEXTS: Int = 4
    }
}
