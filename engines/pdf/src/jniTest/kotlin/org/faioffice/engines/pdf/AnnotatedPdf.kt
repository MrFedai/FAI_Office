/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

/**
 * A PDF as another application leaves it annotated (P4.6), written here byte by byte: a highlight and an ink stroke
 * with their own appearance streams, a note with its popup, a link, a /Sound and a subtype no reader knows
 * (/FAIUnknown, with a private /FAIData entry). Page 2 is plain text to annotate. A4, two pages, Helvetica.
 * Annotation order on page 1: highlight, ink, note, popup, link, sound, unknown.
 */
internal object AnnotatedPdf {
    const val UNKNOWN_MARKER = "fai-unknown-marker"
    const val NOTE_TEXT = "Not: bu sayfayı gözden geçir"
    const val HIGHLIGHT_TEXT = "Önemli satır"
    const val AUTHOR = "Başka Uygulama"

    val bytes: ByteArray by lazy { build() }

    private fun text(s: String): String =
        if (s.all { it.code in ASCII }) {
            "($s)"
        } else {
            "<FEFF" + s.toByteArray(Charsets.UTF_16BE).joinToString("") { "%02X".format(it) } + ">"
        }

    private fun stream(
        content: String,
        extra: String,
    ): String = "<< /Length ${content.length}$extra >>\nstream\n$content\nendstream"

    private fun lines(vararg lines: String): String =
        "BT /F1 14 Tf 40 TL 72 746 Td " +
            lines.mapIndexed { i, line -> "($line) " + if (i == 0) "Tj" else "'" }.joinToString(" ") + " ET"

    private fun buildText(): String {
        val objects =
            listOf(
                // 1 catalog, 2 pages, 3 font, 4 and 5 pages, 6 and 7 page contents
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [4 0 R 5 0 R] /Count 2 /MediaBox [0 0 595 842] " +
                    "/Resources << /Font << /F1 3 0 R >> >> >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
                "<< /Type /Page /Parent 2 0 R /Contents 6 0 R " +
                    "/Annots [8 0 R 9 0 R 10 0 R 11 0 R 12 0 R 13 0 R 14 0 R] >>",
                "<< /Type /Page /Parent 2 0 R /Contents 7 0 R >>",
                stream(lines("Annotated by another application", "Highlighted line", "Ink below, note beside"), ""),
                stream(lines("Page 2: plain text to annotate", "Second line of page two", "Third line"), ""),
                // 8 highlight, 9 ink, 10 note, 11 popup, 12 link, 13 sound, 14 unknown
                "<< /Type /Annot /Subtype /Highlight /Rect [72 740 340 762] " +
                    "/QuadPoints [72 762 340 762 72 740 340 740] /C [1 0.9 0] /F 4 /T ${text(AUTHOR)} " +
                    "/Contents ${text(HIGHLIGHT_TEXT)} /P 4 0 R /AP << /N 15 0 R >> >>",
                "<< /Type /Annot /Subtype /Ink /Rect [95 495 205 525] /InkList [[100 500 150 520 200 500]] " +
                    "/C [0 0 1] /BS << /W 3 >> /F 4 /P 4 0 R /AP << /N 16 0 R >> >>",
                "<< /Type /Annot /Subtype /Text /Rect [500 700 520 720] /C [1 0.8 0] /F 4 /Name /Comment " +
                    "/Contents ${text(NOTE_TEXT)} /T (Other App) /Popup 11 0 R /P 4 0 R >>",
                "<< /Type /Annot /Subtype /Popup /Rect [520 600 595 720] /Parent 10 0 R /Open false /F 28 >>",
                "<< /Type /Annot /Subtype /Link /Rect [72 650 300 670] /Border [0 0 0] " +
                    "/A << /S /URI /URI (https://example.org/fai-office/annotations) >> >>",
                "<< /Type /Annot /Subtype /Sound /Rect [500 640 520 660] /F 4 /Sound 18 0 R /Name /Speaker >>",
                "<< /Type /Annot /Subtype /FAIUnknown /Rect [400 600 440 630] /F 4 /FAIData ($UNKNOWN_MARKER) " +
                    "/AP << /N 17 0 R >> >>",
                // 15 to 17 appearance streams, 18 the sound
                stream(
                    "/GS0 gs 1 0.9 0 rg 72 740 268 22 re f",
                    " /Type /XObject /Subtype /Form /BBox [72 740 340 762] " +
                        "/Resources << /ExtGState << /GS0 << /BM /Multiply >> >> >>",
                ),
                stream(
                    "0 0 1 RG 3 w 1 J 1 j 100 500 m 150 520 l 200 500 l S",
                    " /Type /XObject /Subtype /Form /BBox [95 495 205 525]",
                ),
                stream("0.5 g 400 600 40 30 re f", " /Type /XObject /Subtype /Form /BBox [400 600 440 630]"),
                stream("0".repeat(SOUND_BYTES), " /Type /Sound /R 8000 /C 1 /B 8 /E /Raw"),
            )
        val out = StringBuilder("%PDF-1.7\n")
        val offsets = mutableListOf<Int>()
        objects.forEachIndexed { i, body ->
            offsets += out.length
            out.append("${i + 1} 0 obj\n$body\nendobj\n")
        }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { out.append("%010d 00000 n \n".format(it)) }
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString()
    }

    private fun build(): ByteArray = buildText().toByteArray(Charsets.ISO_8859_1)

    private const val SOUND_BYTES = 800
    private val ASCII = 32..126
}
