/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/**
 * The JNI bridge (src/native/fai_pdf_jni.c, library `faipdf`), shared by Android and the desktop JVM: the same
 * source folder is compiled into both targets. Only [PdfiumEngineThread] may call it. Strings go as NUL-free UTF-8
 * byte arrays (the bridge adds the terminator); a document handle is an opaque non-zero pointer, 0 means failure.
 * Changing a signature means raising [ABI] and FAI_BRIDGE_ABI in the C source together.
 */
internal object PdfiumNative {
    const val ABI: Int = 1

    // FPDF_GetLastError() codes (fpdfview.h) and the bridge's own codes.
    const val ERR_UNKNOWN: Int = 1
    const val ERR_FILE: Int = 2
    const val ERR_FORMAT: Int = 3
    const val ERR_PASSWORD: Int = 4
    const val ERR_SECURITY: Int = 5
    const val ERR_PAGE: Int = 6
    const val ERR_OUT_OF_MEMORY: Int = 100
    const val ERR_BITMAP: Int = 101

    @JvmStatic external fun abiVersion(): Int

    @JvmStatic external fun initLibrary()

    @JvmStatic external fun destroyLibrary()

    /** Returns a handle, or 0 with the error code in `error[0]`. */
    @JvmStatic external fun openFile(
        path: ByteArray,
        password: ByteArray?,
        error: IntArray,
    ): Long

    /** The bridge copies [data]; returns a handle, or 0 with the error code in `error[0]`. */
    @JvmStatic external fun openBytes(
        data: ByteArray,
        password: ByteArray?,
        error: IntArray,
    ): Long

    @JvmStatic external fun pageCount(handle: Long): Int

    /** Writes width and height in points into `size[0..1]`; false if the page does not exist. */
    @JvmStatic external fun pageSize(
        handle: Long,
        index: Int,
        size: DoubleArray,
    ): Boolean

    /** Renders into [argb] (`width * height` pixels, 0xAARRGGBB); returns 0 or an error code. */
    @JvmStatic external fun renderPage(
        handle: Long,
        index: Int,
        width: Int,
        height: Int,
        argb: IntArray,
    ): Int

    @JvmStatic external fun closeDocument(handle: Long)

    fun error(code: Int): PdfError =
        when (code) {
            ERR_FILE -> PdfError.FileNotReadable
            ERR_FORMAT -> PdfError.Damaged
            ERR_PASSWORD -> PdfError.PasswordRequired
            ERR_SECURITY -> PdfError.UnsupportedSecurity
            ERR_PAGE -> PdfError.PageNotFound
            ERR_OUT_OF_MEMORY, ERR_BITMAP -> PdfError.OutOfMemory
            else -> PdfError.Unknown(code)
        }
}
