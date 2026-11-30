/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/**
 * Android: libpdfium.so and the bridge libfaipdf.so from the APK's arm64-v8a libraries. They are packaged in P4.1b;
 * until then (and in host tests) loading fails and the engine answers [PdfError.NotAvailable].
 */
actual fun createPdfEngine(): PdfEngine = NativePdfEngine(::loadAndroidLibraries)

private fun loadAndroidLibraries(): String? =
    try {
        System.loadLibrary("pdfium")
        System.loadLibrary("faipdf")
        null
    } catch (e: UnsatisfiedLinkError) {
        "PDFium library not in this build: ${e.message}"
    }
