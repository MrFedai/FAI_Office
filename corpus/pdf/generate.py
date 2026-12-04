#!/usr/bin/env python3
# This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
# not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
"""Generates the PDF corpus of PHASE4_PLAN P4.2 into this folder (corpus/pdf).

Every file is written by this script from scratch: Python standard library only (zlib, hashlib), no fonts or images
from elsewhere, no timestamps, so a run gives the same bytes every time. Run without arguments; it writes the files
and prints each with its size. With --check it writes nothing and fails when a committed file differs from what it
would write (engines/pdf runs that before its corpus tests). The expected values (page counts, sizes, texts, outline) live in the contract test
engines/pdf/src/jniTest/kotlin/org/faioffice/engines/pdf/PdfCorpusContract.kt; change both together.

    python3 corpus/pdf/generate.py            # write
    python3 corpus/pdf/generate.py --check    # compare only
"""

import hashlib
import os
import struct
import sys
import zlib

OUT = os.path.dirname(os.path.abspath(__file__))

A4 = (595, 842)
LETTER = (612, 792)
A5 = (420, 595)

# ---- PDF writing ------------------------------------------------------------------------------------------------


def ascii_string(s):
    """A PDF literal string for 7-bit text."""
    return "(" + s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)") + ")"


def text_string(s):
    """A PDF text string: literal when ASCII, otherwise UTF-16BE with a byte order mark."""
    if all(32 <= ord(c) < 127 for c in s):
        return ascii_string(s)
    return "<FEFF" + s.encode("utf-16-be").hex().upper() + ">"


def literal_bytes(data):
    """A PDF literal string for encoded text bytes (content streams)."""
    out = bytearray(b"(")
    for b in data:
        if b in b"()\\":
            out += b"\\" + bytes([b])
        elif b < 32 or b > 126:
            out += b"\\%03o" % b
        else:
            out.append(b)
    return bytes(out + b")")


class Writer:
    """Objects in the order they are put; classic cross-reference table with exact offsets."""

    def __init__(self, version="1.7"):
        self.version = version
        self.order = []
        self.bodies = {}
        self.next = 1
        self.crypt = None  # (object number, bytes) -> bytes, for streams of an encrypted file

    def reserve(self):
        num = self.next
        self.next += 1
        return num

    def put(self, num, body):
        if isinstance(body, str):
            body = body.encode("latin-1")
        if num not in self.bodies:
            self.order.append(num)
        self.bodies[num] = body
        return num

    def add(self, body):
        return self.put(self.reserve(), body)

    def stream(self, num, data, extra="", compress=True):
        if compress:
            data = zlib.compress(data, 9)
            extra += " /Filter /FlateDecode"
        if self.crypt:
            data = self.crypt(num, data)
        head = ("<< /Length %d%s >>\nstream\n" % (len(data), extra)).encode("latin-1")
        return self.put(num, head + data + b"\nendstream")

    def add_stream(self, data, extra="", compress=True):
        return self.stream(self.reserve(), data, extra, compress)

    def build(self, trailer):
        out = bytearray(b"%PDF-" + self.version.encode() + b"\n%\xe2\xe3\xcf\xd3\n")
        offsets = {}
        for num in self.order:
            offsets[num] = len(out)
            out += b"%d 0 obj\n" % num + self.bodies[num] + b"\nendobj\n"
        xref = len(out)
        out += b"xref\n0 %d\n0000000000 65535 f \n" % self.next
        for num in range(1, self.next):
            out += (b"%010d 00000 n \n" % offsets[num]) if num in offsets else b"0000000000 65535 f \n"
        out += b"trailer\n<< /Size %d %s >>\nstartxref\n%d\n%%%%EOF\n" % (self.next, trailer.encode("latin-1"), xref)
        return bytes(out)


def file_id(name):
    return hashlib.md5(("fai-office-corpus/" + name).encode()).digest()


def id_entry(name):
    h = file_id(name).hex().upper()
    return "/ID [<%s> <%s>]" % (h, h)


# ---- Fonts --------------------------------------------------------------------------------------------------------

# Helvetica (a standard font, never embedded) with WinAnsi plus the Turkish letters WinAnsi lacks. No ToUnicode: text
# extraction goes through the glyph names, as in many real files.
TURKISH_EXTRA = {"Ğ": "Gbreve", "ğ": "gbreve", "İ": "Idotaccent", "ı": "dotlessi", "Ş": "Scedilla", "ş": "scedilla"}
TURKISH_CODES = {c: 128 + i for i, c in enumerate(TURKISH_EXTRA)}


def helvetica(w):
    differences = " ".join("/" + name for name in TURKISH_EXTRA.values())
    return w.add(
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding << /Type /Encoding "
        "/BaseEncoding /WinAnsiEncoding /Differences [128 %s] >> >>" % differences
    )


def latin(text):
    """Encodes text for the helvetica() font."""
    return bytes(TURKISH_CODES[c] if c in TURKISH_CODES else c.encode("cp1252")[0] for c in text)


