/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import org.faioffice.app.pdf.PdfBudgetViewer
import org.faioffice.engines.pdf.createPdfEngine
import kotlin.system.exitProcess

private const val MILLIS_PER_SECOND = 1000L
private const val DEFAULT_SETTLE_SECONDS = 5L
private const val DEFAULT_SCROLL_PAGES = 20

/** The PDF the budget run views (FAI_BUDGET_PDF=<file>); null in every normal start. */
internal fun budgetPdf(env: (String) -> String? = System::getenv): String? =
    env("FAI_BUDGET_PDF")?.takeIf { it.isNotBlank() }

/**
 * PDF budget hook for ci/budget.sh (P4.3), shown over the app when FAI_BUDGET_PDF=<file> is set: opens the file in
 * the canvas ([PdfBudgetViewer]: `fai_budget pdf_first_page_ms`), scrolls FAI_BUDGET_PDF_SCROLL pages (default 20),
 * rests FAI_BUDGET_PROBE seconds (default 5), prints `fai_budget pdf_cache_bytes` and, where /proc exists,
 * `fai_budget pdf_pss_kb` (RAM while viewing), and exits; exit code 1 after `fai_budget pdf_error`.
 */
@Composable
internal fun PdfBudgetProbe(path: String) {
    val settleSeconds = System.getenv("FAI_BUDGET_PROBE")?.toLongOrNull() ?: DEFAULT_SETTLE_SECONDS
    val pages = System.getenv("FAI_BUDGET_PDF_SCROLL")?.toIntOrNull() ?: DEFAULT_SCROLL_PAGES
    val engine = remember { createPdfEngine() }
    PdfBudgetViewer(
        open = { engine.openFile(path) },
        report = { line ->
            probeLine(line)
            if (line.startsWith("fai_budget pdf_error")) exitProcess(1)
        },
        scrollPages = pages,
    ) { state ->
        delay(settleSeconds * MILLIS_PER_SECOND)
        probeLine("fai_budget pdf_cache_bytes ${state.cacheBytes}")
        pssKb()?.let { probeLine("fai_budget pdf_pss_kb $it") }
        exitProcess(0)
    }
}
