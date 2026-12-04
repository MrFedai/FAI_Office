/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */
// The file name is shared with P4.6 (saving annotations), which adds its save types here.
@file:Suppress("ktlint:standard:filename")

package org.faioffice.engines.pdf

/**
 * An open document that can be written back as a file (PHASE4_PLAN P4.6, P4.7): its changes (annotations, filled
 * form fields) go into the bytes. Every native document implements it; the Web has no open documents ("not
 * available" at open). The bytes go to disk through the safe-save layer ([PdfBytes.writeTo]).
 */
interface PdfSavable {
    /**
     * The whole file with the changes made since opening: [incremental] appends them to the original bytes as an
     * incremental update (signatures stay valid for the part they cover), otherwise the file is written anew.
     */
    suspend fun save(incremental: Boolean): PdfResult<PdfBytes>
}