class Type3Font:
    """A small embedded Type 3 font drawn by this script: one crude glyph per character, ToUnicode for the text.

    Codes 1..n in first-use order. The glyphs are boxes and strokes, not letters: what the corpus tests is that the
    engine renders an embedded font and extracts its text through ToUnicode.
    """

    def __init__(self, text):
        self.chars = []
        for c in text:
            if c not in self.chars:
                self.chars.append(c)
        assert len(self.chars) < 255

    def encode(self, text):
        return bytes(self.chars.index(c) + 1 for c in text)

    def add_to(self, w):
        procs = []
        widths = []
        for c in self.chars:
            cp = ord(c)
            if c == " ":
                widths.append(300)
                procs.append(w.add_stream(b"300 0 0 0 0 0 d1", compress=False))
                continue
            stem = 150 + (cp * 37) % 450  # stroke height from the code point, so glyphs differ
            x = 80 + (cp * 13) % 300
            glyph = "560 0 0 0 560 700 d1 40 0 480 60 re f %d 60 70 %d re f" % (x, stem)
            widths.append(560)
            procs.append(w.add_stream(glyph.encode(), compress=False))
        entries = "".join("<%02X> <%s>\n" % (i + 1, c.encode("utf-16-be").hex().upper()) for i, c in enumerate(self.chars))
        cmap = (
            "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
            "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
            "/CMapName /FAI-Corpus-UCS def\n/CMapType 2 def\n"
            "1 begincodespacerange\n<00> <FF>\nendcodespacerange\n"
            "%d beginbfchar\n%sendbfchar\n"
            "endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n" % (len(self.chars), entries)
        )
        to_unicode = w.add_stream(cmap.encode())
        names = " ".join("/g%d" % (i + 1) for i in range(len(self.chars)))
        char_procs = " ".join("/g%d %d 0 R" % (i + 1, num) for i, num in enumerate(procs))
        return w.add(
            "<< /Type /Font /Subtype /Type3 /FontBBox [0 0 560 700] /FontMatrix [0.001 0 0 0.001 0 0] "
            "/CharProcs << %s >> /Encoding << /Type /Encoding /Differences [1 %s] >> /FirstChar 1 /LastChar %d "
            "/Widths [%s] /Resources << >> /ToUnicode %d 0 R >>"
            % (char_procs, names, len(self.chars), " ".join(map(str, widths)), to_unicode)
        )


def text_block(font, size, x, y, lines, leading=None, encode=latin, mode=0):
    """Content stream operators writing lines from (x, y) downwards."""
    leading = leading or size * 1.4
    out = [b"BT /%s %d Tf %d Tr %g TL %g %g Td" % (font.encode(), size, mode, leading, x, y)]
    for i, line in enumerate(lines):
        out.append(literal_bytes(encode(line)) + (b" Tj" if i == 0 else b" '"))
    out.append(b"ET\n")
    return b" ".join(out)


# ---- Documents ----------------------------------------------------------------------------------------------------


def simple_pages(w, pages, font_resources, inherit=None):
    """Pages tree with one level: pages is a list of (content bytes, page dict extras). Returns (pages num, page nums)."""
    parent = w.reserve()
    nums = []
    for content, extra in pages:
        contents = w.add_stream(content)
        nums.append(
            w.add("<< /Type /Page /Parent %d 0 R /Contents %d 0 R%s >>" % (parent, contents, extra))
        )
    kids = " ".join("%d 0 R" % n for n in nums)
    w.put(
        parent,
        "<< /Type /Pages /Kids [%s] /Count %d /Resources << /Font << %s >> >>%s >>"
        % (kids, len(nums), font_resources, inherit or ""),
    )
    return parent, nums


def media(size):
    return " /MediaBox [0 0 %d %d]" % size


def info(w, title, subject=None):
    entries = "/Title %s /Author (FAI Office) /Producer (corpus/pdf/generate.py) " % text_string(title)
    entries += "/CreationDate (D:20261201120000Z) /ModDate (D:20261201120000Z)"
    if subject:
        entries += " /Subject " + text_string(subject)
    return w.add("<< %s >>" % entries)


def one_page():
    w = Writer("1.7")
    font = helvetica(w)
    content = text_block("F1", 18, 72, 760, ["Hello from the FAI Office corpus."])
    content += text_block("F1", 12, 72, 720, ["Tek sayfalık örnek belge.", "Second line of page one."])
    pages, _ = simple_pages(w, [(content, media(A4))], "/F1 %d 0 R" % font)
    meta = info(w, "FAI Office corpus: one page", "Tek sayfalık örnek")
    root = w.add("<< /Type /Catalog /Pages %d 0 R >>" % pages)
    return w.build("/Root %d 0 R /Info %d 0 R %s" % (root, meta, id_entry("one-page.pdf")))


# Page sizes of pages-20.pdf, in order: (media box, extra page entries); expected shown sizes in the contract test.
TWENTY = [A4, LETTER, (842, 595), A5]


def twenty_pages():
    w = Writer("1.7")
    font = helvetica(w)
    pages = []
    for i in range(20):
        size = TWENTY[i % len(TWENTY)]
        extra = media(size)
        if i == 4:
            extra += " /Rotate 90"
        if i == 5:
            extra += " /CropBox [50 50 545 792]"
        lines = ["Page %d of 20" % (i + 1), "Sayfa %d / 20: ığüşöç İĞÜŞÖÇ" % (i + 1)]
        pages.append((text_block("F1", 14, 60, size[1] - 80, lines), extra))
    tree, _ = simple_pages(w, pages, "/F1 %d 0 R" % font)
    meta = info(w, "FAI Office corpus: twenty pages")
    root = w.add("<< /Type /Catalog /Pages %d 0 R >>" % tree)
    return w.build("/Root %d 0 R /Info %d 0 R %s" % (root, meta, id_entry("pages-20.pdf")))


def hundred_pages():
    """100 pages under ten intermediate Pages nodes; MediaBox and Resources inherited from the root node."""
    w = Writer("1.7")
    font = helvetica(w)
    root_pages = w.reserve()
    nodes = []
    for n in range(10):
        node = w.reserve()
        kids = []
        for k in range(10):
            i = n * 10 + k + 1
            lines = ["Page %d of 100" % i, "Satır: hızlı kaydırma denemesi, sayfa %d." % i]
            contents = w.add_stream(text_block("F1", 14, 60, 760, lines))
            kids.append(w.add("<< /Type /Page /Parent %d 0 R /Contents %d 0 R >>" % (node, contents)))
        w.put(
            node,
            "<< /Type /Pages /Parent %d 0 R /Kids [%s] /Count 10 >>" % (root_pages, " ".join("%d 0 R" % k for k in kids)),
        )
        nodes.append(node)
    w.put(
        root_pages,
        "<< /Type /Pages /Kids [%s] /Count 100%s /Resources << /Font << /F1 %d 0 R >> >> >>"
        % (" ".join("%d 0 R" % n for n in nodes), media(A4), font),
    )
    root = w.add("<< /Type /Catalog /Pages %d 0 R >>" % root_pages)
    return w.build("/Root %d 0 R %s" % (root, id_entry("pages-100.pdf")))


