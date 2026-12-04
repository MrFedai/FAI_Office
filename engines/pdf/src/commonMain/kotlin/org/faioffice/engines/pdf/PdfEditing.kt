/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import org.faioffice.core.files.ByteSink

/**
 * One page of a new document: page [pageIndex] of the open [document], turned [quarterTurns] quarter turns clockwise
 * on top of its own rotation (negative turns go anticlockwise).
 */
data class PdfPagePick(
    val document: PdfDocument,
    val pageIndex: Int,
    val quarterTurns: Int = 0,
)

/**
 * Page editing (PHASE4_PLAN P4.9): new PDFs made of pages of open documents. Every page operation (order, rotation,
 * deletion, extraction, merge, split) is the list of [PdfPagePick]s of the result, so the open documents never
 * change and undo is the list before. Runs on the engine thread like every PDFium call; failures are typed
 * ([PdfError.Damaged] when a source page cannot be copied, [PdfError.InvalidArgument] for a page outside its
 * document or a document of another engine, [PdfError.Closed] for a closed one).
 */
interface PdfEditor {
    /** Builds the PDF of [pages] in order (at least one), held in memory until written ([PdfBytes.writeTo]). */
    suspend fun compose(pages: List<PdfPagePick>): PdfResult<PdfBytes>
}

/** A whole PDF file made by [PdfEditor.compose], in blocks as the engine wrote it. */
class PdfBytes(
    private val blocks: List<ByteArray>,
) {
    /** Length of the file in bytes. */
    val size: Long = blocks.sumOf { it.size.toLong() }

    /** Writes the file to [sink] from the start (safe save's [org.faioffice.core.files.SaveSource.writeTo]). */
    suspend fun writeTo(sink: ByteSink) {
        for (block in blocks) sink.write(block)
    }

    /** The file as one array (tests, small files). */
    fun toByteArray(): ByteArray {
        val out = ByteArray(size.toInt())
        var at = 0
        for (block in blocks) {
            block.copyInto(out, at)
            at += block.size
        }
        return out
    }
}

/** The editor for documents of this platform's engine ([createPdfEngine]); Web: every call answers NotAvailable. */
expect fun createPdfEditor(): PdfEditor

/** Editor of a platform or build without PDFium: every call answers [PdfError.NotAvailable]. */
class UnavailablePdfEditor(
    private val reason: String,
) : PdfEditor {
    override suspend fun compose(pages: List<PdfPagePick>): PdfResult<PdfBytes> =
        PdfResult.Failure(PdfError.NotAvailable(reason))
}
