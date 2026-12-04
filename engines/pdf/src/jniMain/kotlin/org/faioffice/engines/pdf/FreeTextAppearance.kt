/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * The appearance of free text (P4.6): PDFium draws none of its own, so the bridge writes this content stream. One
 * line per line of the text (no wrapping), Helvetica at the chosen size and colour (`/Helv`, which PDFium and most
 * readers resolve to their standard Helvetica), WinAnsi codes; the Turkish letters WinAnsi lacks (ğ ş ı İ Ğ Ş) are
 * drawn without their mark, the /Contents keep them. The box ([size]) fits the text with a small padding.
 */
internal object FreeTextAppearance {
    const val BLACK: Int = 0xFF000000.toInt()

    private const val PADDING = 2.0
    private const val LEADING = 1.2
    private const val ASCENT = 0.75
    private const val EM = 1000.0
    private const val DEFAULT_WIDTH = 556
    private const val FIRST_ASCII = 32
    private const val LAST_ASCII = 126
    private const val FIRST_LATIN1 = 0xA0
    private const val LAST_LATIN1 = 0xFF
    private const val CHANNEL = 255.0
    private const val CENTI = 100.0
    private const val MILLI = 1000.0

    /** Helvetica advance widths (AFM, per 1000 em) of the 7-bit characters from space to tilde. */
    private val ASCII_WIDTHS: List<Int> by lazy {
        (
            "278 278 355 556 556 889 667 191 333 333 389 584 278 333 278 278 " +
                "556 556 556 556 556 556 556 556 556 556 278 278 584 584 584 556 " +
                "1015 667 667 722 722 667 611 778 722 278 500 667 556 833 722 778 " +
                "667 778 722 667 611 722 667 944 667 667 611 278 278 278 469 556 " +
                "333 556 556 500 556 556 278 556 556 222 222 500 222 833 556 556 " +
                "556 556 333 500 278 556 500 722 500 500 500 334 260 334 584"
        ).split(' ').map { it.toInt() }
    }

    /** WinAnsi characters of codes 0x80 to 0x9F in code order (NUL where the code is unused). */
    private const val WIN_ANSI_HIGH =
        "€\u0000‚ƒ„…†‡ˆ‰Š‹Œ\u0000Ž\u0000\u0000‘’“”•–—˜™š›œ\u0000žŸ"
    private const val WIN_ANSI_FIRST = 0x80

    /** Turkish letters outside WinAnsi, drawn as their base letter. */
    private val BASE_LETTER = mapOf('ğ' to 'g', 'Ğ' to 'G', 'ş' to 's', 'Ş' to 'S', 'ı' to 'i', 'İ' to 'I')

    private val TF = Regex("""([0-9.]+)\s+Tf""")
    private val RGB = Regex("""([0-9.]+)\s+([0-9.]+)\s+([0-9.]+)\s+rg""")
    private val GRAY = Regex("""([0-9.]+)\s+g(\s|$)""")

    /** Width and height in points of the box that holds [text] at [fontSize]. */
    fun size(
        text: String,
        fontSize: Double,
    ): Pair<Double, Double> {
        val lines = lines(text)
        val widest = lines.maxOf { line -> line.sumOf { widthOf(it) } } * fontSize / EM
        return widest + 2 * PADDING to lines.size * fontSize * LEADING + 2 * PADDING
    }

    /** The default appearance string: `/Helv <size> Tf <r> <g> <b> rg`. */
    fun da(
        fontSize: Double,
        color: Int,
    ): String = "/Helv ${number(fontSize)} Tf ${rgb(color)} rg"

    /** The content stream for [rect] (PDF space: left, bottom, right, top; the stream's BBox is the rect). */
    @Suppress("MagicNumber") // rect layout
    fun stream(
        rect: DoubleArray,
        text: String,
        fontSize: Double,
        color: Int,
    ): String {
        val x = rect[0] + PADDING
        val y = rect[3] - PADDING - fontSize * ASCENT
        val leading = fontSize * LEADING
        val shown =
            lines(text).mapIndexed { i, line -> (if (i == 0) "" else "T* ") + "<${hex(line)}> Tj" }.joinToString(" ")
        return "q BT /Helv ${number(fontSize)} Tf ${rgb(color)} rg ${number(x)} ${number(y)} Td " +
            "${number(leading)} TL $shown ET Q"
    }

    /** The text colour of a /DA string (`r g b rg` or `x g`), opaque; null when it names none. */
    fun colorOf(da: String): Int? {
        RGB.findAll(da).lastOrNull()?.let { match ->
            val (r, g, b) = match.destructured
            return argb(r.toDoubleOrNull(), g.toDoubleOrNull(), b.toDoubleOrNull())
        }
        val match = GRAY.findAll(da).lastOrNull() ?: return null
        val gray = match.groupValues[1].toDoubleOrNull()
        return argb(gray, gray, gray)
    }

    fun fontSizeOf(da: String): Double? =
        TF
            .find(da)
            ?.groupValues
            ?.get(1)
            ?.toDoubleOrNull()
            ?.takeIf { it > 0 }

    private fun lines(text: String): List<String> = text.replace("\r\n", "\n").split('\n', '\r')

    private fun codeOf(c: Char): Int {
        val base = BASE_LETTER[c] ?: c
        return when (base.code) {
            in FIRST_ASCII..LAST_ASCII, in FIRST_LATIN1..LAST_LATIN1 -> base.code
            else -> WIN_ANSI_HIGH.indexOf(base).takeIf { it >= 0 && base.code != 0 }?.plus(WIN_ANSI_FIRST) ?: '?'.code
        }
    }

    private fun widthOf(c: Char): Int {
        val code = codeOf(c)
        return if (code in FIRST_ASCII..LAST_ASCII) ASCII_WIDTHS[code - FIRST_ASCII] else DEFAULT_WIDTH
    }

    private fun hex(line: String): String =
        buildString {
            line.forEach {
                val code = codeOf(it)
                append(HEX_DIGITS[code shr NIBBLE]).append(HEX_DIGITS[code and NIBBLE_MASK])
            }
        }

    @Suppress("MagicNumber") // channels of 0xAARRGGBB
    private fun rgb(color: Int): String =
        listOf(color shr 16, color shr 8, color).joinToString(" ") { channel ->
            ((channel and 0xFF) / CHANNEL * MILLI).roundToLong().div(MILLI).toString()
        }

    @Suppress("MagicNumber") // channels of 0xAARRGGBB
    private fun argb(
        r: Double?,
        g: Double?,
        b: Double?,
    ): Int? {
        if (r == null || g == null || b == null) return null

        fun channel(v: Double) = (v.coerceIn(0.0, 1.0) * CHANNEL).roundToInt()

        return (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }

    private fun number(value: Double): String = ((value * CENTI).roundToLong() / CENTI).toString()

    private const val HEX_DIGITS = "0123456789ABCDEF"
    private const val NIBBLE = 4
    private const val NIBBLE_MASK = 0xF
}
