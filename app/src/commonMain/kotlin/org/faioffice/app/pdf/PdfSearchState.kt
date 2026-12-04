/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfPageMatches
import org.faioffice.engines.pdf.PdfTextMatch
import org.faioffice.engines.pdf.PdfTextQuery
import org.faioffice.engines.pdf.searchOrder
import org.faioffice.engines.pdf.searchText
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Search in the PDF viewer (PHASE4_PLAN P4.5) over [document]: the query bar's state and its results. [search] runs
 * the engine's page-by-page search ([searchText]) from the page in view, through [scope]; each page's matches join
 * [matches] in reading order as they arrive, and a new query, [close] or leaving the viewer cancels the search
 * between pages. The first match found becomes the current one; [next] and [previous] step through them (wrapping
 * round) and hand each to [onReveal] (the canvas scrolls to it). Only the matches are kept (their rectangles), never
 * a page's text, and at most [MAX_MATCHES] of them.
 */
@Stable
class PdfSearchState(
    val document: PdfDocument,
    private val scope: CoroutineScope,
    private val searchContext: CoroutineContext = EmptyCoroutineContext,
) {
    var isOpen: Boolean by mutableStateOf(false)
        private set

    var query: String by mutableStateOf("")

    /** The "Ignore accents" option (ş = s, é = e); case is always folded with the Turkish rules. */
    var ignoreAccents: Boolean by mutableStateOf(false)

    var matches: List<PdfTextMatch> by mutableStateOf(emptyList())
        private set

    /** Index of the current match in [matches]; -1 before the first one. */
    var currentIndex: Int by mutableIntStateOf(-1)
        private set

    /** True while pages are still being searched. */
    var running: Boolean by mutableStateOf(false)
        private set

    /** True when the search stopped at [MAX_MATCHES]. */
    var capped: Boolean by mutableStateOf(false)
        private set

    /** Pages searched so far and found without text (scans). */
    var noTextPages: Set<Int> by mutableStateOf(emptySet())
        private set

    /** Called with the match to show (the current one): the screen scrolls the canvas to it. */
    var onReveal: ((PdfTextMatch) -> Unit)? = null

    val current: PdfTextMatch? get() = matches.getOrNull(currentIndex)

    private var byPage: Map<Int, List<PdfTextMatch>> = emptyMap()
    private var job: Job? = null
    private var generation = 0

    /** The query and option the results are for; null before the first search. */
    private var searched: Pair<String, Boolean>? by mutableStateOf(null)

    /** True when the results belong to the query and option now in the bar (typing has not changed them). */
    fun isCurrent(): Boolean = searched == (query to ignoreAccents)

    /** The matches on [page] (for the highlight). */
    fun matchesOn(page: Int): List<PdfTextMatch> {
        matches // a new result redraws
        return byPage[page].orEmpty()
    }

    fun open() {
        isOpen = true
    }

    /** Closes the bar: the search stops and its highlight goes. */
    fun close() {
        isOpen = false
        query = ""
        reset()
        searched = null
    }

    /** Searches [query] from [fromPage] to the end and on from the first page; an empty query only clears. */
    fun search(fromPage: Int) {
        reset()
        searched = query to ignoreAccents
        val search = PdfTextQuery(query, ignoreAccents)
        if (search.isEmpty) return
        val run = ++generation
        running = true
        job =
            scope.launch(searchContext) {
                try {
                    document.searchText(search, searchOrder(fromPage, document.pageCount)).collect { add(it) }
                } finally {
                    if (run == generation) running = false
                }
            }
    }

    fun next() = step(1)

    fun previous() = step(-1)

    private fun step(by: Int) {
        val count = matches.size
        if (count == 0) return
        currentIndex = ((if (currentIndex < 0) 0 else currentIndex + by) % count + count) % count
        current?.let { onReveal?.invoke(it) }
    }

    private fun reset() {
        generation++
        job?.cancel()
        job = null
        running = false
        capped = false
        matches = emptyList()
        byPage = emptyMap()
        currentIndex = -1
        noTextPages = emptySet()
    }

    private fun add(result: PdfPageMatches) {
        if (!result.hasText) noTextPages = noTextPages + result.page
        if (result.matches.isEmpty()) return
        val room = MAX_MATCHES - matches.size
        val found = result.matches.take(room)
        // Pages arrive from the page in view onwards, then from the first page: keep reading order.
        val at = matches.indexOfFirst { it.page > result.page }.let { if (it < 0) matches.size else it }
        matches = matches.subList(0, at) + found + matches.subList(at, matches.size)
        byPage = byPage + (result.page to found)
        if (currentIndex < 0) {
            currentIndex = at
            current?.let { onReveal?.invoke(it) }
        } else if (at <= currentIndex) {
            currentIndex += found.size
        }
        if (matches.size >= MAX_MATCHES) {
            capped = true
            job?.cancel()
        }
    }

    companion object {
        /** Matches kept at most (each holds a few rectangles): a common word in a huge file stops there. */
        const val MAX_MATCHES: Int = 5_000
    }
}
