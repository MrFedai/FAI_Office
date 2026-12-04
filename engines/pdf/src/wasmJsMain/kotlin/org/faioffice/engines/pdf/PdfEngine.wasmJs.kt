/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/** Web: PDFium WASM arrives in Phase 10 (PHASE4_PLAN Decisions); until then the information page stays. */
actual fun createPdfEngine(): PdfEngine = UnavailablePdfEngine("PDFium is not available on the Web before Phase 10")

/** Web: no page editing before PDFium WASM either (P4.9). */
actual fun createPdfEditor(): PdfEditor = UnavailablePdfEditor("PDFium is not available on the Web before Phase 10")
