/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.faioffice.core.files.ByteSink
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.SafeSave
import org.faioffice.core.files.SaveResult
import org.faioffice.core.files.SaveSource
import org.faioffice.engines.pdf.PdfBytes
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfEditor
import org.faioffice.engines.pdf.PdfResult
import org.faioffice.engines.pdf.createPdfEditor

/** Where one new PDF goes: [ref] named [name]; [overwrite] when the platform dialog already asked about an old file. */
data class PdfSaveTarget(
    val ref: FileRef,
    val name: String,
    val overwrite: Boolean,
)

/**
 * The platform side of the page grid (P4.9): the dialogs that pick inserted files and the place of new files, and
 * the app's one [safeSave]. Desktop: the system open / save dialogs; Android: the SAF pickers (open documents,
 * create document). Null where the platform has neither (Web, tests without them).
 */
interface PdfPageFiles {
    val safeSave: SafeSave

    /**
     * Asks where [count] new PDFs go, named from [stem] ([pdfNames]). Desktop: one save dialog for `stem.pdf`; with
     * several files the others go beside it under the chosen name (`chosen-1.pdf` …, never over an existing file).
     * Android: a create-document dialog for each. Null when the user backed out (nothing is left behind).
     */
    suspend fun createPdfs(
        stem: String,
        count: Int,
        title: String,
    ): List<PdfSaveTarget>?

    /** Lets the user pick PDFs to insert (several at once); empty when the user backed out. */
    suspend fun pickPdfs(title: String): List<FileRef>
}

/** The page editor the grid writes with: this platform's engine (tests: a scripted one). */
val LocalPdfEditor = staticCompositionLocalOf<PdfEditor> { createPdfEditor() }

/** What the grid reports after an action (a strip under its bar). */
sealed interface GridNotice {
    /** New files written, by name. */
    data class Saved(
        val names: List<String>,
    ) : GridNotice

    /** The engine or the save failed; nothing was written over anything. */
    data object SaveFailed : GridNotice

    /** Picked files that did not open as PDFs (damaged, protected, not a PDF), by name. */
    data class NotOpened(
        val names: List<String>,
    ) : GridNotice

    /** This platform cannot write new files from here. */
    data object NoSaving : GridNotice
}

/** A file picked for insertion, open and measured, waiting in the merge order dialog. */
class PendingInsert(
    val source: PdfPageSource,
)

/**
 * The page grid's work (PHASE4_PLAN P4.9) over [edits]: writing new PDFs ([saveAs], [extract], [split]) through
 * [editor] and safe save to places the user picks ([files]), and opening files to insert ([pickInserts], [insert]).
 * [openPdf] opens a picked file through the same engine and file access as the viewer, [nameOf] gives its name.
 * [close] closes the inserted files; the viewer's own document stays with the viewer.
 */
@Stable
class PdfPageGridModel(
    val edits: PdfPageEdits,
    private val editor: PdfEditor,
    private val files: PdfPageFiles?,
    private val openPdf: suspend (FileRef) -> PdfResult<PdfDocument>,
    private val nameOf: suspend (FileRef) -> String,
) {
    /** A new file is being written. */
    var busy: Boolean by mutableStateOf(false)
        private set

    var notice: GridNotice? by mutableStateOf(null)

    /** Files picked for insertion, in the order the user sets in the merge dialog; empty when none waits. */
    var pending: List<PendingInsert> by mutableStateOf(emptyList())
        private set

    val canSave: Boolean get() = files != null

    /** Saves the whole grid as a new PDF named from [stem]; the undo history ends there. */
    suspend fun saveAs(
        stem: String,
        title: String,
    ) {
        if (write(listOf(edits.pages), stem, title)) edits.markSaved()
    }

    /** Writes the selected pages, in grid order, to a new PDF named from [stem]. */
    suspend fun extract(
        stem: String,
        title: String,
    ) {
        val selected = edits.selectedPages
        if (selected.isNotEmpty()) write(listOf(selected), stem, title)
    }

    /** Writes one new PDF per range of grid positions ([parseSplitRanges], [splitEvery]), named from [stem]. */
    suspend fun split(
        ranges: List<IntRange>,
        stem: String,
        title: String,
    ) {
        val pages = edits.pages
        val parts = ranges.map { range -> range.mapNotNull { pages.getOrNull(it) } }.filter { it.isNotEmpty() }
        if (parts.isNotEmpty()) write(parts, stem, title)
    }

    /** Picks files to insert and opens them; those that open wait in [pending] for the merge dialog. */
    suspend fun pickInserts(title: String) {
        val picker = files ?: return
        val refs = picker.pickPdfs(title)
        val opened = mutableListOf<PendingInsert>()
        val failed = mutableListOf<String>()
        for (ref in refs) {
            val name = nameOf(ref)
            val document = (openPdf(ref) as? PdfResult.Success)?.value
            val sizes = document?.pageSizes()
            if (document == null || sizes == null) {
                document?.close()
                failed += name
            } else {
                opened += PendingInsert(PdfPageSource(document, sizes, name))
            }
        }
        if (failed.isNotEmpty()) notice = GridNotice.NotOpened(failed)
        pending = opened
    }

    /** Puts open files in [pending] for the merge dialog (picked ones, or a screenshot's). */
    fun offer(sources: List<PdfPageSource>) {
        pending = sources.map(::PendingInsert)
    }

    /** The merge dialog moved the waiting file at [from] to [to]. */
    fun movePending(
        from: Int,
        to: Int,
    ) {
        if (from !in pending.indices || to !in pending.indices) return
        pending = pending.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Inserts the waiting files in their order at [PdfPageEdits.insertPosition]. */
    fun insert() {
        val numbers = pending.map { edits.addSource(it.source) }
        pending = emptyList()
        edits.insert(numbers, edits.insertPosition)
    }

    /** The merge dialog was cancelled: the waiting files close. */
    suspend fun cancelInsert() {
        val dropped = pending
        pending = emptyList()
        dropped.forEach { it.source.document.close() }
    }

    /** Closes the inserted and the waiting files (the grid left). */
    suspend fun close() {
        cancelInsert()
        edits.sources.drop(1).forEach { it.document.close() }
    }

    private suspend fun write(
        parts: List<List<GridPage>>,
        stem: String,
        title: String,
    ): Boolean {
        val platform = files
        if (platform == null) {
            notice = GridNotice.NoSaving
            return false
        }
        val targets = platform.createPdfs(stem, parts.size, title) ?: return false
        busy = true
        try {
            for ((part, target) in parts.zip(targets)) {
                val bytes = (editor.compose(edits.picks(part)) as? PdfResult.Success)?.value
                val saved = bytes?.let { platform.safeSave.saveAsCopy(target.ref, BytesSource(it), target.overwrite) }
                if (saved !is SaveResult.Saved) {
                    notice = GridNotice.SaveFailed
                    return false
                }
            }
            notice = GridNotice.Saved(targets.map { it.name })
            return true
        } finally {
            busy = false
        }
    }

    private class BytesSource(
        private val bytes: PdfBytes,
    ) : SaveSource {
        override suspend fun writeTo(sink: ByteSink) = bytes.writeTo(sink)
    }
}
