# PDF corpus: sources and licenses

Corpus of the PDF engine (PHASE4_PLAN P4.2, MASTER_SPEC section 11: every file freely redistributable).

**Source of every file:** written from scratch by [`generate.py`](generate.py) in this folder (Python standard
library only; no fonts, images or text taken from elsewhere; no timestamps, so the same bytes on every run).
**License of every file:** MPL-2.0, like the script that writes it; the files hold no third-party content.

Regenerate after changing the script, then commit the files with it:

```
python3 corpus/pdf/generate.py
```

`engines/pdf` checks before its tests that the committed files are exactly what the script writes
(`generate.py --check`, Gradle task `:engines:pdf:checkPdfCorpus`). The expected values (page counts, sizes, texts,
outline, errors) are in `engines/pdf/src/jniTest/kotlin/org/faioffice/engines/pdf/PdfCorpusContract.kt`.

No public (third-party) PDF is in the corpus yet: each would need its own row here with its origin and license.

| File | What it covers | Source | License |
|---|---|---|---|
| `one-page.pdf` | 1 page (A4), Info dictionary (Turkish subject in UTF-16) | generate.py | MPL-2.0 |
| `pages-20.pdf` | 20 pages: A4, Letter, A4 landscape, A5; page 5 `/Rotate 90`, page 6 crop box; Turkish text | generate.py | MPL-2.0 |
| `pages-100.pdf` | 100 pages in a two-level page tree, MediaBox and Resources inherited | generate.py | MPL-2.0 |
| `scanned.pdf` | Scanned-looking pages: 8-bit grey and 1-bit images; page 1 with an invisible OCR text layer | generate.py | MPL-2.0 |
| `turkish.pdf` | Turkish text in standard Helvetica through glyph names (no ToUnicode) | generate.py | MPL-2.0 |
| `arabic.pdf` | Arabic text, embedded Type 3 font with ToUnicode, glyphs placed right to left | generate.py | MPL-2.0 |
| `outline-links.pdf` | Nested outline (destinations, GoTo and URI actions), link annotations to a page and to a URI | generate.py | MPL-2.0 |
| `acroform.pdf` | AcroForm: text field and check box with appearance streams | generate.py | MPL-2.0 |
| `form-fields.pdf` | Form filling (P4.7): every AcroForm field type on two pages (text: required, MaxLen, multi-line, read-only; check box, radio group, combo, multi-select list), field and document JavaScript that is never run; uncompressed streams | generate.py | MPL-2.0 |
| `xfa-only.pdf` | XFA-only form (`NeedsRendering`): the engine answers "unsupported" | generate.py | MPL-2.0 |
| `signed.pdf` | Signature field and signature dictionary with an exact ByteRange; the PKCS#7 blob is zeros (signed in structure only, nothing verifies) | generate.py | MPL-2.0 |
| `password-user.pdf` | RC4 128-bit, revision 3; user password `fai-test`, owner password `fai-owner` | generate.py | MPL-2.0 |
| `password-owner-only.pdf` | Encrypted with an empty user password (opens without one); owner password `fai-owner` | generate.py | MPL-2.0 |
| `unsupported-security.pdf` | Unknown security handler: "unsupported", not "damaged" | generate.py | MPL-2.0 |
| `pdfa.pdf` | PDF/A-1b in intent: embedded (Type 3) font, grey output intent with an ICC profile written by the script, XMP identification; not checked with a PDF/A validator | generate.py | MPL-2.0 |
| `pages-loop.pdf` | Page tree whose only kid is itself: opens, every page call gives "page not found" | generate.py | MPL-2.0 |
| `repaired/shifted-xref.pdf` | `pages-20.pdf` with every cross-reference offset wrong: opens by rebuilding the table | generate.py | MPL-2.0 |
| `repaired/truncated-startxref.pdf` | `pages-20.pdf` cut before `startxref`: opens through repair | generate.py | MPL-2.0 |
| `damaged/empty.pdf` | Empty file | generate.py | MPL-2.0 |
| `damaged/not-a-pdf.pdf` | Plain text with a .pdf name | generate.py | MPL-2.0 |
| `damaged/header-only.pdf` | Only the `%PDF-` header | generate.py | MPL-2.0 |
| `damaged/garbage.pdf` | Header, 4 KB of pseudo-random bytes, `%%EOF` | generate.py | MPL-2.0 |
| `damaged/truncated-half.pdf` | First half of `pages-20.pdf` (catalog and page tree lost) | generate.py | MPL-2.0 |
| `damaged/truncated-one-page.pdf` | First 40 % of `one-page.pdf` | generate.py | MPL-2.0 |
| `damaged/truncated-tail.pdf` | `pages-20.pdf` cut inside the cross-reference table (no trailer) | generate.py | MPL-2.0 |
| `damaged/no-root.pdf` | Trailer without `/Root` | generate.py | MPL-2.0 |
| `damaged/no-pages.pdf` | Empty page tree | generate.py | MPL-2.0 |
| `damaged/no-pages-entry.pdf` | Catalog without `/Pages` | generate.py | MPL-2.0 |
| `damaged/root-not-dictionary.pdf` | `/Root` points at a number | generate.py | MPL-2.0 |

Every file under `damaged/` must give a typed error (`PdfError.Damaged`) through each way of opening.
