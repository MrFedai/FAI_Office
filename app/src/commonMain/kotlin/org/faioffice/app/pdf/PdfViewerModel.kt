/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import org.faioffice.core.files.FileError
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfFormType
import org.faioffice.engines.pdf.PdfMetadata
import org.faioffice.engines.pdf.PdfPageSize
import org.faioffice.engines.pdf.PdfResult
import org.faioffice.engines.pdf.getOrNull

/** What the PDF viewer screen shows (PHASE4_PLAN P4.4): the pages, or the state that stops them. */
sealed interface PdfViewStatus {
    /** Opening the file. */
    data object Loading : PdfViewStatus

    /** The file needs a password; [wrong]: the last one given did not open it. [checking]: one is being tried. */
    data class Password(
        val wrong: Boolean,
        val checking: Boolean = false,
    ) : PdfViewStatus

    /**
     * Open: [pageSizes] of every page, [formType] for the read-only notice of an XFA form with page fallback,
     * [metadata] for the document information (null when the engine could not read it), [passwordProtected] when it
     * opened with a password.
     */
    data class Ready(
        val document: PdfDocument,
        val pageSizes: List<PdfPageSize>,
        val formType: PdfFormType,
        val metadata: PdfMetadata? = null,
        val passwordProtected: Boolean = false,
    ) : PdfViewStatus

    /** Not a PDF, damaged beyond repair or without pages. */
    data object Damaged : PdfViewStatus

    /** The engine cannot show it: an XFA-only form or an unknown security handler. */
    data class Unsupported(
        val feature: PdfError.Feature,
    ) : PdfViewStatus

    /** Gone: moved, renamed, deleted, drive not connected. */
    data object Missing : PdfViewStatus

    /** The grant is gone: pick the file again. */
    data object PermissionLost : PdfViewStatus

    /** Locked by another program, an I/O error, out of memory or an engine error. */
    data object Unreadable : PdfViewStatus

    /** No PDF engine on this platform (Web before Phase 10): the information page is shown instead. */
    data object NotAvailable : PdfViewStatus

    companion object {
        /** The state an engine error leads to; a password error asks again. */
        fun of(error: PdfError): PdfViewStatus =
            when (error) {
                PdfError.PasswordRequired -> {
                    Password(wrong = false)
                }

                PdfError.WrongPassword -> {
                    Password(wrong = true)
                }

                PdfError.Damaged, PdfError.PageNotFound -> {
                    Damaged
                }

                is PdfError.Unsupported -> {
                    Unsupported(error.feature)
                }

                is PdfError.NotAvailable -> {
                    NotAvailable
                }

                is PdfError.File -> {
                    when (error.error) {
                        FileError.NotFound, is FileError.WrongKind -> Missing
                        FileError.PermissionLost -> PermissionLost
                        else -> Unreadable
                    }
                }

                PdfError.FileNotReadable,
                PdfError.OutOfMemory,
                PdfError.Closed,
                is PdfError.InvalidArgument,
                is PdfError.Unknown,
                -> {
                    Unreadable
                }
            }
    }
}

/**
 * Where the reader is in a document, as the viewer saves it (Android process death, P4.4): [page] (the page at the
 * middle of the viewport), [offsetPt] (the top of the viewport from that page's top, in points; negative above it),
 * the [fit] mode and [zoom] (scale relative to 100 %; used when [fit] is [PdfFit.None]).
 */
data class PdfViewerPosition(
    val page: Int = 0,
    val offsetPt: Float = 0f,
    val fit: PdfFit = PdfFit.Width,
    val zoom: Float = 1f,
) {
    companion object {
        /** Saved as plain values a platform bundle holds: page, offset, fit name, zoom. */
        val Saver: Saver<PdfViewerPosition, Any> =
            listSaver<PdfViewerPosition, Any>(
                save = { listOf(it.page, it.offsetPt, it.fit.name, it.zoom) },
                restore = { saved ->
                    PdfViewerPosition(
                        page = saved[0] as Int,
                        offsetPt = saved[1] as Float,
                        fit = PdfFit.entries.firstOrNull { it.name == saved[2] } ?: PdfFit.Width,
                        zoom = saved[3] as Float,
                    )
                },
            )
    }
}

/**
 * Opens one PDF for the viewer screen through [open] (the file channel's [org.faioffice.app.files.FileHub.openPdf]
 * for the shown file, with the password when there is one) and keeps what came of it in [status]. A password is
 * kept nowhere: after process death the prompt asks again. [close] closes the open document.
 */
@Stable
class PdfViewerModel(
    private val open: suspend (password: String?) -> PdfResult<PdfDocument>,
) {
    var status: PdfViewStatus by mutableStateOf(PdfViewStatus.Loading)
        private set

    private var document: PdfDocument? = null
    private var closed = false
    private var loading = false

    /**
     * Opens the file without a password, once: a model already past [PdfViewStatus.Loading] (the screen came back
     * from the information page) keeps its document; a load cancelled on the way is tried again.
     */
    suspend fun load() {
        if (status != PdfViewStatus.Loading || loading) return
        loading = true
        try {
            attempt(null)
        } finally {
            loading = false
        }
    }

    /** Tries [password]: the pages on success, the prompt again with "wrong password" otherwise. */
    suspend fun submitPassword(password: String) {
        val current = status
        if (current !is PdfViewStatus.Password || current.checking) return
        status = current.copy(checking = true)
        try {
            attempt(password)
        } finally {
            // Cancelled on the way (the screen left): the prompt is ready again when it comes back.
            val after = status
            if (after is PdfViewStatus.Password && after.checking) status = after.copy(checking = false)
        }
    }

    private suspend fun attempt(password: String?) {
        if (closed) return
        when (val result = open(password)) {
            is PdfResult.Failure -> {
                status = PdfViewStatus.of(result.error)
            }

            is PdfResult.Success -> {
                val opened = result.value
                if (closed) {
                    opened.close()
                    return
                }
                document = opened
                openedWith = password
                status = ready(opened, password != null)
            }
        }
    }

    // The password the open document needed, for [reload] only (in memory while the document is open).
    private var openedWith: String? = null

    /**
     * Opens the file again after a save (P4.6): the saved file takes the open document's place, with the password
     * it was opened with, and the old document closes once the new one is there. Opening it can fail like the first
     * time (the state then says why).
     */
    suspend fun reload() {
        if (closed || document == null) return
        val old = document
        attempt(openedWith)
        if (document !== old) old?.close()
    }

    private suspend fun ready(
        opened: PdfDocument,
        withPassword: Boolean,
    ): PdfViewStatus {
        val sizes = opened.pageSizes()
        if (sizes == null) {
            document = null
            opened.close()
            return PdfViewStatus.Damaged
        }
        val metadata = opened.metadata().getOrNull()
        return PdfViewStatus.Ready(opened, sizes, metadata?.formType ?: PdfFormType.None, metadata, withPassword)
    }

    /** Closes the document (the screen left); later loads do nothing. */
    suspend fun close() {
        closed = true
        document?.close()
        document = null
        openedWith = null
    }
}
