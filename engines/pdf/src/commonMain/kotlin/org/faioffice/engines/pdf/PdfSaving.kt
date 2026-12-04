/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/**
 * An open document that can be written back as a file with its changes (PHASE4_PLAN P4.6 annotations, P4.7 filled
 * form fields). Every open document of the native engine implements it; the Web engine opens none ("not available"
 * before that). The bytes go to disk through the safe-save layer ([PdfBytes.writeTo]).
 */
interface PdfSavable {
    /**
     * The whole file with the changes made since it was opened: with [incremental] the original bytes unchanged and an
     * update appended (what other applications wrote stays as it was, signatures stay valid for the part they cover),
     * otherwise a new whole file. Filled form fields are committed before writing. Runs on the engine thread; the
     * document stays open. A failure is [PdfResult.Failure] ([PdfError.Closed] once closed).
     */
    suspend fun save(incremental: Boolean): PdfResult<PdfBytes>
}

/** This document's [PdfSavable] side; null for a document of an engine that cannot save (the Web, test fakes). */
fun PdfDocument.savable(): PdfSavable? = this as? PdfSavable

/** This document's [PdfAnnotating] side; null for a document of an engine without annotation editing. */
fun PdfDocument.annotating(): PdfAnnotating? = this as? PdfAnnotating
