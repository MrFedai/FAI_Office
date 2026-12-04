/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import org.faioffice.engines.pdf.createPdfEngine
import java.io.File

/**
 * PDF budget run on Android (ci/budget.sh, PHASE4_PLAN P4.3): `am start ... --es org.faioffice.extra.BUDGET_PDF
 * pages-100.pdf` shows the canvas over the app with that file from the app's external files folder
 * (`/sdcard/Android/data/org.faioffice/files`, where budget.sh pushes it) and logs, tag [LOG_TAG],
 * `fai_budget pdf_first_page_ms`, `fai_budget pdf_pages` (or `fai_budget pdf_error`), then
 * `fai_budget pdf_cache_bytes` whenever the tile cache size changes while budget.sh scrolls with `input swipe`.
 * The activity is exported, so any app could send the extra: only a file name directly in that folder is taken,
 * and the most it does is show that file.
 */
object AndroidPdfBudget {
    const val EXTRA_BUDGET_PDF: String = "org.faioffice.extra.BUDGET_PDF"
    const val LOG_TAG: String = "FaiPdf"
    private const val CACHE_LOG_MS = 500L

    /** The file to view, or null when [intent] does not ask for a budget run. */
    fun path(
        context: Context,
        intent: Intent?,
    ): String? {
        val name = intent?.getStringExtra(EXTRA_BUDGET_PDF) ?: return null
        val folder = context.getExternalFilesDir(null)?.canonicalFile ?: return null
        val file = File(folder, name).canonicalFile
        return file.path.takeIf { file.parentFile == folder }
    }

    /** [content] (the app), with the budget canvas over it when [path] is set. */
    @Composable
    fun Overlay(
        path: String?,
        content: @Composable () -> Unit,
    ) {
        Box(Modifier.fillMaxSize()) {
            content()
            if (path != null) Viewer(path)
        }
    }

    @Composable
    private fun Viewer(path: String) {
        val engine = remember { createPdfEngine() }
        PdfBudgetViewer(open = { engine.openFile(path) }, report = { Log.i(LOG_TAG, it) }) { state ->
            var logged = -1L
            while (true) {
                val bytes = state.cacheBytes
                if (bytes != logged) Log.i(LOG_TAG, "fai_budget pdf_cache_bytes $bytes")
                logged = bytes
                delay(CACHE_LOG_MS)
            }
        }
    }
}
