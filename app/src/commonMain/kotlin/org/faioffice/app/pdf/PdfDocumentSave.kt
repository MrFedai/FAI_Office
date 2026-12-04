/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.faioffice.core.files.ByteSink
import org.faioffice.core.files.FileError
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.RandomAccessReader
import org.faioffice.core.files.SaveError
import org.faioffice.core.files.SaveResult
import org.faioffice.core.files.SaveSource
import org.faioffice.core.files.isLocked
import org.faioffice.engines.pdf.PdfBytes
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfSavable
import org.faioffice.engines.pdf.getOrNull
import org.faioffice.engines.pdf.savable

/** What the viewer reports after a save (a strip under the bar). */
sealed interface SaveNotice {
    /** The open file now holds the changes. */
    data object Saved : SaveNotice

    /** A copy with the changes was written as [name]; the open file stays as it was. */
    data class CopySaved(
        val name: String,
    ) : SaveNotice

    /** Nothing was written over anything (engine or file error). */
    data object Failed : SaveNotice

    /** Another program holds the file: "Save as copy" is the way out. */
    data object Locked : SaveNotice

    /** The platform cannot write this file in place (Web, a read-only grant): "Save as copy" is offered. */
    data object NotHere : SaveNotice
}

/**
 * The viewer's save flow (PHASE4_PLAN P4.6; form filling P4.7 and the page grid P4.9 use it too): whether the open
 * document has unsaved changes ([changed], set by [markChanged]), "Save" into the open file [ref] through the app's
 * one safe save (an incremental update where the engine writes one, else the whole file; then [reopen] opens the
 * saved file in the viewer), "Save as copy" to a new file the platform dialog picks ([files]), and the unsaved-changes
 * question when the viewer closes ([asking]). Saves run one at a time ([busy]); the open file is never written
 * outside safe save.
 */
@Stable
class PdfDocumentSave(
    private val ref: FileRef,
    private val files: PdfPageFiles?,
    private val reopen: suspend () -> Unit,
) {
    var changed: Boolean by mutableStateOf(false)
        private set

    var busy: Boolean by mutableStateOf(false)
        private set

    var notice: SaveNotice? by mutableStateOf(null)

    /** The unsaved-changes question is showing (the viewer is closing). */
    var asking: Boolean by mutableStateOf(false)

    /** Whether this platform can save at all (it has safe save and file dialogs). */
    val canSave: Boolean get() = files != null

    fun markChanged() {
        changed = true
        notice = null
    }

    /** The changes are thrown away (the viewer closes without saving). */
    fun discard() {
        changed = false
        asking = false
    }

    /**
     * Saves [document] into its own file: an incremental update first, the whole file when the engine cannot write
     * one. True when the file holds the changes; the document is then opened again from it.
     */
    suspend fun save(document: PdfDocument): Boolean {
        if (busy) return false
        val platform = files
        val savable = document.savable()
        if (platform == null || savable == null) {
            notice = SaveNotice.NotHere
            return false
        }
        busy = true
        try {
            val bytes = bytesOf(savable) ?: return failed(SaveNotice.Failed)
            val result = platform.safeSave.save(ref, BytesSource(bytes))
            if (result !is SaveResult.Saved) return failed(noticeOf(result))
            changed = false
            notice = SaveNotice.Saved
            reopen()
            return true
        } finally {
            busy = false
        }
    }

    /**
     * Writes [document] with its changes (as [save] does) to a new file the user picks (named from [stem]); the open file and
     * the unsaved state stay as they are. False when the user backed out or the write failed.
     */
    suspend fun saveAsCopy(
        document: PdfDocument,
        stem: String,
        title: String,
    ): Boolean {
        if (busy) return false
        val platform = files
        val savable = document.savable()
        if (platform == null || savable == null) {
            notice = SaveNotice.NotHere
            return false
        }
        val target = platform.createPdfs(stem, 1, title)?.firstOrNull() ?: return false
        busy = true
        try {
            val bytes = bytesOf(savable) ?: return failed(SaveNotice.Failed)
            val result = platform.safeSave.saveAsCopy(target.ref, BytesSource(bytes), target.overwrite)
            if (result !is SaveResult.Saved) return failed(SaveNotice.Failed)
            notice = SaveNotice.CopySaved(target.name)
            return true
        } finally {
            busy = false
        }
    }

    /**
     * The file with the changes: an incremental update of the original first (what other applications wrote stays,
     * a signature keeps covering what it signed), the whole file anew when the engine cannot write one.
     */
    private suspend fun bytesOf(savable: PdfSavable): PdfBytes? =
        savable.save(incremental = true).getOrNull() ?: savable.save(incremental = false).getOrNull()

    private fun failed(why: SaveNotice): Boolean {
        notice = why
        return false
    }

    private fun noticeOf(result: SaveResult): SaveNotice {
        val error = (result as? SaveResult.Failed)?.error
        // Opened for reading only (an Android grant without write access, a read-only file): not here.
        val readOnly = (error as? SaveError.File)?.error == FileError.ReadOnly
        return when {
            result.isLocked -> SaveNotice.Locked
            error == SaveError.Unsupported || readOnly -> SaveNotice.NotHere
            else -> SaveNotice.Failed
        }
    }

    /** The written file for safe save; it checks that what landed starts as a PDF. */
    private class BytesSource(
        private val bytes: PdfBytes,
    ) : SaveSource {
        override suspend fun writeTo(sink: ByteSink) = bytes.writeTo(sink)

        override suspend fun validate(written: RandomAccessReader): String? {
            val head = ByteArray(PDF_HEADER.length)
            val read = written.readAt(0L, head, 0, head.size)
            return if (read == head.size && head.decodeToString() == PDF_HEADER) null else "not a PDF header"
        }
    }

    private companion object {
        const val PDF_HEADER = "%PDF-"
    }
}
