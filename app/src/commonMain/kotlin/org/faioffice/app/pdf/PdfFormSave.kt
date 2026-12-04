/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.faioffice.core.files.ByteSink
import org.faioffice.core.files.SaveResult
import org.faioffice.core.files.SaveSource
import org.faioffice.engines.pdf.PdfBytes
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfResult
import org.faioffice.engines.pdf.PdfSavable

/** What "Save a copy" reports (a strip under the viewer bar). */
sealed interface FormNotice {
    data class Saved(
        val name: String,
    ) : FormNotice

    /** The engine or the write failed; the open file and the place picked are unchanged. */
    data object SaveFailed : FormNotice

    /** This platform cannot write a new file from here. */
    data object NoSaving : FormNotice
}

/**
 * "Save a copy…" of the filled form (P4.7), until the save flow of P4.6 (save, save as copy, ask on close) takes
 * over: the document with its filled fields, as an incremental update of the original (a signature keeps covering
 * what it signed), written by safe save to a new file the user picks through the page grid's dialogs (P4.9,
 * [PdfPageFiles]). The open file itself never changes here.
 */
class PdfFormSave(
    private val document: PdfDocument,
    private val files: PdfPageFiles?,
) {
    var busy: Boolean by mutableStateOf(false)
        private set

    var notice: FormNotice? by mutableStateOf(null)

    /** Asks where the copy goes (named from [stem]) and writes it; true when it was written. */
    suspend fun saveCopy(
        stem: String,
        title: String,
    ): Boolean {
        val platform = files
        val savable = document as? PdfSavable
        if (platform == null || savable == null) {
            notice = FormNotice.NoSaving
            return false
        }
        val target = platform.createPdfs(stem, 1, title)?.firstOrNull() ?: return false
        busy = true
        try {
            val bytes = (savable.save(incremental = true) as? PdfResult.Success)?.value
            val saved = bytes?.let { platform.safeSave.saveAsCopy(target.ref, BytesSource(it), target.overwrite) }
            val ok = saved is SaveResult.Saved
            notice = if (ok) FormNotice.Saved(target.name) else FormNotice.SaveFailed
            return ok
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
