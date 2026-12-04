# FAI Office — DESIGN

Extends the shared design base `claude-ortak/tasarim/TEMEL.md` (kit v1.0, tokens 1.1.0). Only the differences and
the office-specific parts are written here; everything else follows TEMEL. Where the two disagree, this file wins.
Status: approved by the owner (P2.4, 2026-11-18). File screen patterns (section 6, "File screens", P3.8,
2026-11-22): approved by the owner (2026-11-22). PDF viewer patterns (section 6, "PDF viewer", P4.4a, and "PDF viewer panels and
dialogs", P4.4b): proposed, waiting for the owner's approval. PDF search and selection (section 6, P4.5): proposed.
PDF annotations and saving (section 6, P4.6): proposed.

## 1. Identity

- One visual identity for every module (MASTER_SPEC section 10): Home, Recent Files, Documents, Presentations,
  Spreadsheets, PDF, File Converter, Archive and Settings share one shell, one palette, one type scale. A module
  never gets its own accent, header colour or logo.
- Calm work desk (TEMEL 1): flat surfaces, thin lines, three surface steps `bg` → `surface` → `surface2`; shadow only
  on floating elements (menus, toasts, sheets).
- The document is the hero. Chrome (bars, panels) stays quiet so the page content carries the colour.
- Blue (`primary`) means interaction only: selected destination, primary button, link, focus ring.

## 2. Theme

- Two equal themes, dark and light. **Default: follow the system** (Android 10+, desktop, browser), owner decision
  2026-11-18 (TEMEL's "dark by default" does not apply). Settings override light / dark / system arrives in P2.5.
- Code: `ThemeMode { System, Light, Dark }`, `FaiTheme(mode) { … }`, colours through `FaiTheme.colors`, text through
  `FaiTheme.type` (`app/src/commonMain/kotlin/org/faioffice/app/theme/`).

### Language

- Strings live in `app/src/commonMain/composeResources/values/strings.xml` (English, default) and `values-tr/`; keys
  snake_case. No user-visible literal in code.
- Default: the system language. Override `AppLanguage { System, English, Turkish }` through `AppLanguageProvider`
  (`LocalAppLocale`, per-platform actual); the Settings control arrives in P2.5.
- Case conversion only through `String.uppercase(language)` / `lowercase(language)` (`core/.../text/Casing.kt`):
  tr and az map i -> İ, ı -> I, I -> ı, İ -> i. Bare `.uppercase()` is allowed in that file only.
- Gate: `ci/i18n.sh` (called by `ci/lint.sh`) checks literals, key parity and casing.

## 3. Colour

Kit colours unchanged, except three light-theme text colours the kit gets wrong (below 4.5:1 on `bg`):

| Token | Kit light | FAI Office light | Why |
|---|---|---|---|
| `pos` | `#0E8A5C` (3.96:1 on bg) | `#0B7A50` | text contrast |
| `warn` | `#A86300` (4.32:1) | `#9A5B00` | text contrast |
| `violet` | `#7C5AD9` (4.45:1) | `#6F4ACF` | text contrast |

Added: `text2` (second text step, TEMEL 3; the kit has only `text` and `muted`) and `onPrimary` (text on the primary
button). Not carried over (FAI Trade meanings): `posZ`, `negZ`, `violetOn`, `chartGrid`, the long / short / stop /
candle / price semantics and `planPanel`.

Status colours keep their kit names: `pos` success, `neg` error, `warn` warning; always with a word or a sign
(✓ ✕ !), never colour alone.

### File-type meaning colours

A file type is shown as a badge: the extension (or a sign) in the type colour on a 14 % tint of the same colour,
with the type name beside it. The colour is a meaning colour (TEMEL 2): it sits above blue and is never used for
buttons, links or selection. PDF red is close to `neg`; the badge always carries the extension, so they are never
confused.

| Kind | Token | Dark | Light | Badge |
|---|---|---|---|---|
| Document (DOCX, ODT, RTF, TXT) | `fileDocument` | `#4DB3F2` | `#0B67A6` | DOCX |
| Spreadsheet (XLSX, ODS, CSV) | `fileSpreadsheet` | `#3CC77F` | `#137A3E` | XLSX |
| Presentation (PPTX, ODP) | `filePresentation` | `#F28B50` | `#B0480C` | PPTX |
| PDF | `filePdf` | `#F4707C` | `#BD2440` | PDF |
| Archive (ZIP, 7Z, TAR, RAR) | `fileArchive` | `#D6A65C` | `#855A12` | ZIP |
| File converter (tool) | `fileConverter` = `violet` | `#A78BFA` | `#6F4ACF` | ↔ |
| Image (PNG, JPG, WebP, SVG) | `fileImage` | `#E07FD0` | `#9C2C86` | PNG |

Document is cyan-leaning (hue ≈ 203°) so it never reads as the interaction blue (≈ 219°).

### Contrast

Every text colour (`text`, `text2`, `muted`, `primaryInk`, `pos`, `neg`, `warn`, `violet`, every file colour) on
every surface (`bg`, `surface`, `surface2`, `input`), `onPrimary` on `primary`, and `text` / `primaryInk` / `violet`
on their tints over every surface reach ≥ 4.5:1 in both themes (73 pairs per theme; lowest 4.65 dark, 4.61 light).
Enforced by `ContrastTest` (desktop JVM) and printed by the generator. Not text colours, so not tested: `primary`
(fill and focus ring), `brand` (logo mark only), `border`, `border2`, `primarySoft`, `violetSoft` (tints).

## 4. Type

IBM Plex Sans for labels and sentences, IBM Plex Mono for numbers (sizes, page counts, dates, times, percentages).
Styles (`FaiTheme.type`), sizes in sp:

| Style | Size / line | Weight | Font | Use |
|---|---|---|---|---|
| `pageTitle` | 18 / 24 | 600 | Sans | top bar title |
| `cardTitle` | 14 / 20 | 600 | Sans | card and section titles |
| `bodyMobile` | 14 / 20 | 400 | Sans | body text on phone |
| `body` | 13 / 18 | 400 | Sans | body text on desktop, list rows |
| `button` | 13 / 18 | 500 | Sans | buttons |
| `small` | 12 / 16 | 400 | Sans | secondary lines, status |
| `label` | 11 / 14 | 500 | Sans | tags, tab labels, badges |
| `hero` | 26 / 32 | 600 | Mono | the one hero number (kit `price`) |
| `number` | 13 / 18 | 400 | Mono | sizes, counts |
| `numberSmall` | 12 / 16 | 400 | Mono | dates, times |

Document content uses the document's own fonts and the metric-compatible set of MASTER_SPEC section 6, never the
UI fonts.

### Fonts and size budget

- Bundled: Sans 400 / 500 / 600 / 700, Mono 400 / 500 (OFL 1.1), subset to Basic Latin, Latin-1, Latin Extended-A
  (Turkish İ ı Ş ş Ğ ğ), common punctuation, € ₺, arrows and math signs; hinting removed. Script:
  `bash tools/fonts/subset.sh [SOURCE_DIR]` (fonttools, MIT, in `~/dev/venv-fonttools`), output
  `app/src/commonMain/composeResources/font/` with the OFL texts beside the fonts.
- Measured (subset script, 18.11.2026): six faces 779 KB → 225 KB uncompressed, 102 KB gzip (-9). That is < 1 % of
  the Android 30 MB budget and ≈ 2 % of the Web 5 MB budget.

## 5. Spacing, radius, size

- Spacing scale (TEMEL 4): `FaiSpace.s2 … s32` = 2 · 4 · 6 · 8 · 10 · 12 · 14 · 16 · 20 · 24 · 32; kit names
  `pagePadX` 16, `pagePadXCompact` 12, `pagePadY` 14, `gap` 12, `cardPad` 16, `mobilePad` 12, `mobileGap` 10.
- Radius: control 8, segment 9, card 10, modal 14, chip 999.
- Sizes: top bar 52, phone tab bar 68, touch target ≥ 44, desktop control 36 (44 large), side navigation 232
  (rail 72), document toolbar 48, icon 20 (small 16), file badge 36, dialog ≤ 720, line 1; file screens (P3.8):
  list column `fileColumn` 128, detail label `detailLabel` 136, switch track `switchWidth` 40 x `switchHeight` 24
  with thumb `switchThumb` 18.
- Disabled 45 % opacity, file tint 14 %. Motion: hover 120 ms, state 220 ms, `CubicBezier(.2, .7, .2, 1)`; reduced
  motion → 0.

## 6. Layout per breakpoint

Width classes by window width in dp (`FaiBreakpoint`); content decides, not the device.

| Class | Width | Navigation | Page |
|---|---|---|---|
| Phone | < 600 | top bar + **bottom bar, 5 entries** | one column, page scrolls |
| Medium (tablet portrait, phone landscape) | 600–899 | top bar + **side rail** (72, icon + short label) | one or two columns, page scrolls |
| Compact desktop | 900–1279 | top bar + **side navigation** (232, collapsible to the rail) | fits the window, no page scroll |
| Desktop | ≥ 1280 | top bar + **side navigation** (232) | fits the window, multi-column |

Differences from TEMEL 5 (kit: phone < 900, desktop top tabs): an office suite has nine destinations, too many for
top tabs, and a tablet shows documents better with a side rail than with a phone bottom bar. Height ≤ 500 with touch
(phone landscape) uses the phone layout.

- **Phone bottom bar (≤ 5):** Home · Recent · Documents · PDF · Converter. Presentations, Spreadsheets and Archive
  open from Home (file-type tiles); Settings is a top bar icon (TEMEL 5). Proposal for owner approval.
- **Side navigation:** all nine destinations in spec order, Settings last; selected item `primarySoft` tint +
  `primaryInk` text.
- **Top bar:** title of the current destination, search, settings, theme; on desktop also open-file actions.
- Forms and dialogs: bottom sheet on phone, centred dialog ≤ 720 elsewhere (✕ + Esc).
- **Shell code** (P2.5a): `app/src/commonMain/kotlin/org/faioffice/app/shell/`; `shellLayoutFor(width, height,
  touch)` picks the layout, `ShellNavigator` is the back stack (Home is the root; back at Home goes to the system).
  Keyboard: Tab / Shift+Tab move focus, Enter / Space select, Alt+Left or Esc go back; the focus ring (`primary`,
  2 dp) shows only after a key press. Android: predictive back scales and fades the content.
- **Empty state** (P2.5b, `shell/EmptyState.kt`): every destination opens on one bordered `surface` card that fills
  the visible page (no blank page under a strip; Home keeps it at its own height above the tiles), content centred:
  large badge (`emptyBadge` 56, icon `iconLarge` 28, destination meaning colour on its 14 % tint), short title
  (`pageTitle`), one sentence (`body`, `bodyMobile` on phone, `text2`), then the primary action and the violet
  "In development" chip. An action that does not work yet is a `PrimaryButton` without handler: 45 % opacity, no
  focus, no click, marked disabled for accessibility; no fake function. Settings has no primary action. Home keeps
  the five file-type tiles below the card (order fixed).
- **Icons:** Lucide (ISC), stroke 2 on the 24 grid, drawn at `icon` 20 and tinted with theme colours; path data
  local in `shell/FaiIcons.kt` with the ISC notice. No remote icon or icon font.
- **Empty state with a working action** (P3.8): once the action works the card keeps its layout, the primary button
  is enabled and may be followed by a secondary one ("Add folder"); the violet "In development" chip stays only next
  to an action that does not work yet (File Converter until Phase 6).

### File screens (P3.8)

Code: `app/src/commonMain/kotlin/org/faioffice/app/screens/` (patterns in `FilePatterns.kt`, screens beside it),
state in `files/FilesModel.kt` over the file channel (`FileHub`, `FileLibrary`). Every value below is a token.

**Patterns**

- **Section card:** bordered `surface` card, radius `card` 10, vertical padding 4; optional title row (`cardTitle`,
  `text`, at least control height + 8) with its controls at the end; content runs edge to edge (rows draw their own
  hover). Padding inside: 12 on phone, `cardPad` 16 elsewhere. A one-sentence note inside it uses `body` /
  `bodyMobile` in `text2`.
- **File row:** file badge 36 (extension in the format's meaning colour on its 14 % tint; text formats read as
  documents, images as `fileImage`, no format `muted` with "?"), then the name. Desktop and compact desktop: one line
  of name (`body`, `text`, ellipsis), a second line with the folder breadcrumb (`small`, `muted`, last three folders
  joined by " › "), then three columns of `fileColumn` 128: a label (`small`, `text2`), the date (`numberSmall`,
  Mono) and the size (`number`, Mono, right aligned); row height badge + 16. Phone and medium: the name on up to two
  lines (`bodyMobile`), the breadcrumb, then "size · date" (`numberSmall`, `muted`); at least the touch target tall.
  A file that is gone or lost its access shows "! Missing" / "! Access lost" in `warn` before the breadcrumb and its
  name in `text2` (sign and word, never colour alone). Hover: `surface2`. Row actions (icon buttons, 36 / 44) sit at
  the end; pin is an `IconButton` that shows `primarySoft` when pinned. Rows are separated by hairlines; the whole row
  opens the file.
- **File list:** rows in a section card; on desktop layouts a column header (`label`, `muted`) above a hairline lines
  up with the columns. Keyboard: Up / Down move the focus from row to row, Enter / Space open, Tab still reaches every
  row action. Long lists flow and the page scrolls (difference from TEMEL 5 "page does not scroll", see below).
- **Sort control:** "Sort" (`small`, `muted`) then a segmented control: `surface2` track, radius `segment` 9,
  padding 2, three segments Name · Date · Size (`button`). The selected one is a `surface` chip with a `border2` line,
  `text` label and an arrow (down = descending, up = ascending, `iconSmall`, `text2`); the others `text2`. Choosing
  the selected segment again flips the direction; a new key starts descending (Date, Size) or ascending (Name).
  Default: Date, newest first. Segment height control - 4 (32 desktop, 40 touch inside the 44 track); full width with
  equal segments on phone. Radio semantics, the direction as state description.
- **Filter chips:** radius 999, control height; unselected `surface` with a `border` line and `text2` label, selected
  `primarySoft` fill and `primaryInk` label (the interaction blue, as for selected navigation). They wrap (flow row).
- **Secondary button:** `surface` fill, `border2` line, `text` label, icon `iconSmall` in `text2`, `surface2` on
  hover; same heights and disabled rule as the primary button. **Link button:** `primaryInk` label and chevron, no
  fill (hover `surface2`), for "All recent files".
- **Switch:** track 40 x 24 (radius 999) inside a 44 touch target; on: `primary` track with an `onPrimary` thumb at
  the end; off: `border2` track with a `surface` thumb at the start. The setting row carries the words (title `body`,
  sentence `small` in `text2`).
- **Information page:** a page over the current destination (the navigation keeps the destination selected); the top
  bar shows a back arrow and "File information"; back, Esc and Alt+Left close it; the navigator saves it, so on
  Android it returns after process death and the file is read again from its reference. Content, in this order:
  header card (badge 56 with the extension in `cardTitle`, the name in `pageTitle` wrapping in full, the breadcrumb),
  state card (icon and title in the status colour with the word, one sentence in `text2`, the fix as a primary
  button; recognised files: "Recognised · PDF" and the phase of the viewer), the actions (secondary buttons: Open in another app, Show in folder on desktop, Remove from recent; shown
  only where they work), then the details card: Name, Location (full path), Size, Modified (date and time, Mono),
  Format, Kind, Compatibility, as label (`small`, `muted`) and value rows separated by hairlines. Desktop layouts:
  two equal columns (header, state, actions | details), the label column `detailLabel` 136. Phone: one column, the
  label above its value so long names and paths keep the width.
- **States of the information page:** reading ("Reading the file…" note), recognised (`pos`, check: "Recognised;
  the viewer arrives in Phase 4 / 5 / 6", PDF 4, viewer and archive 5, office formats 6; "Not supported" for unknown
  content), missing (`neg`, alert), access lost (`warn`, lock, "Pick again" opens the picker), damaged (`warn`,
  triangle), password protected (`warn`, lock), unreadable (`neg`, alert: locked or I/O error).
- **Numbers:** sizes "820 B", "412 KB", "3,8 MB", "18,4 MB", "246 MB" (one decimal under 100, Turkish decimal comma), dates "21.11.2026"
  in Turkish and ISO "2026-11-21" otherwise (no month names to translate, never ambiguous), local time zone.

**Screens per layout**

| Screen | Phone (< 600) and medium | Desktop and compact desktop |
|---|---|---|
| Home | start card (Home badge, title, sentence, "Open file" + "Add folder" wrapping), recent files card with the latest 5 (pinned first, pin mark) and "All recent files", file-type tiles | start card in one row (badge, text, buttons at the end), latest 8 recent files with columns, tiles in one row |
| Recent Files | chips (All, the five families, Other) wrapping, sort control full width, list with pin and remove | chips and sort control on one row, list with columns Type · Opened · Size and the two actions |
| Documents … Archive | "Files: n" (and "Reading added folders…", folders not read, cut at the file limit) above the sort control, list | status and sort control on one row, list with columns Source (Recent or the folder name) · Date · Size |
| Settings | Recent files (switch, clear), Added folders (sentence, list with remove, "Add folder" in the title row), Language and theme | two columns: Recent files and Language and theme | Added folders |
| File information | one column | two columns |

No files: Recent Files and the five family screens show their empty state with the working action (family screens
add "Add folder" where folders exist); File Converter keeps its disabled action and chip. Web: no folders (Settings
says so, no "Add folder"), recent files last for the tab, no "Open in another app".

**Differences from TEMEL (approved by the owner, 2026-11-22):** long file lists (up to 100 recent files plus the pinned ones, a
folder's files) scroll with the page on desktop instead of paging (TEMEL 5 order ① columns ② paging): a file list is
natural list content and keyboard Up / Down follow it; the sort and filter controls scroll with it. Removing a recent
file or clearing the list has no undo toast yet (TEMEL 6); left as a follow-up.

### PDF viewer (P4.4a, proposed)

Code: `app/src/commonMain/kotlin/org/faioffice/app/screens/PdfViewerScreen.kt` (screen and bar),
`PdfViewerStates.kt` (state card, password prompt), `shell/Menu.kt` (menu); state in `pdf/PdfViewerModel.kt` over
the canvas of P4.3. Every value is a token; the panels (thumbnails, outline), go to page, document information,
links and the desktop page keys are P4.4b (next section).

- **Routing:** a PDF opens in the viewer from every entry point (recent files, the family lists, the picker, "Open
  with", share, the desktop command line / drag and drop / second launch); a list opens it at once, the others once
  the file is read. Other formats keep the information page. Without a PDF engine (Web until Phase 10) the viewer
  hands over to the information page, which keeps "Open in another app".
- **Whole window:** the viewer replaces the shell's top bar and navigation (bottom bar, rail, side navigation) on
  every layout; the document is the hero (section 1, section 7 "full-width page"). Back (the arrow, system back,
  Esc, Alt+Left) returns to the destination it was opened from. Predictive back scales and fades it like the shell.
- **Viewer chrome (bar):** `surface`, top bar height 52 plus the status bar inset, a hairline below, padding 4
  (phone) / 8. In order: back (icon button), the file name (`pageTitle`, `text`, one line with ellipsis; the full
  name stays the accessible text), "x / n" (`number`, Mono, `text2`, read out as "Page x of n") once the pages show,
  search (Lucide `search`), more (`ellipsis-vertical`). Buttons are the control height of the layout (44 touch, 36
  desktop). **Search is shown disabled until P4.5** (45 %, no focus, "Search (in development)" as its name) instead
  of hidden, so the bar does not change shape when it arrives (the disabled-action rule of section 6).
- **Menu:** opens under the end edge of its button: floating `surface` panel, `border2` line, radius `card` 10,
  shadow 8 (the only floating element here; elevation from the spacing step 8), vertical padding 4, as wide as its
  longest entry. Rows: control height, icon `iconSmall` in `text2`, label `button` in `text`, `surface2` on hover,
  focus ring inside the row. Focus moves to the first row; Up / Down move, Enter / Space choose, Esc or a click
  outside closes. Viewer entries: Open in another app (where the platform has it and the file is readable), File
  information (opens the information page over the viewer; back returns to the viewer with the document still open).
- **Read-only notice:** an XFA form with page fallback shows its pages with a strip under the bar: `surface`, hairline
  below, `warn` triangle (`iconSmall`) and "Read-only: the XFA form of this PDF cannot be filled in here." (`small`,
  `text2`), ✕ hides it for this file.
- **States (state card):** one bordered `surface` card (radius `card`) filling the area under the bar with the page
  padding, content centred like the empty state: the sign (badge 56, the status icon `iconLarge` in the status colour
  on its 14 % tint; while opening the PDF file badge), the title (`pageTitle`, `text`), one sentence (`body` /
  `bodyMobile`, `text2`), then the fix as the primary button and "File information" as a secondary one. The card
  scrolls inside itself when the window is short (open keyboard).

| State | Sign | Title · sentence | Actions |
|---|---|---|---|
| Opening | PDF badge | file name · "Opening the PDF…" | — |
| Password | lock, `warn` | "Password required" · "This PDF is protected…" | password prompt |
| Damaged | triangle, `warn` | "PDF is damaged" · not a PDF or broken beyond repair | Open in another app, File information |
| Unsupported (XFA only) | alert, `warn` | "XFA form not supported" · no pages to show here | Open in another app, File information |
| Unsupported (encryption) | lock, `warn` | "Encryption not supported" | Open in another app, File information |
| Missing | alert, `neg` | "File not found" (as the information page) | File information |
| Access lost | lock, `warn` | "Access lost" (as the information page) | Pick again, File information |
| Unreadable | alert, `neg` | "File could not be read" (as the information page) | File information |

- **Password prompt:** inside the password state card under its sentence, up to `dialogMax` wide: label "Password"
  (`small`, `muted`), the masked field (control height, `input` fill, radius `control`, `border2` line, `primary`
  when focused, `neg` after a wrong password), under it "! Wrong password. Try again." (`circle-alert` and words in
  `neg`, the field emptied for the next try) or "Checking the password…" (`small`, `muted`), then Cancel (secondary)
  and Open (primary, disabled while the field is empty or a password is being checked) at the end. The field takes
  the focus; Enter opens; Cancel, Esc and back return to where the file was opened. Not a modal: nothing can show
  behind it until the password is given, so the prompt sits in the card the other states use; on a phone the area
  above the keyboard keeps it in view. The password is kept nowhere (after process death the prompt asks again).
- **Process death (Android):** the navigator saves the open file and its views; the viewer saves the page, the offset
  in it, the fit mode and the zoom (`rememberSaveable` in a `SaveableStateHolder` per file, so a visit to the
  information page keeps them too) and opens the file again from its reference.

**Screens per layout:** the same structure on phone (390) and desktop (1920): bar over the full-width canvas or the
state card; only paddings and control heights change with the layout.

### PDF viewer panels and dialogs (P4.4b, proposed)

Code: `screens/PdfViewerPanels.kt` (thumbnails, outline), `screens/PdfViewerDialogs.kt` (dialog frame, go to page,
document information, link confirmation), `pdf/PdfViewerActions.kt` (link targets, page input, keys). Every value is
a token; two sizes were added to `office.tokens.json`: `pdfThumb` 96 (thumbnail column) and `dialogNarrow` 440.

- **Bar additions:** a panels button (Lucide `panel-left`, "Pages and contents") after back once the pages show,
  `primarySoft` while a panel is open; "x / n" became a quiet button (hover `surface2`, focus ring, still read out as
  "Page x of n") that opens Go to page. The more menu gains Document information (`file-text`) between Open in
  another app and File information.
- **Panel placement (decision):** on medium and wider layouts a **side panel** at the start, `sideNav` wide (232),
  `surface`, a vertical hairline against the canvas; the canvas keeps the rest and the panel stays open while
  reading. On a **phone** the panel is a **full page over the canvas** under the bar (not a bottom sheet): a grid of
  thumbnails needs the height, and half a sheet shows two rows. Choosing a page there closes it. Back, Esc and ✕ close
  the panel first (the navigator's back layers), then the viewer.
- **Panel header:** two filter chips, Pages and Contents (radio semantics, `primarySoft` when chosen), ✕ at the end;
  a hairline below.
- **Thumbnails:** a grid of `pdfThumb` columns (two in the side panel, three on a phone), gap 8, padding 12. Each is the
  page at its own aspect on `surface2` with a `border` line, the number under it (`numberSmall`, `text2`); the current
  page has a `primary` line, `primarySoft` behind it and its number in `primaryInk`; hover `surface2`, focus ring,
  read out as "Page n". The grid opens at the current page. **Memory:** a thumbnail is the page's placeholder (longer
  side 192 px, about 0.1 MB) from the canvas's one tile cache; only the thumbnails on screen are asked for, after the
  visible tiles. No second cache: the panel adds at most its visible placeholders to the 40 MB desktop budget.
- **Outline:** every level in reading order, indented 12 a level (at most four), titles up to two lines (`button` at the
  top level, `body` below, `text`), the page number at the end (`numberSmall`, `muted`), an `external-link` sign for a
  web entry; rows at the control height, hover `surface2`. A page entry jumps; a web entry asks first (link
  confirmation). **Empty:** `file-text` (`iconLarge`, `muted`), "No contents" (`cardTitle`) and "This PDF has no
  bookmarks. Browse it from the Pages tab." (`small`, `text2`), centred.
- **Dialog frame** (go to page, document information, link confirmation; TEMEL 5): a floating `surface` card,
  `border2` line, shadow 8, radius `modal` 14. On a phone a **bottom sheet** (full width, top corners rounded, above
  the keyboard and the navigation bar); elsewhere **centred**, up to `dialogNarrow` wide. Title `cardTitle` with ✕,
  content, actions at the end (secondary then primary). A click beside it, ✕, Esc and back close it. No scrim: the
  shadow and line set it apart (the kit has no scrim token); noted for the owner.
- **Go to page:** label "Page number (1–n)" (`small`, `muted`), a number field (Mono, control height, `input`, `border2`,
  `primary` focused) holding the current page; Go (primary, disabled while empty) or Enter checks it. Not a page:
  the line turns `neg` and "! Enter a number from 1 to n." (`circle-alert` and words in `neg`) appears; typing
  clears it. Opens from "x / n" and Ctrl+G.
- **Document information:** label / value rows, label `small` `muted` in the `detailLabel` column (136), value
  `body` `text` (numbers Mono): Title, Author (Unknown when the file has none), Pages, PDF version, Protection ("None"
  or "Opened with a password"). Close (secondary).
- **Link confirmation:** a tap on a link: an internal one jumps to its page at once; a web or mail address (`http`,
  `https`, `mailto` only; `file:`, `javascript:` and app schemes are not opened) asks first: "Open this link?", "This
  link leads outside FAI Office. The address opens in your browser or mail app." (`text2`), the whole address in Mono
  on `surface2` (wraps), Cancel and Open link (primary, `external-link`). The platform's browser opens it; the app
  makes no network call.
- **Last page:** the library notes the page in view (after a quiet spell and when the viewer leaves); opening the file
  again starts there. Not kept while "Remember recent files" is off.
- **Desktop keys:** Page Down / Page Up scroll a screen (less one gap), Home / End (and Ctrl+Home / End) go to the
  first / last page, Ctrl+G opens Go to page, the canvas keeps Ctrl + plus / minus / 0 / 1 / 2. **Ctrl+F does nothing
  until search arrives in P4.5** (decision: the disabled search button cannot take the focus, so the key is taken and
  left quiet rather than opening something else). Keys are off while a dialog is open.

### PDF search and selection (P4.5, proposed)

Code: `screens/PdfViewerSearch.kt` (search bar, selection bar, no-text notice), `pdf/PdfSearchState.kt` and
`pdf/PdfSelection.kt` (state), `pdf/PdfTextLayer.kt` (highlight and gestures on the canvas); the matching and
selection rules are plain Kotlin in `engines/pdf` (`PdfTextSearch.kt`, `PdfTextSelection.kt`). Every value is a
token; added to `office.tokens.json`: `pdfSelectionHandle` 20 and the opacities `pdfSelection` 0.28, `pdfMatch` 0.3,
`pdfMatchCurrent` 0.55. Supersedes the "disabled until P4.5" notes on the search button and Ctrl+F above.

- **Search button:** enabled once the pages show, `primarySoft` while the bar is open ("Search"); it and Ctrl+F open
  the bar, the button closes it again. Back, Esc and ✕ close it (a back layer); the canvas takes the focus back.
- **Search bar placement (decision):** on medium and wider layouts a **floating card at the top end of the canvas**
  (as a browser's find bar): `surface`, `border2` line, shadow 8, radius `card`, padding 12 from the canvas edges, up
  to `dialogNarrow` wide; row 1 field, count, previous, next, ✕; row 2 the accents chip. On a **phone** a **strip
  docked under the viewer bar** (`surface`, hairline below): the field and ✕, then the chip, the count and previous /
  next. The pages stay visible under both; nothing dims.
- **Field:** search sign (`iconSmall`, `muted`), the query (`body`, `text`, hint "Search in this PDF" in `muted`),
  control height, `input` fill, radius `control`, `border2` line, `primary` while focused. It takes the focus when the
  bar opens. Typing searches again after a pause of `stateMs` (220 ms); Enter goes to the next match, Shift+Enter to
  the previous one.
- **Count:** "x / n" (`number`, Mono, `text2`, read out "Match x of n", polite live region); "n+" when the search
  stopped at its limit (5 000 matches); "Searching…" (`small`, `text2`) until the first match; "No matches" once every
  page is searched; nothing while the field is empty. The count grows while pages stream in.
- **Previous / next:** icon buttons (`arrow-up`, `arrow-down`), disabled (45 %) without matches; they wrap round.
- **Ignore accents:** a chip with check box semantics, radius 999, `primarySoft` and `primaryInk` with a
  `circle-check` sign when on, `border` outline and `text2` when off. Case is always folded the Turkish way (İ = i,
  I = ı); with the chip on, letters also lose their marks (ş = s, ğ = g, é = e), ı = i (so INFO finds info), and
  Arabic short vowels and the hamza forms of alef are ignored.
- **Search order:** from the page in view to the end, then from the first page; the first match found is the current
  one and scrolls into view (the upper third of the canvas when it was out of view). Pages are searched one by one on
  the engine thread; a new query, closing the bar or leaving the viewer cancels the rest.
- **Match highlight (decision):** every match on the canvas in `warn` at `pdfMatch` (a highlighter's amber over the
  white page), the current one at `pdfMatchCurrent` with a `warn` line (`border`). Amber, not blue: blue is the
  selection, and a match must stay distinct from it when both show. Noted for the owner, as `warn` is a status colour.
- **Selection:** `primary` at `pdfSelection` over the selected characters, one rectangle per line. **Desktop:** a
  mouse drag selects (past the edge of the canvas it scrolls along), a double click selects a word, Shift+click
  extends the selection; a click without a drag clears it and still follows a link. The mouse no longer zooms on
  double click (Ctrl + wheel and the keys still do). **Touch:** a long press selects the word and a drag before
  lifting extends it; then two handles (`primary` circles of `pdfSelectionHandle` with a stem, a 44 touch reach)
  drag either end. Scroll, pinch, tap (links) and the double tap zoom are unchanged. A selection may run across
  pages; Ctrl+A selects all on the page in view, Ctrl+C copies, back / Esc clears it.
- **Selection bar:** while text is selected, a floating card at the bottom centre of the canvas, above the navigation
  bar: `surface`, `border2`, shadow 8, radius `card`, padding 4: Copy (primary), Select page (secondary), ✕ "Clear
  selection". Copy puts the text on the clipboard, lines joined with line breaks and pages with one more.
- **No text on this page:** a scan without a text layer: a floating pill at the bottom centre of the canvas (above
  the selection bar when both show): `surface`, `border2`, shadow 8, `info` sign and "No text on this page" (`small`,
  `text2`), read out politely. It shows for the page in view when a selection gesture lands on it or the open search
  found it without text.
- **Memory:** the search keeps only its matches (their rectangles), never a page's text; the selection keeps the texts
  of at most four pages. Nothing is added to the tile cache's budget.

### Page grid, merge and split (P4.9, proposed)

Code: `screens/PdfPageGridScreen.kt` (grid, bar, strip), `screens/PdfPageGridDialogs.kt` (merge order, split,
discard), `pdf/PdfPageEdits.kt` (page list, undo, keys, split input), `pdf/PdfPageGridModel.kt` (writing new files,
inserting files); engine `PdfEditor.compose` (engines/pdf). One token added: `pdfGridThumb` 144 (grid column).

- **Entry:** the viewer's more menu, "Edit pages" (Lucide `layout-grid`), last entry, once the pages show. The grid
  opens **over the viewer** on every layout (whole window, like the viewer itself); the canvas stays below with its
  tile cache. Back, Esc and the arrow close it; with unsaved changes a "Discard the page changes?" dialog asks first
  (Cancel, Discard; "The original file stays as it is").
- **Never in place:** every result is a **new file** written by safe save to a place the user picks (desktop: the
  system save dialog; Android: SAF create document, one per file). The open file never changes; saving over it waits
  for the save flow of P4.6.
- **Bar** (as the viewer bar: `surface`, 52 + status inset, hairline): back, "Edit pages" (`pageTitle`) and "n pages"
  / "k of n selected" (`number`, `text2`), then undo (`undo-2`), rotate left (`rotate-ccw`), rotate right
  (`rotate-cw`; on a phone both turns are in the menu), delete (`trash-2`), more (`ellipsis-vertical`: Select all /
  Clear selection, Insert pages from PDFs… `file-plus`, Extract selected pages… `file-down`, Split into new PDFs…
  `scissors`). Buttons with nothing to act on are disabled (45 %), never hidden; delete is disabled when every page is
  selected (a PDF keeps one page).
- **Strip** under the bar (`surface`, hairline): the hint (`small`, `text2`: touch "Tap pages to select them. Touch
  and hold a page, then drag it to move it.", desktop the keys), or the last result with its sign (`circle-check` in
  `pos` "Saved: name", `circle-alert` in `neg` for a failed write or files that did not open, `warn` where the
  platform cannot save); **the one primary action "Save as new PDF…"** (`save`) at its end.
- **Grid:** adaptive columns of `pdfGridThumb` (two on a 390 phone, twelve at 1920), gap 8, page padding. A cell is the
  page at its turned aspect on `surface2` with a `border` line, its grid position under it (`numberSmall`, `text2`)
  and, for a page of an inserted file, that file's name (`small`, `muted`, one line). **Selected:** `primarySoft`
  behind, a `primary` line of two hairlines, a round `primary` badge with a check (`onPrimary`) at the top end, the
  number in `primaryInk`. Read out as "Page p: page s of file", with selected state. Thumbnails are the viewer's
  placeholders (192 px) from its **one tile cache**, inserted files included (sources of the cache key); only the
  visible cells are asked for, nothing new is cached.
- **Select and move:** a tap / click toggles a page. **Drag** lifts a page (touch: after a long press, so the grid
  still scrolls) with the floating shadow; the others make room (item animation, state motion). A drag is one undo
  step. **Desktop keys** (the grid is one focus stop): arrows / Home / End move the keyboard position (`primary`
  ring, keyboard use only), Space selects, Ctrl + arrows move the selected pages as a block, Delete / Backspace
  delete, Ctrl+Z undoes, Ctrl+A selects all, Ctrl+R / Ctrl+Shift+R turn right / left.
- **Undo:** every operation (turn, delete, move, insert) is one step, up to 100; "Save as new PDF" ends the history
  (undo until saved). Extract and split do not end it: they write other files.
- **Merge order** (dialog frame of P4.4b): picked files open first (several at once); those that do not open are
  named in the strip and left out. The dialog says where they go ("after page n" — after the last selected page — or
  "at the end"), then one `surface2` row per file: place (`numberSmall`, `muted`), name (`body`, up to two lines),
  "n pages" (`numberSmall`, `text2`), Move up / Move down (`arrow-up` / `arrow-down`, disabled at the ends). Cancel
  closes the files again; Insert (primary, `file-plus`) adds their pages, selected.
- **Split:** two chips, Page ranges ("1-3, 4-8, 9", 1-based, inclusive) and Every n pages; the field as in Go to page
  (Mono, `input`, `primary` focused, `neg` invalid with "! Enter …"), then "Makes k new files; this document stays as
  it is." (`small`, `text2`); Cancel and Split (primary, `scissors`, disabled while the input is not valid). Desktop:
  one save dialog for the first name, the others beside it as `name-1.pdf`, `name-2.pdf` … (never over an existing
  file); Android: a create-document dialog per file (backing out deletes the empty ones already made).
- **Names:** "Save as new PDF" proposes "file (edited).pdf", extract "file (pages).pdf", split "file-1.pdf" ….

### PDF annotations and saving (P4.6, proposed)

Code: `screens/PdfAnnotationPanel.kt` (tool strip, gestures and drawing over the canvas, selected-annotation card,
annotation panel, text dialog, save strip, unsaved-changes dialog), `pdf/PdfAnnotations.kt` (mode, tools, selection,
engine calls), `pdf/PdfDocumentSave.kt` (unsaved state, Save, Save as copy, the closing question); engine
`PdfAnnotating` and `PdfSavable` (engines/pdf). Tokens added: the annotation palette `annotYellow` `#FFD43B`,
`annotGreen` `#51CF66`, `annotBlue` `#339AF0`, `annotRed` `#F03E3E`, `annotViolet` `#845EF7`, `annotBlack` `#212529`
(the same in both themes: they are written into the document, not UI colours; never text); `annotToolCell` 48 (the
phone tool strip's largest cell).

- **Entry:** an "Annotate" button in the viewer bar (Lucide `pen-line`, after "x / n", `primarySoft` while on) turns
  annotation mode on and off (on a **phone** the file name keeps its room: "Annotate" is an entry of the more menu
  instead); Back / Esc first unselects, then leaves the mode. The more menu gains **Save** (`save`,
  while there are unsaved changes; Ctrl+S) and **Save as copy…** (`file-output`). A `warn` dot after the file name
  (read out "Unsaved changes") shows that the document has changes not saved yet.
- **Tool strip** under the viewer bar while annotating (`surface`, hairline below, padding as the bar): the tools as
  icon buttons at the control height, the chosen one `primarySoft` — Select (`mouse-pointer-2`), Highlight
  (`highlighter`), Underline, Strikeout, Pen (`pen-line`), Sticky note (`sticky-note`), Text box (`type`) — a vertical
  hairline, the six palette colours (a circle of `icon` + 6 with a `border2` line; the chosen one a `primary` ring of
  2; radio semantics, read out by colour name), with the pen also three widths (thin 1 pt, medium 2.5 pt, thick 5 pt,
  a line of 1 / 2 / 4 dp), then the panel button (`message-square-text`) and **Save** (primary, `save`, disabled
  without unsaved changes) at the end; the tools row scrolls sideways only if a narrow window runs short. On a
  **phone** nothing is off screen and nothing scrolls: row 1 the seven tools, row 2 the six colours, the panel button
  and Save as an icon (a `control` square of `primary`, `onPrimary` icon, read out "Save"), each row spread evenly
  (space-evenly); row 3, only while the pen is chosen, its three widths from the start (may scroll). A cell is the
  width over eight (the fuller row), at most `annotToolCell` 48 and never under `touchMin`, and is the touch target
  (48 at 390 wide); the icon, circle and Save square inside keep their own size. Under them one line (`small`,
  `text2`): the tool's hint, or the last result with its sign (`circle-check` `pos` "Saved.", `circle-alert` `neg` for a failure,
  `triangle-alert` `warn` for a locked file or no in-place save, with "Save a copy instead").
- **Gestures:** Highlight / Underline / Strikeout mark the text selection of P4.5 (made as before: mouse drag, long
  press and drag) the moment it is finished, then clear it; a selection made before choosing the tool is marked when
  the tool is chosen and a new one is made. Pen: one pointer draws (the stroke follows in its colour and width), lifting
  it adds one ink annotation; a second finger cancels the stroke and the page pinches as usual. Sticky note and Text
  box: a tap / click asks for the text (dialog) and places it there. Select: a tap selects the topmost annotation under
  it (4 pt slop), a drag that starts on the selected one moves it; any other gesture scrolls, zooms and selects text
  as before. Links are not followed while annotating.
- **Selected annotation:** a `primary` line around its box over `primarySoft`, following a drag; a floating card at
  the top centre of the canvas (`surface`, `border2`, shadow 8, radius `card`): the palette (when it can be recoloured:
  not for annotations of unknown kinds), Edit text (`type`, notes and text boxes), Delete (`trash-2`), ✕. Delete /
  Backspace deletes it.
- **Annotation panel** ("Annotations"): beside the canvas at its **end** on medium and wider layouts (`sideNav` wide,
  `surface`, a vertical hairline), a full page over the canvas on a phone; header `cardTitle` with ✕. Page by page:
  "Page n" (`numberSmall`, `muted`), rows at the control height with the kind's icon in the annotation's colour on a
  `surface2` circle, the kind (`button`; unknown ones "Other (Subtype)") and its text (`small`, `text2`, two lines),
  Delete at the end; hover `surface2`, the selected one `primarySoft`. A row scrolls to the annotation and selects it
  (a phone closes the panel). Empty: "No annotations" with one sentence. Form fields, links and popups are not
  annotations here (form filling is P4.7).
- **Text dialog** (dialog frame of P4.4b): title = the tool, label "Text" (`small`, `muted`), a three-line field
  (`input`, radius `control`, `primary` line), Cancel and Done (primary, disabled while empty).
- **Saving (decision):** Save writes the open file through safe save (P3.3): an incremental update appended to the
  original bytes where the engine writes one (what other applications wrote, unknown annotations included, stays byte
  for byte, a signature keeps covering what it signed), the whole file otherwise; the saved file is then opened again
  in place (page and zoom kept). Save as copy writes the same bytes to a new place the platform dialog picks ("name
  (copy).pdf"); the open file and its unsaved state stay. A failed save leaves the file as it was (safe save) and says
  so. One save flow for every change: annotations and filled form fields (P4.7) both mark the document changed and
  are written by the same Save / Save as copy / closing question.
- **Closing with unsaved changes:** back (arrow, system back, Esc) asks "Save the changes?" — "“name” has changes
  that are not saved yet." — with Don’t save, Cancel and Save (primary); Save leaves once the file is saved. Panels,
  dialogs and the mode close first.
- **Memory:** annotation mode keeps the annotation records (boxes, points, short texts) of the pages it has read; no
  images. Changed pages leave the one tile cache and are drawn again.

### PDF form filling (P4.7, proposed)

Code: `screens/PdfFormFields.kt` (overlay, editors, notices, required dialog), `pdf/PdfFormState.kt` (state),
`pdf/PdfFormSave.kt` (the form's step before the save flow of P4.6); engine `PdfFormFilling` (engines/pdf
`PdfForms.kt`) over PDFium's form layer, which writes each field's appearance anew after a change, so the page itself
shows the value. One token added: the opacity `pdfFormField` 0.12.

- **When:** an AcroForm the engine fills; an XFA form with page fallback keeps the read-only notice of P4.4a, an
  XFA-only form the unsupported state. No mode switch: the form is filled in view mode (a field is the explicit
  action, section 7).
- **Fields on the page:** every fillable field of the visible pages is tinted `primary` at `pdfFormField`; read-only
  fields are not. The field in edit has a `primary` line (two hairlines); while the required warning is up, empty
  required fields have a `neg` line. Fields are read out as "Form field name" ("…, required").
- **Tap / click:** a check box toggles and a radio button is chosen at once (the others of its group clear); a text
  field opens its editor; a combo or list box opens its options. A tap beside the fields ends the edit, then links
  work as before. Tab / Shift+Tab move through the fillable fields in tab order (pages in order, each page's
  annotation order; read-only ones passed over, wrapping round); Space / Enter change a button reached with Tab; Esc
  and back leave the field (Esc drops the text typed).
- **Text editor:** over the field, at least `sideNav` wide and the control height (three for a multi-line field),
  kept inside the canvas: `input` fill, `primary` line, radius `control`, `body` text. The maximum length and one line
  hold while typing (a password field masks). The text is written when the edit ends: another field, Tab, Enter on
  one line, a tap elsewhere.
- **Options:** a floating `surface` card under the field (above it when the canvas has no room), `border2` line,
  shadow 8, radius `card`, at least `sideNav` wide and at most `dialogNarrow`, up to six rows at the control height
  (then it scrolls): a `check` sign in `primary` before the chosen ones, label `button` `text`, hover `surface2`. A
  combo box closes on a choice; a list box stays open and takes several when it allows them.
- **Scripts:** a form with JavaScript (field or document actions) shows once, under the bar like the read-only
  notice: `info` sign and "This form contains scripts. FAI Office does not run them, so the form does no calculations
  or checks of its own." (`small`, `text2`), ✕ hides it for this file. Scripts never run (no JavaScript engine).
- **More menu:** Reset form (`undo-2`: every field back as opened or last saved), for a fillable form.
- **Saving:** the save flow of P4.6 (one path): a filled field marks the document changed (the `warn` dot), and
  Save, Save as copy… and the closing question write the filled fields with any annotations. Before each the field in
  edit is written.
- **Required fields:** a save with required fields empty asks first (dialog frame of P4.4b): "Required fields are
  empty", the sentence (`text2`), the names on `surface2` with a `circle-alert` in `neg`, Cancel and Save anyway
  (primary, `save`: the save asked for goes on). The fields stay outlined in `neg` until they are filled.
- **Screenshots** (`PdfFormShotTest`): `<theme>_<size>_pdf_form_<scene>_<lang>.png`, both themes, `en` and `tr`,
  390x844 and 1920x950: `text` (filled form, notes in edit), `choice` (combo box open), `scripts`, `required` — 32
  shots.

## 7. Document view vs edit mode (touch)

- Documents open in **view mode** (spec 10): full-width page, top bar with title, a small toolbar (search, zoom,
  share, more) and one primary action **Edit**. No editing chrome is visible.
- **Edit mode** starts only from that explicit action. The top bar shows Done (primary) and undo / redo; a contextual
  toolbar (height 48) sits **above the on-screen keyboard** and changes with the selection (text, table cell, image,
  slide). No desktop ribbon on a phone.
- The layout stays usable with the keyboard open: the toolbar moves with the keyboard inset, the caret line stays
  visible, the bottom bar hides in edit mode.
- Desktop: the same document opens in view mode too; Edit switches the toolbar to the full editing set; keyboard
  shortcuts work in both.
- Features missing on a layout (phone vs tablet vs desktop) are recorded in the compatibility matrix, not hidden.

## 8. Tokens: source and generation

- `design/tokens/fai.tokens.json`: verbatim copy of the kit (CI has no access to `claude-ortak`); provenance in
  `design/tokens/README.md`.
- `design/tokens/office.tokens.json`: FAI Office additions, renames, drops and the light-theme overrides above.
- `python3 tools/tokens/gen_compose.py` merges both into
  `app/src/commonMain/kotlin/org/faioffice/app/theme/FaiTokens.kt` (generated, committed, do not edit) and prints the
  contrast summary. `--check` fails with the difference when the file is out of date; `ci/lint.sh` runs it.
- The generated file is the only source of colour, type, spacing and radius in `app/`: no `Color(0x…)`, sp or dp
  literal elsewhere. Gate: `ci/lint.sh` step `hardcode` scans `app/src/commonMain` outside `theme/` for
  `Color(0x…)` / `Color(<number>…)`, named colours (`Color.Red` …) and bare `<number>.dp` / `.sp` / `Dp(<number>)`.
  Allowed: `Color.Transparent`, `Color.Unspecified`, comments, and a line ending in `// hardcode-ok: <reason>`
  (reviewed exception; today only the Lucide placeholder stroke). A new size goes to
  `design/tokens/office.tokens.json` and is generated. The step first checks itself against planted violations.

## 9. Screenshots

`kmp_test app` renders a token preview (palette, file types, type scale, controls, surfaces, recent files with
real-length TR / EN names) to `app/build/bakis/<theme>_<size>_tokens.png`, themes `acik` / `koyu`, sizes 390x844
and 1920x950 (desktop JVM, `ImageComposeScene`). P2.7 extends this into the screen package.

Shell shots (`ShellShotTest`): every destination screen as `app/build/bakis/<theme>_<size>_<screen>.png` at 390x844
and 1920x950 (screens `home`, `recent_files`, `documents`, `presentations`, `spreadsheets`, `pdf`, `file_converter`,
`archive`, `settings`: 36 shots), plus `<theme>_<size>_shell.png` with Home at 700x900 and 1100x800; light shots in
Turkish, dark shots in English. `ShellScreensTest` opens each destination and checks its title and its action
(enabled since P3.8, File Converter's disabled).

File screen shots (`FileShotTest`, P3.8): `<theme>_<size>_<screen>_<lang>.png` in both themes, `en` and `tr`, at
390x844 and 1920x950, with a sample library of real-length Turkish and English names (pinned, missing and
access-lost entries, two added folders): `home_files`, `recent_files_list`, `documents_list`, `spreadsheets_list`,
`presentations_list`, `pdf_list`, `archive_list`, `settings_files`, the empty `recent_files_empty`,
`documents_empty`, `settings_empty`, and the information page `file_info`, `file_info_missing`,
`file_info_permission`, `file_info_damaged`, `file_info_protected` (128 shots). `FileListKeyboardTest` walks the
Recent Files list with Tab, Up / Down and Enter.

PDF viewer shots (`PdfViewerShotTest`, P4.4a): `<theme>_<size>_pdf_<state>_<lang>.png` in both themes, `en` and
`tr`, at 390x844 and 1920x950 over the sample library's long Turkish PDF name, engine scripted with the corpus's
typed errors: `viewer` (148 pages), `viewer_read_only`, `loading`, `password`, `password_wrong`, `damaged`,
`unsupported`, `missing`, `permission`; P4.4b adds `thumbnails`, `outline`, `outline_empty`, `goto`,
`goto_invalid`, `doc_info`, `link` over a 148-page manual with a real-length Turkish outline (128 shots); P4.5 adds
`search` (matches), `search_none`, `selection` (highlight and selection bar) and `no_text` (a scan) over pages
whose grey lines carry a Turkish manual's sentences (160 shots);
`ci/ux-cekim.sh` runs them.

Page grid shots (`PdfPageGridShotTest`, P4.9): `<theme>_<size>_pdf_grid_<scene>_<lang>.png`, both themes, `en` and
`tr`, 390x844 and 1920x950, over the same 148-page manual: `pages` (three pages selected, one lifted by a drag),
`merge` (three files with real-length Turkish names in the merge order dialog), `split` (ranges typed) — 24 shots.

Annotation shots (`PdfAnnotationShotTest`, P4.6): `<theme>_<size>_pdf_annot_<scene>_<lang>.png`, both themes, `en`
and `tr`, 390x844 and 1920x950, over the 148-page manual with a highlight, an underline, an ink drawing, a sticky
note, a text box and an unknown annotation on its first page: `toolbar` (highlight chosen), `ink` (a stroke being
drawn), `note` (the text of a new note), `panel` (the annotation list, one selected), `unsaved` (the closing
question) — 40 shots.
