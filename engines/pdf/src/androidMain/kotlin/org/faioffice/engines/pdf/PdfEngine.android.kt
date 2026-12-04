/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/**
 * Android: libpdfium.so and the bridge libfaipdf.so from the APK's arm64-v8a libraries (engines/pdf builds them,
 * androidApp packages them). Where they are missing (Android host tests, a build without them) loading fails and
 * the engine answers [PdfError.NotAvailable].
 */
actual fun createPdfEngine(): PdfEngine = NativePdfEngine(::loadAndroidLibraries)

/** Page editing over the bridge (P4.9): it works on documents the engine opened, so the libraries are loaded. */
actual fun createPdfEditor(): PdfEditor = NativePdfEditor

private fun loadAndroidLibraries(): String? =
    try {
        // libfaipdf.so needs libpdfium.so (DT_NEEDED); loading PDFium first resolves it from the app's library folder.
        System.loadLibrary("pdfium")
        System.loadLibrary("faipdf")
        null
    } catch (e: UnsatisfiedLinkError) {
        "PDFium library not in this build: ${e.message}"
    }
