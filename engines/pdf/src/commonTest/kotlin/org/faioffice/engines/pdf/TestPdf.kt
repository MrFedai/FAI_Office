/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/**
 * A small PDF written by code (until the P4.2 corpus arrives): two pages, page 1 is 200 x 100 pt with a black
 * rectangle from (20, 20) to (120, 70) in PDF space (origin bottom left), page 2 is an empty 300 x 400 pt page.
 * Classic cross-reference table with exact offsets, so PDFium opens it without repair.
 */
object TestPdf {
    const val PAGE1_WIDTH = 200.0
    const val PAGE1_HEIGHT = 100.0
    const val PAGE2_WIDTH = 300.0
    const val PAGE2_HEIGHT = 400.0

    /** The rectangle on page 1 in PDF points: left, bottom, right, top. */
    val rect = listOf(20, 20, 120, 70)

    val bytes: ByteArray by lazy { build() }

    private fun build(): ByteArray {
        val content = "0 0 0 rg ${rect[0]} ${rect[1]} ${rect[2] - rect[0]} ${rect[3] - rect[1]} re f\n"
        val objects =
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 100] /Contents 4 0 R /Resources << >> >>",
                "<< /Length ${content.length} >>\nstream\n${content}endstream",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Resources << >> >>",
            )
        val out = StringBuilder("%PDF-1.4\n")
        val offsets =
            objects.mapIndexed { i, body ->
                val offset = out.length
                out.append("${i + 1} 0 obj\n").append(body).append("\nendobj\n")
                offset
            }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { out.append(it.toString().padStart(10, '0')).append(" 00000 n \n") }
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().encodeToByteArray()
    }
}
