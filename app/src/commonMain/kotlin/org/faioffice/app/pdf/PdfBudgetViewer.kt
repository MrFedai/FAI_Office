/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.flow.first
import org.faioffice.app.theme.FaiTheme
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfPageSize
import org.faioffice.engines.pdf.PdfResult
import kotlin.math.min
import kotlin.time.TimeSource

/** Auto-scroll speed of the budget run, in page heights per second. */
private const val SCROLL_PAGES_PER_SECOND = 4f
private const val NANOS_PER_SECOND = 1e9f

/**
 * Budget measurement of the PDF canvas (ci/budget.sh, PHASE4_PLAN P4.3), shown over the app only on an explicit
 * trigger (desktop FAI_BUDGET_PDF, Android extra org.faioffice.extra.BUDGET_PDF); the viewer screen is P4.4. Opens the
 * document with [open], shows it at fit width and reports through [report]:
 * `fai_budget pdf_first_page_ms <ms>` from the open request to the frame after the first page is complete (every
 * visible tile at the current scale drawn), `fai_budget pdf_pages <n>`, or `fai_budget pdf_error <error>`. Then it
 * scrolls [scrollPages] pages at [SCROLL_PAGES_PER_SECOND] (0: none) and hands the state to [measure].
 */
@Composable
fun PdfBudgetViewer(
    open: suspend () -> PdfResult<PdfDocument>,
    report: (String) -> Unit,
    scrollPages: Int = 0,
    measure: suspend (PdfViewerState) -> Unit = {},
) {
    val start = remember { TimeSource.Monotonic.markNow() }
    var opened by remember { mutableStateOf<Pair<PdfDocument, List<PdfPageSize>>?>(null) }
    LaunchedEffect(Unit) {
        when (val result = open()) {
            is PdfResult.Failure -> {
                report("fai_budget pdf_error ${result.error}")
            }

            is PdfResult.Success -> {
                val sizes = result.value.pageSizes()
                if (sizes == null) report("fai_budget pdf_error page sizes") else opened = result.value to sizes
            }
        }
    }
    Box(Modifier.fillMaxSize().background(FaiTheme.colors.bg)) {
        val (document, sizes) = opened ?: return@Box
        val state = rememberPdfViewerState(document, sizes)
        val focus = remember { FocusRequester() }
        PdfCanvas(state, Modifier.fillMaxSize().focusRequester(focus))
        LaunchedEffect(state) {
            focus.requestFocus()
            snapshotFlow { state.visibleReady }.first { it }
            // The tile that completed the page invalidated the canvas: the next frame draws it, the one after
            // starts once it is on screen.
            withFrameNanos { }
            withFrameNanos { }
            report("fai_budget pdf_first_page_ms ${start.elapsedNow().inWholeMilliseconds}")
            report("fai_budget pdf_pages ${state.pageCount}")
            if (scrollPages > 0) autoScroll(state, scrollPages)
            measure(state)
        }
    }
}

/** Scrolls down [pages] pages, frame by frame at [SCROLL_PAGES_PER_SECOND], as a reader flicking through. */
private suspend fun autoScroll(
    state: PdfViewerState,
    pages: Int,
) {
    val target = state.layout.pageTop(min(pages, state.pageCount - 1), state.scale)
    var last = withFrameNanos { it }
    while (state.scrollY < target) {
        val now = withFrameNanos { it }
        val step = state.layout.pageHeight(0, state.scale) * SCROLL_PAGES_PER_SECOND * (now - last) / NANOS_PER_SECOND
        last = now
        if (state.scrollBy(0f, min(step, target - state.scrollY)).y <= 0f && step > 0f) break
    }
}
