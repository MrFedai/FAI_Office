/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileRef
import org.faioffice.engines.pdf.PdfDocument
import org.faioffice.engines.pdf.PdfEngine
import org.faioffice.engines.pdf.PdfError
import org.faioffice.engines.pdf.PdfResult

/** Engine whose [open] answers what [answer] says for the file and password; it records every open. */
internal class ScriptedPdfEngine(
    private val answer: suspend (ref: FileRef, password: String?) -> PdfResult<PdfDocument>,
) : PdfEngine {
    val opened = mutableListOf<Pair<FileRef, String?>>()

    override suspend fun open(
        files: FileAccess,
        ref: FileRef,
        password: String?,
    ): PdfResult<PdfDocument> {
        opened += ref to password
        return answer(ref, password)
    }

    override suspend fun openFile(
        path: String,
        password: String?,
    ): PdfResult<PdfDocument> = PdfResult.Failure(PdfError.NotAvailable("test"))

    override suspend fun openBytes(
        bytes: ByteArray,
        password: String?,
    ): PdfResult<PdfDocument> = PdfResult.Failure(PdfError.NotAvailable("test"))

    override suspend fun close() = Unit
}
