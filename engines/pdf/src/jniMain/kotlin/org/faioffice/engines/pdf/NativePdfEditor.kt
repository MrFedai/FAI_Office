/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/**
 * Page editing through the JNI bridge (P4.9): one [PdfiumNative.compose] call on the engine thread imports the picked
 * pages of the open [NativePdfDocument]s into a new document, orders and turns them, saves it into a [ComposeSink]
 * and closes it again. The sources hold the library while they are open, so the editor takes no hold of its own.
 */
internal object NativePdfEditor : PdfEditor {
    override suspend fun compose(pages: List<PdfPagePick>): PdfResult<PdfBytes> {
        if (pages.isEmpty()) return PdfResult.Failure(PdfError.InvalidArgument("no pages"))
        val documents = pages.map { it.document }.distinct()
        val native = documents.mapNotNull { it as? NativePdfDocument }
        if (native.size != documents.size) {
            return PdfResult.Failure(PdfError.InvalidArgument("a document of another engine"))
        }
        val index = documents.withIndex().associate { (i, document) -> document to i }
        val sourceOf = IntArray(pages.size) { index.getValue(pages[it].document) }
        val pageIndices = IntArray(pages.size) { pages[it].pageIndex }
        val turns = IntArray(pages.size) { Math.floorMod(pages[it].quarterTurns, QUARTER_TURNS) }
        for (pick in pages) {
            if (pick.pageIndex !in 0 until pick.document.pageCount) return PdfResult.Failure(PdfError.PageNotFound)
        }
        return PdfiumEngineThread.result {
            val handles = LongArray(native.size) { native[it].handleOnEngineThread }
            if (handles.any { it == 0L }) return@result PdfResult.Failure(PdfError.Closed)
            val sink = ComposeSink()
            val code = PdfiumNative.compose(handles, sourceOf, pageIndices, turns, sink)
            if (code == 0) PdfResult.Success(PdfBytes(sink.blocks)) else PdfResult.Failure(PdfiumNative.error(code))
        }
    }

    private const val QUARTER_TURNS = 4
}

/** Collects the blocks of a saved document; [write] is called from C on the engine thread (FPDF_FILEWRITE). */
internal class ComposeSink {
    val blocks = ArrayList<ByteArray>()

    /** Keeps the first [length] bytes of [buffer] (the bridge reuses it); false stops the save. */
    fun write(
        buffer: ByteArray,
        length: Int,
    ): Boolean {
        if (length !in 0..buffer.size) return false
        blocks += buffer.copyOf(length)
        return true
    }
}