class Lcg:
    """Deterministic pseudo-random numbers (the same corpus on every run)."""

    def __init__(self, seed):
        self.state = seed

    def next(self, bound):
        self.state = (self.state * 1103515245 + 12345) & 0x7FFFFFFF
        return self.state % bound


def scan_image(width, height, seed, bits):
    """A page that looks scanned: lines of word-like dark bars on paper with sparse speckles."""
    rnd = Lcg(seed)
    dark = [[False] * width for _ in range(height)]
    margin = width // 10
    y = height // 10
    line_height = max(4, height // 60)
    while y + line_height < height - height // 10:
        x = margin
        while x < width - margin:
            word = 3 + rnd.next(width // 12)
            for yy in range(y, y + line_height):
                for xx in range(x, min(x + word, width - margin)):
                    dark[yy][xx] = True
            x += word + 2 + rnd.next(line_height * 2)
        y += line_height * 2 + rnd.next(line_height)
    for _ in range(width * height // 400):
        dark[rnd.next(height)][rnd.next(width)] = True
    if bits == 8:
        rows = (bytes((30 if d else 246) for d in row) for row in dark)
        return b"".join(rows)
    out = bytearray()
    for row in dark:
        for x in range(0, width, 8):
            byte = 0
            for bit in range(8):
                white = x + bit >= width or not row[x + bit]
                byte = (byte << 1) | (1 if white else 0)
            out.append(byte)
    return bytes(out)


def scanned():
    w = Writer("1.7")
    font = helvetica(w)
    gray = w.add_stream(
        scan_image(425, 601, 7, 8),
        " /Type /XObject /Subtype /Image /Width 425 /Height 601 /ColorSpace /DeviceGray /BitsPerComponent 8",
    )
    mono = w.add_stream(
        scan_image(850, 1202, 11, 1),
        " /Type /XObject /Subtype /Image /Width 850 /Height 1202 /ColorSpace /DeviceGray /BitsPerComponent 1",
    )
    draw = b"q 595 0 0 842 0 0 cm /Im1 Do Q\n"
    # Page 1 carries an invisible OCR text layer (render mode 3), as scanners with OCR write it.
    ocr = text_block("F1", 12, 60, 760, ["Taranmış belge, sayfa 1."], mode=3)
    pages = [
        (draw + ocr, media(A4) + " /Resources << /Font << /F1 %d 0 R >> /XObject << /Im1 %d 0 R >> >>" % (font, gray)),
        (draw, media(A4) + " /Resources << /XObject << /Im1 %d 0 R >> >>" % mono),
    ]
    tree, _ = simple_pages(w, pages, "")
    root = w.add("<< /Type /Catalog /Pages %d 0 R >>" % tree)
    return w.build("/Root %d 0 R %s" % (root, id_entry("scanned.pdf")))


TURKISH_LINES = ["Türkçe metin: Çağrı ışığı İstanbul'da.", "Gümüşhane, Öğretmen, Şule, ılık süt."]


def turkish():
    w = Writer("1.7")
    font = helvetica(w)
    content = text_block("F1", 16, 72, 760, TURKISH_LINES)
    tree, _ = simple_pages(w, [(content, media(A4))], "/F1 %d 0 R" % font)
    meta = info(w, "Türkçe örnek", "İ ı Ğ ğ Ş ş")
    root = w.add("<< /Type /Catalog /Pages %d 0 R /Lang (tr-TR) >>" % tree)
    return w.build("/Root %d 0 R /Info %d 0 R %s" % (root, meta, id_entry("turkish.pdf")))


ARABIC_LINES = ["مرحبا بالعالم", "السلام عليكم"]


def arabic():
    """Arabic in an embedded Type 3 font with ToUnicode, glyphs placed right to left as producers write them."""
    w = Writer("1.7")
    latin_font = helvetica(w)
    t3 = Type3Font("".join(ARABIC_LINES))
    arabic_font = t3.add_to(w)
    content = text_block("F1", 12, 72, 780, ["Arabic sample (right to left):"])
    y = 740
    for line in ARABIC_LINES:
        # Visual order: the last letter of the line is drawn first, at the left.
        content += b"BT /F2 20 Tf 300 %d Td " % y + literal_bytes(t3.encode(line[::-1])) + b" Tj ET\n"
        y -= 40
    fonts = "/F1 %d 0 R /F2 %d 0 R" % (latin_font, arabic_font)
    tree, _ = simple_pages(w, [(content, media(A4))], fonts)
    root = w.add("<< /Type /Catalog /Pages %d 0 R /Lang (ar) >>" % tree)
    return w.build("/Root %d 0 R %s" % (root, id_entry("arabic.pdf")))


def outline_links():
    w = Writer("1.7")
    font = helvetica(w)
    tree = w.reserve()
    page_nums = [w.reserve() for _ in range(3)]
    annots = {0: [], 1: []}
    annots[0].append(w.add("<< /Type /Annot /Subtype /Link /Rect [72 700 300 720] /Border [0 0 0] "
                           "/Dest [%d 0 R /Fit] >>" % page_nums[2]))
    annots[0].append(w.add("<< /Type /Annot /Subtype /Link /Rect [72 660 300 680] /Border [0 0 0] "
                           "/A << /S /URI /URI (https://example.org/fai-office/links) >> >>"))
    annots[1].append(w.add("<< /Type /Annot /Subtype /Link /Rect [72 700 300 720] /Border [0 0 0] "
                           "/A << /S /GoTo /D [%d 0 R /Fit] >> >>" % page_nums[0]))
    texts = [
        ["Outline and links, page 1", "Go to page 3", "Open example.org"],
        ["Page 2", "Back to page 1"],
        ["Page 3", "End of the outline test."],
    ]
    for i, num in enumerate(page_nums):
        # Lines at 746, 706, 666: the second and third sit inside the link rectangles below.
        contents = w.add_stream(text_block("F1", 14, 72, 746, texts[i], leading=40))
        extra = " /Annots [%s]" % " ".join("%d 0 R" % a for a in annots[i]) if i in annots else ""
        w.put(num, "<< /Type /Page /Parent %d 0 R /Contents %d 0 R%s >>" % (tree, contents, extra))
    w.put(tree, "<< /Type /Pages /Kids [%s] /Count 3%s /Resources << /Font << /F1 %d 0 R >> >> >>"
          % (" ".join("%d 0 R" % n for n in page_nums), media(A4), font))
    outlines, a, a1, b, c = (w.reserve() for _ in range(5))
    w.put(a, "<< /Title %s /Parent %d 0 R /Next %d 0 R /First %d 0 R /Last %d 0 R /Count 1 /Dest [%d 0 R /Fit] >>"
          % (text_string("Bölüm 1: Giriş"), outlines, b, a1, a1, page_nums[0]))
    w.put(a1, "<< /Title %s /Parent %d 0 R /Dest [%d 0 R /XYZ 0 800 0] >>"
          % (text_string("1.1 Ayrıntılar"), a, page_nums[1]))
    w.put(b, "<< /Title %s /Parent %d 0 R /Prev %d 0 R /Next %d 0 R /A << /S /GoTo /D [%d 0 R /Fit] >> >>"
          % (text_string("Bölüm 2"), outlines, a, c, page_nums[2]))
    w.put(c, "<< /Title (Web site) /Parent %d 0 R /Prev %d 0 R /A << /S /URI /URI (https://example.org/fai-office) >> >>"
          % (outlines, b))
    w.put(outlines, "<< /Type /Outlines /First %d 0 R /Last %d 0 R /Count 3 >>" % (a, c))
    root = w.add("<< /Type /Catalog /Pages %d 0 R /Outlines %d 0 R /PageMode /UseOutlines >>" % (tree, outlines))
    return w.build("/Root %d 0 R %s" % (root, id_entry("outline-links.pdf")))


def acroform():
    w = Writer("1.7")
    font = helvetica(w)
    tree = w.reserve()
    page = w.reserve()
    field_ap = w.add_stream(
        b"/Tx BMC BT /Helv 12 Tf 2 5 Td " + literal_bytes(latin("Ayşe Yılmaz")) + b" Tj ET EMC",
        " /Type /XObject /Subtype /Form /BBox [0 0 250 20] /Resources << /Font << /Helv %d 0 R >> >>" % font,
    )
    on_ap = w.add_stream(b"0 g 3 3 14 14 re f", " /Type /XObject /Subtype /Form /BBox [0 0 20 20]")
    off_ap = w.add_stream(b"0 G 1 1 18 18 re S", " /Type /XObject /Subtype /Form /BBox [0 0 20 20]")
    name = w.add("<< /Type /Annot /Subtype /Widget /FT /Tx /T (ad) /V %s /Rect [150 700 400 720] /P %d 0 R /F 4 "
                 "/DA (/Helv 12 Tf 0 g) /AP << /N %d 0 R >> >>" % (text_string("Ayşe Yılmaz"), page, field_ap))
    check = w.add("<< /Type /Annot /Subtype /Widget /FT /Btn /T (onay) /V /Yes /AS /Yes /Rect [150 660 170 680] "
                  "/P %d 0 R /F 4 /AP << /N << /Yes %d 0 R /Off %d 0 R >> >> >>" % (page, on_ap, off_ap))
    content = text_block("F1", 12, 72, 705, ["Ad soyad:", "", "", "Onay:"], leading=13.3)
    content = text_block("F1", 16, 72, 780, ["Form örneği (AcroForm)"]) + content
    contents = w.add_stream(content)
    w.put(page, "<< /Type /Page /Parent %d 0 R /Contents %d 0 R /Annots [%d 0 R %d 0 R] >>"
          % (tree, contents, name, check))
    w.put(tree, "<< /Type /Pages /Kids [%d 0 R] /Count 1%s /Resources << /Font << /F1 %d 0 R >> >> >>"
          % (page, media(A4), font))
    form = w.add("<< /Fields [%d 0 R %d 0 R] /DA (/Helv 0 Tf 0 g) /DR << /Font << /Helv %d 0 R >> >> >>"
                 % (name, check, font))
    root = w.add("<< /Type /Catalog /Pages %d 0 R /AcroForm %d 0 R >>" % (tree, form))
    return w.build("/Root %d 0 R %s" % (root, id_entry("acroform.pdf")))


XDP = b"""<?xml version="1.0" encoding="UTF-8"?>
<xdp:xdp xmlns:xdp="http://ns.adobe.com/xdp/">
<template xmlns="http://www.xfa.org/schema/xfa-template/3.3/">
<subform name="form1" layout="tb"><pageSet><pageArea name="Page1"><contentArea x="0.25in" y="0.25in" w="8in" h="10.5in"/>
<medium stock="a4" short="210mm" long="297mm"/></pageArea></pageSet>
<subform w="8in" h="10in"><draw name="title" w="6in" h="0.5in"><value><text>FAI Office XFA corpus</text></value></draw>
<field name="name" w="4in" h="0.4in"><ui><textEdit/></ui></field></subform></subform>
</template>
</xdp:xdp>
"""


def xfa_only():
    """An XFA-only form: the PDF page is the usual "please wait" placeholder and the catalog says NeedsRendering."""
    w = Writer("1.7")
    font = helvetica(w)
    content = text_block("F1", 14, 72, 760, ["Please wait...", "This document is an XFA form."])
    tree, _ = simple_pages(w, [(content, media(A4))], "/F1 %d 0 R" % font)
    xfa = w.add_stream(XDP)
    form = w.add("<< /Fields [] /XFA %d 0 R >>" % xfa)
    root = w.add("<< /Type /Catalog /Pages %d 0 R /AcroForm %d 0 R /NeedsRendering true >>" % (tree, form))
    return w.build("/Root %d 0 R %s" % (root, id_entry("xfa-only.pdf")))


def signed():
    """A signature field with a signature dictionary and an exact ByteRange. The PKCS#7 blob is zeros: the file is
    signed in structure only (no certificate, nothing verifies), which is what the engine reads."""
    w = Writer("1.7")
    font = helvetica(w)
    tree = w.reserve()
    page = w.reserve()
    placeholder = "/ByteRange [0 0000000000 0000000000 0000000000]"
    sig = w.add("<< /Type /Sig /Filter /Adobe.PPKLite /SubFilter /adbe.pkcs7.detached %s /Contents <%s> "
                "/Name (FAI Office corpus) /M (D:20261201120000Z) /Reason (Corpus structure test, not a valid "
                "signature) >>" % (placeholder, "0" * 4096))
    field = w.add("<< /Type /Annot /Subtype /Widget /FT /Sig /T (Imza1) /Rect [0 0 0 0] /F 132 /P %d 0 R "
                  "/V %d 0 R >>" % (page, sig))
    contents = w.add_stream(text_block("F1", 16, 72, 760, ["İmzalı belge örneği", "Signed document sample."]))
    w.put(page, "<< /Type /Page /Parent %d 0 R /Contents %d 0 R /Annots [%d 0 R] >>" % (tree, contents, field))
    w.put(tree, "<< /Type /Pages /Kids [%d 0 R] /Count 1%s /Resources << /Font << /F1 %d 0 R >> >> >>"
          % (page, media(A4), font))
    form = w.add("<< /Fields [%d 0 R] /SigFlags 3 >>" % field)
    root = w.add("<< /Type /Catalog /Pages %d 0 R /AcroForm %d 0 R >>" % (tree, form))
    data = w.build("/Root %d 0 R %s" % (root, id_entry("signed.pdf")))
    start = data.index(b"/Contents <") + len(b"/Contents ")
    end = data.index(b">", start) + 1
    ranges = "/ByteRange [0 %d %d %d]" % (start, end, len(data) - end)
    return data.replace(placeholder.encode(), ranges.ljust(len(placeholder)).encode(), 1)


# ---- Encryption (standard security handler, revision 3, RC4 128-bit) -----------------------------------------------

PAD = bytes.fromhex("28BF4E5E4E758A4164004E56FFFA01082E2E00B6D0683E802F0CA9FE6453697A")
PERMISSIONS = -4


def rc4(key, data):
    s = list(range(256))
    j = 0
    for i in range(256):
        j = (j + s[i] + key[i % len(key)]) % 256
        s[i], s[j] = s[j], s[i]
    i = j = 0
    out = bytearray()
    for b in data:
        i = (i + 1) % 256
        j = (j + s[i]) % 256
        s[i], s[j] = s[j], s[i]
        out.append(b ^ s[(s[i] + s[j]) % 256])
    return bytes(out)


def md5(data):
    return hashlib.md5(data).digest()


def padded(password):
    return (password.encode("latin-1") + PAD)[:32]


def rc4_rounds(key, data):
    for i in range(1, 20):
        data = rc4(bytes(k ^ i for k in key), data)
    return data


def security(user, owner, doc_id):
    """(O, U, file key) per PDF 1.7 algorithms 3, 2 and 5."""
    h = md5(padded(owner))
    for _ in range(50):
        h = md5(h)
    o = rc4_rounds(h, rc4(h, padded(user)))
    key = md5(padded(user) + o + struct.pack("<i", PERMISSIONS) + doc_id)
    for _ in range(50):
        key = md5(key)
    u = rc4_rounds(key, rc4(key, md5(PAD + doc_id))) + bytes(16)
    return o, u, key


def encrypted(name, user, owner, lines):
    w = Writer("1.7")
    doc_id = file_id(name)
    o, u, key = security(user, owner, doc_id)
    w.crypt = lambda num, data: rc4(md5(key + num.to_bytes(3, "little") + b"\0\0")[:16], data)
    font = helvetica(w)
    tree, _ = simple_pages(w, [(text_block("F1", 16, 72, 760, lines), media(A4))], "/F1 %d 0 R" % font)
    encrypt = w.add("<< /Filter /Standard /V 2 /R 3 /Length 128 /P %d /O <%s> /U <%s> >>"
                    % (PERMISSIONS, o.hex().upper(), u.hex().upper()))
    root = w.add("<< /Type /Catalog /Pages %d 0 R >>" % tree)
    return w.build("/Root %d 0 R /Encrypt %d 0 R %s" % (root, encrypt, id_entry(name)))


def unsupported_security():
    """Encrypted with a security handler nobody implements: the engine must say "unsupported", not "damaged"."""
    w = Writer("1.7")
    font = helvetica(w)
    tree, _ = simple_pages(w, [(text_block("F1", 16, 72, 760, ["Unknown handler"]), media(A4))], "/F1 %d 0 R" % font)
    encrypt = w.add("<< /Filter /FAIUnknownHandler /V 2 /R 3 /Length 128 >>")
    root = w.add("<< /Type /Catalog /Pages %d 0 R >>" % tree)
    return w.build("/Root %d 0 R /Encrypt %d 0 R %s" % (root, encrypt, id_entry("unsupported-security.pdf")))


# ---- PDF/A --------------------------------------------------------------------------------------------------------


def s15(value):
    return struct.pack(">i", round(value * 65536))


def gray_icc():
    """A minimal ICC v2 grey display profile (gamma 2.2, D50 white), written field by field."""
    desc_text = b"FAI Office corpus gray\0"
    tags = [
        (b"desc", b"desc" + bytes(4) + struct.pack(">I", len(desc_text)) + desc_text + bytes(4 + 4 + 2 + 1 + 67)),
        (b"cprt", b"text" + bytes(4) + b"No copyright, use freely\0"),
        (b"wtpt", b"XYZ " + bytes(4) + s15(0.9642) + s15(1.0) + s15(0.8249)),
        (b"kTRC", b"curv" + bytes(4) + struct.pack(">IH", 1, 0x0233)),
    ]
    table = bytearray(struct.pack(">I", len(tags)))
    data = bytearray()
    offset = 128 + 4 + 12 * len(tags)
    for sig, body in tags:
        while len(body) % 4:
            body += b"\0"
        table += sig + struct.pack(">II", offset + len(data), len(body))
        data += body
    size = 128 + len(table) + len(data)
    header = (
        struct.pack(">I", size) + bytes(4) + struct.pack(">I", 0x02100000) + b"mntrGRAYXYZ "
        + struct.pack(">6H", 2026, 12, 1, 0, 0, 0) + b"acsp" + bytes(4 + 4 + 4 + 4 + 8) + struct.pack(">I", 0)
        + s15(0.9642) + s15(1.0) + s15(0.8249) + bytes(4 + 16 + 28)
    )
    assert len(header) == 128, len(header)
    return header + bytes(table) + bytes(data)


PDFA_LINES = ["PDF/A arşiv belgesi", "Gömülü yazı tipi, çıktı amacı ve XMP."]
PDFA_TITLE = "FAI Office PDF/A corpus"

XMP = """<?xpacket begin="﻿" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:pdfaid="http://www.aiim.org/pdfa/ns/id/"><pdfaid:part>1</pdfaid:part>\
<pdfaid:conformance>B</pdfaid:conformance></rdf:Description>
<rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title><rdf:Alt>\
<rdf:li xml:lang="x-default">%s</rdf:li></rdf:Alt></dc:title><dc:creator><rdf:Seq><rdf:li>FAI Office</rdf:li>\
</rdf:Seq></dc:creator></rdf:Description>
<rdf:Description rdf:about="" xmlns:pdf="http://ns.adobe.com/pdf/1.3/"><pdf:Producer>corpus/pdf/generate.py\
</pdf:Producer></rdf:Description>
<rdf:Description rdf:about="" xmlns:xmp="http://ns.adobe.com/xap/1.0/"><xmp:CreateDate>2026-12-01T12:00:00Z\
</xmp:CreateDate><xmp:ModifyDate>2026-12-01T12:00:00Z</xmp:ModifyDate></rdf:Description>
</rdf:RDF></x:xmpmeta>
<?xpacket end="w"?>""" % PDFA_TITLE


def pdfa():
    """PDF/A-1b in intent: every font embedded (Type 3), grey output intent with an ICC profile, XMP identification
    matching the Info dictionary. Not checked with a PDF/A validator (SOURCES.md)."""
    w = Writer("1.4")
    t3 = Type3Font("".join(PDFA_LINES))
    font = t3.add_to(w)
    content = b""
    y = 760
    for line in PDFA_LINES:
        content += b"BT /F1 18 Tf 72 %d Td " % y + literal_bytes(t3.encode(line)) + b" Tj ET\n"
        y -= 30
    tree, _ = simple_pages(w, [(content, media(A4))], "/F1 %d 0 R" % font)
    icc = w.add_stream(gray_icc(), " /N 1")
    intent = w.add("<< /Type /OutputIntent /S /GTS_PDFA1 /OutputConditionIdentifier (Custom) "
                   "/Info (Gray gamma 2.2) /DestOutputProfile %d 0 R >>" % icc)
    xmp = w.add_stream(XMP.encode("utf-8"), " /Type /Metadata /Subtype /XML", compress=False)
    meta = w.add("<< /Title %s /Author (FAI Office) /Producer (corpus/pdf/generate.py) "
                 "/CreationDate (D:20261201120000Z) /ModDate (D:20261201120000Z) >>" % text_string(PDFA_TITLE))
    root = w.add("<< /Type /Catalog /Pages %d 0 R /Metadata %d 0 R /OutputIntents [%d 0 R] >>" % (tree, xmp, intent))
    return w.build("/Root %d 0 R /Info %d 0 R %s" % (root, meta, id_entry("pdfa.pdf")))


# ---- Damaged and repaired files -----------------------------------------------------------------------------------


def no_root():
    w = Writer("1.7")
    font = helvetica(w)
    tree, _ = simple_pages(w, [(text_block("F1", 12, 72, 760, ["No root"]), media(A4))], "/F1 %d 0 R" % font)
    w.add("<< /Type /Catalog /Pages %d 0 R >>" % tree)
    return w.build(id_entry("no-root.pdf"))


def no_pages():
    w = Writer("1.7")
    tree = w.add("<< /Type /Pages /Kids [] /Count 0 >>")
    root = w.add("<< /Type /Catalog /Pages %d 0 R >>" % tree)
    return w.build("/Root %d 0 R %s" % (root, id_entry("no-pages.pdf")))


def no_pages_entry():
    """A catalog without /Pages."""
    w = Writer("1.7")
    root = w.add("<< /Type /Catalog >>")
    return w.build("/Root %d 0 R %s" % (root, id_entry("no-pages-entry.pdf")))


def pages_loop():
    """A page tree whose only kid is itself."""
    w = Writer("1.7")
    tree = w.reserve()
    w.put(tree, "<< /Type /Pages /Kids [%d 0 R] /Count 1 >>" % tree)
    root = w.add("<< /Type /Catalog /Pages %d 0 R >>" % tree)
    return w.build("/Root %d 0 R %s" % (root, id_entry("pages-loop.pdf")))


def root_not_dictionary():
    w = Writer("1.7")
    root = w.add("42")
    return w.build("/Root %d 0 R %s" % (root, id_entry("root-not-dictionary.pdf")))


def garbage():
    rnd = Lcg(3)
    body = bytes(rnd.next(256) for _ in range(4096))
    return b"%PDF-1.7\n" + body.replace(b"obj", b"ob_").replace(b"trailer", b"trailex") + b"\n%%EOF\n"


def shifted_xref(data):
    """The same file with every cross-reference offset off by 7 bytes: readers must rebuild the table."""
    head, sep, tail = data.partition(b"\nxref\n")
    lines = tail.split(b"\n")
    out = []
    for line in lines:
        if len(line) == 18 and line.endswith(b" 00000 n") and line[:10].isdigit():
            line = b"%010d" % (int(line[:10]) + 7) + line[10:]
        out.append(line)
    return head + sep + b"\n".join(out)


def main():
    one = one_page()
    twenty = twenty_pages()
    files = {
        "one-page.pdf": one,
        "pages-20.pdf": twenty,
        "pages-100.pdf": hundred_pages(),
        "scanned.pdf": scanned(),
        "turkish.pdf": turkish(),
        "arabic.pdf": arabic(),
        "outline-links.pdf": outline_links(),
        "acroform.pdf": acroform(),
        "form-fields.pdf": form_fields(),
        "xfa-only.pdf": xfa_only(),
        "signed.pdf": signed(),
        "password-user.pdf": encrypted("password-user.pdf", "fai-test", "fai-owner",
                                       ["Şifreli belge", "Opened with the user password."]),
        "password-owner-only.pdf": encrypted("password-owner-only.pdf", "", "fai-owner",
                                             ["Owner password only", "Opens without a password."]),
        "unsupported-security.pdf": unsupported_security(),
        "pdfa.pdf": pdfa(),
        # Repairable: the engine opens these by rebuilding the cross-reference table.
        "repaired/shifted-xref.pdf": shifted_xref(twenty),
        "repaired/truncated-startxref.pdf": twenty[: twenty.rindex(b"startxref")],
        # Opens (the page count is read from the tree) but its one page cannot load: page calls give PageNotFound.
        "pages-loop.pdf": pages_loop(),
        # Damaged beyond repair: each must give a typed error.
        "damaged/empty.pdf": b"",
        "damaged/not-a-pdf.pdf": b"This is plain text with a .pdf name, not a PDF.\n",
        "damaged/header-only.pdf": b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n",
        "damaged/garbage.pdf": garbage(),
        "damaged/truncated-half.pdf": twenty[: len(twenty) // 2],
        "damaged/truncated-one-page.pdf": one[: len(one) * 2 // 5],
        # Cut inside the cross-reference table: no trailer left, so the root cannot be found.
        "damaged/truncated-tail.pdf": twenty[: twenty.rindex(b"\nxref\n") + 40],
        "damaged/no-root.pdf": no_root(),
        "damaged/no-pages.pdf": no_pages(),
        "damaged/no-pages-entry.pdf": no_pages_entry(),
        "damaged/root-not-dictionary.pdf": root_not_dictionary(),
    }
    check = "--check" in sys.argv[1:]
    total = 0
    stale = []
    for name, data in files.items():
        path = os.path.join(OUT, name)
        total += len(data)
        if check:
            current = open(path, "rb").read() if os.path.isfile(path) else None
            if current != data:
                stale.append(name)
            continue
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f:
            f.write(data)
        print("%-34s %8d bytes" % (name, len(data)))
    # A PDF in the folder that the script no longer writes is stale too (removed in write mode).
    for folder, _, names in os.walk(OUT):
        for name in names:
            rel = os.path.relpath(os.path.join(folder, name), OUT).replace(os.sep, "/")
            if rel.endswith(".pdf") and rel not in files:
                if check:
                    stale.append(rel)
                else:
                    os.remove(os.path.join(OUT, rel))
                    print("%-34s removed" % rel)
    if check:
        if stale:
            print("corpus/pdf differs from generate.py: %s" % ", ".join(stale))
            print("regenerate with: python3 corpus/pdf/generate.py")
            return 1
        print("corpus/pdf matches generate.py: %d files, %d bytes" % (len(files), total))
        return 0
    print("%d files, %d bytes in %s" % (len(files), total, OUT))
    return 0


# ---- Form filling (PHASE4_PLAN P4.7) ------------------------------------------------------------------------------

# Field flags (/Ff, PDF 32000 12.7.3.1, 12.7.4).
FF_READ_ONLY = 1 << 0
FF_REQUIRED = 1 << 1
FF_MULTILINE = 1 << 12
FF_NO_TOGGLE_TO_OFF = 1 << 14
FF_RADIO = 1 << 15
FF_COMBO = 1 << 17
FF_MULTI_SELECT = 1 << 21


def form_fields():
    """Every AcroForm field type the viewer fills (P4.7), on two pages; the /Annots order is the tab order.

    Page 1: name (text, required), code (text, MaxLen 5), notes (multi-line text), agree (check box), size (radio
    group S / M / L, M chosen), city (combo box), langs (multi-select list box), ref (read-only text) and total
    (text with keystroke and calculate JavaScript, which the viewer never runs); the catalog also holds a
    document-level script. Page 2: signoff (text). Text and choice fields carry no appearance stream
    (/NeedAppearances): PDFium draws them, and writes one when a value changes. Streams are not compressed, so the
    file reads as text.
    """
    w = Writer("1.7")
    labels = helvetica(w)
    helv = w.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
    tree = w.reserve()
    first = w.reserve()
    second = w.reserve()
    da = "/DA (/Helv 11 Tf 0 g)"
    box = "/MK << /BC [0.4 0.4 0.4] /BG [1 1 1] >>"
    fields = []
    annots = {first: [], second: []}

    def widget(page, body):
        num = w.add("<< /Type /Annot /Subtype /Widget /P %d 0 R /F 4 %s >>" % (page, body))
        annots[page].append(num)
        return num

    def field(page, body):
        num = widget(page, body)
        fields.append(num)
        return num

    def appearance(ops, size=16):
        return w.add_stream(ops, " /Type /XObject /Subtype /Form /BBox [0 0 %d %d]" % (size, size), compress=False)

    off = appearance(b"1 g 0 0 16 16 re f 0.4 G 0.5 0.5 15 15 re S")
    on = appearance(b"1 g 0 0 16 16 re f 0.4 G 0.5 0.5 15 15 re S 0 g 4 4 8 8 re f")
    dot_off = appearance(b"1 g 0 0 14 14 re f 0.4 G 0.5 0.5 13 13 re S", 14)
    dot_on = appearance(b"1 g 0 0 14 14 re f 0.4 G 0.5 0.5 13 13 re S 0 g 4 4 6 6 re f", 14)

    field(first, "/FT /Tx /T (name) /TU (Full name) /Ff %d /Rect [200 740 450 760] %s %s" % (FF_REQUIRED, da, box))
    field(first, "/FT /Tx /T (code) /MaxLen 5 /Rect [200 710 300 730] %s %s" % (da, box))
    field(first, "/FT /Tx /T (notes) /Ff %d /Rect [200 630 450 700] %s %s" % (FF_MULTILINE, da, box))
    field(first, "/FT /Btn /T (agree) /V /Off /AS /Off /Rect [200 598 216 614] /AP << /N << /Yes %d 0 R /Off %d 0 R "
                 ">> >>" % (on, off))
    size = w.reserve()
    kids = []
    for i, state in enumerate(["S", "M", "L"]):
        x = 200 + 60 * i
        chosen = "M" if state == "M" else "Off"
        kids.append(widget(first, "/Parent %d 0 R /AS /%s /Rect [%d 570 %d 584] /AP << /N << /%s %d 0 R /Off %d 0 R "
                                  ">> >>" % (size, chosen, x, x + 14, state, dot_on, dot_off)))
    w.put(size, "<< /FT /Btn /T (size) /Ff %d /V /M /DV /M /Kids [%s] >>"
          % (FF_RADIO | FF_NO_TOGGLE_TO_OFF, " ".join("%d 0 R" % k for k in kids)))
    fields.append(size)
    field(first, "/FT /Ch /T (city) /Ff %d /Opt [(Ankara) (Istanbul) (Izmir)] /V (Ankara) /DV (Ankara) "
                 "/Rect [200 530 350 550] %s %s" % (FF_COMBO, da, box))
    field(first, "/FT /Ch /T (langs) /Ff %d /Opt [(English) (German) (French) (Turkish)] /Rect [200 440 350 520] %s %s"
          % (FF_MULTI_SELECT, da, box))
    field(first, "/FT /Tx /T (ref) /Ff %d /V (FAI-001) /Rect [200 410 350 430] %s %s" % (FF_READ_ONLY, da, box))
    keystroke = w.add("<< /S /JavaScript /JS (event.rc = false;) >>")
    calculate = w.add("<< /S /JavaScript /JS (event.value = 999;) >>")
    field(first, "/FT /Tx /T (total) /AA << /K %d 0 R /C %d 0 R >> /Rect [200 380 350 400] %s %s"
          % (keystroke, calculate, da, box))
    field(second, "/FT /Tx /T (signoff) /Rect [200 740 450 760] %s %s" % (da, box))

    rows = [("Name *", 745), ("Code (5)", 715), ("Notes", 685), ("Agree", 602), ("Size: S / M / L", 573),
            ("City", 535), ("Languages", 505), ("Reference", 415), ("Total", 385)]
    content = text_block("F1", 16, 72, 790, ["Form fields (AcroForm)"])
    for label, y in rows:
        content += text_block("F1", 11, 72, y, [label])
    pages = {first: content, second: text_block("F1", 11, 72, 746, ["Sign-off"])}
    for page, ops in pages.items():
        contents = w.add_stream(ops, compress=False)
        w.put(page, "<< /Type /Page /Parent %d 0 R /Contents %d 0 R /Annots [%s] >>"
              % (tree, contents, " ".join("%d 0 R" % a for a in annots[page])))
    w.put(tree, "<< /Type /Pages /Kids [%d 0 R %d 0 R] /Count 2%s /Resources << /Font << /F1 %d 0 R >> >> >>"
          % (first, second, media(A4), labels))
    form = w.add("<< /Fields [%s] /NeedAppearances true /DA (/Helv 0 Tf 0 g) /DR << /Font << /Helv %d 0 R >> >> >>"
                 % (" ".join("%d 0 R" % f for f in fields), helv))
    script = w.add("<< /S /JavaScript /JS (app.alert\\(1\\);) >>")
    names = w.add("<< /JavaScript << /Names [(open) %d 0 R] >> >>" % script)
    root = w.add("<< /Type /Catalog /Pages %d 0 R /AcroForm %d 0 R /Names %d 0 R >>" % (tree, form, names))
    return w.build("/Root %d 0 R /Info %d 0 R %s"
                   % (root, info(w, "Form fields"), id_entry("form-fields.pdf")))


if __name__ == "__main__":
    sys.exit(main())
