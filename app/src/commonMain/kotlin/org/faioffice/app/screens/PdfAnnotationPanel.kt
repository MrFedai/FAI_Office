/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// One small composable per part of the annotation UI (strip, canvas layer, card, panel, dialogs), kept together.
@file:Suppress("TooManyFunctions")

package org.faioffice.app.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.faioffice.app.pdf.AnnotationRef
import org.faioffice.app.pdf.AnnotationTextRequest
import org.faioffice.app.pdf.AnnotationTool
import org.faioffice.app.pdf.PdfAnnotationState
import org.faioffice.app.pdf.PdfDocumentSave
import org.faioffice.app.pdf.PdfPagePoint
import org.faioffice.app.pdf.PdfSelectionState
import org.faioffice.app.pdf.PdfViewStatus
import org.faioffice.app.pdf.PdfViewerModel
import org.faioffice.app.pdf.PdfViewerState
import org.faioffice.app.pdf.PenWidth
import org.faioffice.app.pdf.SaveNotice
import org.faioffice.app.pdf.pdfStem
import org.faioffice.app.pdf.reveal
import org.faioffice.app.pdf.toViewport
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.action_cancel
import org.faioffice.app.resources.action_close
import org.faioffice.app.resources.annot_color_black
import org.faioffice.app.resources.annot_color_blue
import org.faioffice.app.resources.annot_color_green
import org.faioffice.app.resources.annot_color_red
import org.faioffice.app.resources.annot_color_violet
import org.faioffice.app.resources.annot_color_yellow
import org.faioffice.app.resources.annot_delete
import org.faioffice.app.resources.annot_done
import org.faioffice.app.resources.annot_edit_text
import org.faioffice.app.resources.annot_failed
import org.faioffice.app.resources.annot_hint_markup
import org.faioffice.app.resources.annot_hint_pen
import org.faioffice.app.resources.annot_hint_place
import org.faioffice.app.resources.annot_hint_select
import org.faioffice.app.resources.annot_kind_other
import org.faioffice.app.resources.annot_list
import org.faioffice.app.resources.annot_list_empty_body
import org.faioffice.app.resources.annot_list_empty_title
import org.faioffice.app.resources.annot_list_loading
import org.faioffice.app.resources.annot_mode
import org.faioffice.app.resources.annot_page
import org.faioffice.app.resources.annot_text_label
import org.faioffice.app.resources.annot_tool_highlight
import org.faioffice.app.resources.annot_tool_note
import org.faioffice.app.resources.annot_tool_pen
import org.faioffice.app.resources.annot_tool_select
import org.faioffice.app.resources.annot_tool_strikeout
import org.faioffice.app.resources.annot_tool_text
import org.faioffice.app.resources.annot_tool_underline
import org.faioffice.app.resources.annot_tools
import org.faioffice.app.resources.annot_width_medium
import org.faioffice.app.resources.annot_width_thick
import org.faioffice.app.resources.annot_width_thin
import org.faioffice.app.resources.save_action
import org.faioffice.app.resources.save_copy
import org.faioffice.app.resources.save_copy_name
import org.faioffice.app.resources.save_copy_saved
import org.faioffice.app.resources.save_failed
import org.faioffice.app.resources.save_locked
import org.faioffice.app.resources.save_not_here
import org.faioffice.app.resources.save_saved
import org.faioffice.app.resources.save_saving
import org.faioffice.app.resources.save_unsaved
import org.faioffice.app.resources.unsaved_body
import org.faioffice.app.resources.unsaved_discard
import org.faioffice.app.resources.unsaved_title
import org.faioffice.app.shell.FaiIcon
import org.faioffice.app.shell.FaiIcons
import org.faioffice.app.shell.Hairline
import org.faioffice.app.shell.IconButton
import org.faioffice.app.shell.MenuItem
import org.faioffice.app.shell.PrimaryButton
import org.faioffice.app.shell.SecondaryButton
import org.faioffice.app.shell.ShellLayout
import org.faioffice.app.shell.ShellNavigator
import org.faioffice.app.shell.VerticalHairline
import org.faioffice.app.shell.activateOnKeys
import org.faioffice.app.shell.focusRing
import org.faioffice.app.shell.rememberInteraction
import org.faioffice.app.theme.FaiAlpha
import org.faioffice.app.theme.FaiColors
import org.faioffice.app.theme.FaiRadius
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.faioffice.engines.pdf.PdfAnnotation
import org.faioffice.engines.pdf.PdfAnnotationKind
import org.faioffice.engines.pdf.PdfPoint
import org.faioffice.engines.pdf.PdfRect
import org.faioffice.engines.pdf.annotating
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/*
 * Annotations of the PDF viewer (PHASE4_PLAN P4.6, DESIGN.md section 6 "PDF annotations"): the tool strip under the
 * viewer bar, the gestures and drawing over the canvas, the card of the selected annotation, the annotation panel,
 * the text dialog, the save strip and the unsaved-changes question. State lives in pdf/PdfAnnotations.kt and
 * pdf/PdfDocumentSave.kt.
 */

/** What a viewer opens with in annotation mode (screenshots, tests). */
data class AnnotationStart(
    val tool: AnnotationTool = AnnotationTool.Select,
    val selectIndex: Int? = null,
    val list: Boolean = false,
    val stroke: List<PdfPoint>? = null,
    val text: AnnotationTextRequest? = null,
    val unsaved: Boolean = false,
)

/** The annotation palette (tokens), in toolbar order, with each colour's name. */
internal fun annotationPalette(colors: FaiColors): List<Pair<Color, StringResource>> =
    listOf(
        colors.annotYellow to Res.string.annot_color_yellow,
        colors.annotGreen to Res.string.annot_color_green,
        colors.annotBlue to Res.string.annot_color_blue,
        colors.annotRed to Res.string.annot_color_red,
        colors.annotViolet to Res.string.annot_color_violet,
        colors.annotBlack to Res.string.annot_color_black,
    )

private val AnnotationTool.icon
    get() =
        when (this) {
            AnnotationTool.Select -> FaiIcons.mousePointer
            AnnotationTool.Highlight -> FaiIcons.highlighter
            AnnotationTool.Underline -> FaiIcons.underline
            AnnotationTool.StrikeOut -> FaiIcons.strikethrough
            AnnotationTool.Pen -> FaiIcons.penLine
            AnnotationTool.Note -> FaiIcons.stickyNote
            AnnotationTool.Text -> FaiIcons.type
        }

private val AnnotationTool.label: StringResource
    get() =
        when (this) {
            AnnotationTool.Select -> Res.string.annot_tool_select
            AnnotationTool.Highlight -> Res.string.annot_tool_highlight
            AnnotationTool.Underline -> Res.string.annot_tool_underline
            AnnotationTool.StrikeOut -> Res.string.annot_tool_strikeout
            AnnotationTool.Pen -> Res.string.annot_tool_pen
            AnnotationTool.Note -> Res.string.annot_tool_note
            AnnotationTool.Text -> Res.string.annot_tool_text
        }

private fun toolOf(kind: PdfAnnotationKind): AnnotationTool? = AnnotationTool.entries.firstOrNull { it.kind == kind }

private val PenWidth.label: StringResource
    get() =
        when (this) {
            PenWidth.Thin -> Res.string.annot_width_thin
            PenWidth.Medium -> Res.string.annot_width_medium
            PenWidth.Thick -> Res.string.annot_width_thick
        }

/** The annotation state of [ready]'s document while its pages show; null where the engine cannot annotate. */
@Composable
internal fun rememberViewerAnnotations(
    ready: PdfViewStatus.Ready?,
    canvas: PdfViewerState?,
    save: PdfDocumentSave,
    start: AnnotationStart?,
): PdfAnnotationState? {
    val engine = ready?.document?.annotating()
    if (engine == null || canvas == null) return null
    val yellow = FaiTheme.colors.annotYellow.toArgb()
    val state =
        remember(engine, canvas) {
            PdfAnnotationState(engine, canvas.pageCount, yellow) { page ->
                canvas.invalidatePage(page)
                save.markChanged()
            }
        }
    LaunchedEffect(state, start) {
        if (start == null) return@LaunchedEffect
        state.active = true
        state.tool = start.tool
        state.listOpen = start.list
        state.load(0)
        start.selectIndex?.let { state.select(AnnotationRef(0, it)) }
        start.stroke?.let { points ->
            state.startStroke(PdfPagePoint(0, points.first().x, points.first().y))
            points.drop(1).forEach(state::extendStroke)
        }
        state.textRequest = start.text
        if (start.unsaved) {
            save.markChanged()
            save.asking = true
        }
    }
    // While annotating, the pages in view have their lists (hit tests, the selected one's outline).
    LaunchedEffect(state, canvas) {
        snapshotFlow { if (state.active) canvas.visiblePages() else IntRange.EMPTY }
            .collect { pages -> pages.forEach { state.load(it) } }
    }
    return state
}

/** The save flow of the viewer's file; "Save" opens the saved file again through [model]. */
@Composable
internal fun rememberDocumentSave(
    view: ViewerScope,
    model: PdfViewerModel?,
): PdfDocumentSave =
    remember(view.ref, model) { PdfDocumentSave(view.ref, view.files.actions.pdfPages) { model?.reload() } }

// ---- Gestures -----------------------------------------------------------------------------------------------------

/**
 * The canvas gestures of annotation mode, before the canvas's own (initial pass): the pen draws with one pointer, a
 * drag that starts on the selected annotation moves it; with a markup tool a finished text selection is marked. Any
 * other gesture (scroll, pinch, the text selection itself) goes on to the canvas; taps arrive through
 * [annotationTap].
 */
internal fun Modifier.annotationGestures(
    canvas: PdfViewerState,
    state: PdfAnnotationState,
    selection: PdfSelectionState?,
    scope: CoroutineScope,
): Modifier =
    pointerInput(canvas, state, selection) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!state.active) return@awaitEachGesture
            when {
                state.tool == AnnotationTool.Pen -> {
                    val at = canvas.pagePointAt(down.position) ?: return@awaitEachGesture
                    down.consume()
                    state.startStroke(at)
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.size > 1) {
                            state.cancelStroke()
                            break
                        }
                        val change = event.changes.first()
                        change.consume()
                        if (!change.pressed) {
                            scope.launch { state.endStroke() }
                            break
                        }
                        state.extendStroke(canvas.pointOn(at.page, change.position))
                    }
                }

                state.tool == AnnotationTool.Select -> {
                    val at = canvas.pagePointAt(down.position) ?: return@awaitEachGesture
                    val ref = state.selected ?: return@awaitEachGesture
                    if (state.hit(at, HIT_SLOP_PT) != ref) return@awaitEachGesture
                    var moved = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (moved) change.consume()
                            scope.launch { state.endDrag() }
                            break
                        }
                        val delta = change.position - change.previousPosition
                        if (!moved && (change.position - down.position).getDistance() < slop) continue
                        moved = true
                        change.consume()
                        state.dragBy(delta.x / canvas.scale.toDouble(), delta.y / canvas.scale.toDouble())
                    }
                }

                state.tool.marksText && selection != null -> {
                    // The selection gesture runs as usual; once every pointer is up its text is marked.
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                    } while (event.changes.any { it.pressed })
                    scope.launch {
                        yield()
                        state.markSelection(selection)
                    }
                }
            }
        }
    }

private fun PdfViewerState.visiblePages(): IntRange = layout.pagesBetween(scrollY, scrollY + viewportHeight, scale)

/** Point [position] (viewport pixels) in page points of [page], not clamped (a pen stroke may leave the page). */
private fun PdfViewerState.pointOn(
    page: Int,
    position: Offset,
): PdfPoint {
    val left = layout.pageLeft(page, scale, viewportWidth) - scrollX
    val top = layout.pageTop(page, scale) - scrollY
    return PdfPoint(((position.x - left) / scale).toDouble(), ((position.y - top) / scale).toDouble())
}

/**
 * A tap on the canvas in annotation mode: a note or text tool asks for the text there, the select tool selects the
 * annotation under it (or none). True when annotation mode took the tap (links are not followed then).
 */
internal fun annotationTap(
    state: PdfAnnotationState?,
    canvas: PdfViewerState,
    point: Offset,
): Boolean {
    if (state == null || !state.active) return false
    val at = canvas.pagePointAt(point) ?: return true
    when {
        state.tool.placesText -> state.place(at)
        state.tool == AnnotationTool.Select -> state.select(state.hit(at, HIT_SLOP_PT))
        else -> Unit
    }
    return true
}

/** Ctrl+S saves; Delete or Backspace deletes the selected annotation. True when the key was taken. */
internal fun annotationKey(
    event: KeyEvent,
    state: PdfAnnotationState?,
    save: () -> Unit,
    scope: CoroutineScope,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val ctrl = event.isCtrlPressed || event.isMetaPressed
    return when {
        ctrl && event.key == Key.S -> {
            save()
            true
        }

        !ctrl && (event.key == Key.Delete || event.key == Key.Backspace) && state?.selected != null -> {
            scope.launch { state.delete() }
            true
        }

        else -> {
            false
        }
    }
}

/** Points around a small annotation that still hit it (a note's icon, a thin ink line). */
private const val HIT_SLOP_PT = 4.0

// ---- Drawing over the canvas --------------------------------------------------------------------------------------

/**
 * What annotation mode draws over the pages (no input of its own): the pen stroke being drawn in its colour and
 * width, and the selected annotation's box (`primary` line, `primarySoft` behind) where a drag puts it.
 */
@Composable
internal fun AnnotationLayer(
    canvas: PdfViewerState,
    state: PdfAnnotationState,
    modifier: Modifier = Modifier,
) {
    val colors = FaiTheme.colors
    val line = with(LocalDensity.current) { FaiSize.border.toPx() * 2 }
    Canvas(modifier.fillMaxSize()) {
        canvas.tileVersion
        state.stroke?.let { (page, points) ->
            val path = Path()
            points.forEachIndexed { i, p ->
                val o = canvas.toViewport(page, PdfRect(p.x, p.y, p.x, p.y)).topLeft
                if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
            }
            val width = (state.penWidth.points * canvas.scale).toFloat()
            drawPath(path, Color(state.color), style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        val ref = state.selected ?: return@Canvas
        val annotation = state.selectedAnnotation ?: return@Canvas
        val offset = state.dragOffset ?: PdfPoint(0.0, 0.0)
        val r = annotation.rect
        val moved = PdfRect(r.left + offset.x, r.top + offset.y, r.right + offset.x, r.bottom + offset.y)
        val box = canvas.toViewport(ref.page, moved).inflate(line * 2)
        drawRect(colors.primarySoft, box.topLeft, box.size)
        drawRect(colors.primary, box.topLeft, box.size, style = Stroke(line))
    }
}

// ---- Tool strip ---------------------------------------------------------------------------------------------------

/**
 * Tool strip under the viewer bar while annotating (DESIGN.md "PDF annotations"): `surface`, hairline below. The tools
 * (select, highlight, underline, strikeout, pen, sticky note, text box; the chosen one `primarySoft`), the colour
 * palette, the pen widths while the pen is chosen, then the annotation panel button and Save (primary, enabled while
 * there are unsaved changes). On a phone they take rows that never scroll ([PhoneToolRows]). Under them the hint of
 * the tool, or what the last action reported.
 */
@Composable
internal fun AnnotationToolbar(
    layout: ShellLayout,
    state: PdfAnnotationState,
    save: PdfDocumentSave,
    selection: PdfSelectionState?,
    onSave: () -> Unit,
) {
    val colors = FaiTheme.colors
    val target = layout.controlHeight
    val scope = rememberCoroutineScope()
    val toolsName = stringResource(Res.string.annot_tools)
    val canSave = save.changed && !save.busy && save.canSave
    val choose = { tool: AnnotationTool ->
        state.choose(tool)
        // Text selected before the tool was chosen is marked at once.
        if (selection != null) scope.launch { state.markSelection(selection) }
    }
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        if (layout == ShellLayout.Phone) {
            PhoneToolRows(state, target, toolsName, choose, onSave.takeIf { canSave })
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = FaiSpace.s8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FaiSpace.s4),
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState())
                        .semantics { contentDescription = toolsName },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FaiSpace.s2),
                ) {
                    for (tool in AnnotationTool.entries) {
                        IconButton(tool.icon, stringResource(tool.label), target, state.tool == tool) { choose(tool) }
                    }
                    ToolDivider(target)
                    Swatches(state, target)
                    PenWidths(state, target, divider = true)
                }
                ListButton(state, target)
                PrimaryButton(stringResource(Res.string.save_action), FaiIcons.save, target, onSave.takeIf { canSave })
            }
        }
        AnnotationHint(layout, state, save)
        Hairline()
    }
}

/**
 * The phone strip, nothing off screen: the seven tools spread over the first row; the six colours, the panel button
 * and an icon Save over the second; the pen widths in a third row while the pen is chosen. A cell is the width over
 * the fuller row's count, at most `annotToolCell` and never under the touch minimum, and is the touch target; what
 * it draws keeps its own size.
 */
@Composable
private fun PhoneToolRows(
    state: PdfAnnotationState,
    target: Dp,
    toolsName: String,
    choose: (AnnotationTool) -> Unit,
    onSave: (() -> Unit)?,
) {
    val palette = annotationPalette(FaiTheme.colors)
    // The second row also holds the panel button and Save.
    val cells = maxOf(AnnotationTool.entries.size, palette.size + 2)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cell = (maxWidth / cells).coerceIn(target, FaiSize.annotToolCell)
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().semantics { contentDescription = toolsName },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                for (tool in AnnotationTool.entries) {
                    IconButton(tool.icon, stringResource(tool.label), cell, state.tool == tool) { choose(tool) }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                Swatches(state, cell)
                ListButton(state, cell)
                SaveIconButton(stringResource(Res.string.save_action), cell, onSave)
            }
            if (state.tool == AnnotationTool.Pen) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                ) { PenWidths(state, cell, divider = false) }
            }
        }
    }
}

/** Opens and closes the annotation panel. */
@Composable
private fun ListButton(
    state: PdfAnnotationState,
    target: Dp,
) {
    IconButton(FaiIcons.messageSquareText, stringResource(Res.string.annot_list), target, state.listOpen) {
        state.listOpen = !state.listOpen
    }
}

/**
 * Save as an icon (phone): a `control` square of `primary` with the save icon in `onPrimary`, centred in a [cell]
 * touch target and read out as [label]. A null [onClick] draws it at the disabled opacity, marked disabled.
 */
@Composable
private fun SaveIconButton(
    label: String,
    cell: Dp,
    onClick: (() -> Unit)?,
) {
    val colors = FaiTheme.colors
    val interaction = rememberInteraction()
    val shape = RoundedCornerShape(FaiRadius.control)
    val behaviour =
        if (onClick != null) {
            Modifier
                .focusRing(interaction, shape)
                .activateOnKeys(onClick)
                .clickable(interaction.source, null, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = label }
        } else {
            Modifier.alpha(FaiAlpha.DISABLED).semantics {
                contentDescription = label
                role = Role.Button
                disabled()
            }
        }
    Box(Modifier.size(cell).then(behaviour), contentAlignment = Alignment.Center) {
        Box(Modifier.size(FaiSize.control).background(colors.primary, shape), contentAlignment = Alignment.Center) {
            FaiIcon(FaiIcons.save, colors.onPrimary)
        }
    }
}

/** The colour palette. */
@Composable
private fun Swatches(
    state: PdfAnnotationState,
    target: Dp,
) {
    val scope = rememberCoroutineScope()
    for ((color, name) in annotationPalette(FaiTheme.colors)) {
        val argb = color.toArgb()
        Swatch(color, stringResource(name), state.color == argb, target) { scope.launch { state.recolor(argb) } }
    }
}

/** The pen widths while the pen is chosen, after a divider when [divider]. */
@Composable
private fun PenWidths(
    state: PdfAnnotationState,
    target: Dp,
    divider: Boolean,
) {
    if (state.tool != AnnotationTool.Pen) return
    if (divider) ToolDivider(target)
    for (width in PenWidth.entries) {
        WidthButton(width, stringResource(width.label), state.penWidth == width, target) {
            state.penWidth = width
        }
    }
}

@Composable
private fun ToolDivider(height: Dp) {
    Box(Modifier.height(height).padding(vertical = FaiSpace.s8)) { VerticalHairline() }
}

/** One palette colour: a filled circle, a `primary` ring around the chosen one; read out by its name. */
@Composable
private fun Swatch(
    color: Color,
    name: String,
    chosen: Boolean,
    target: Dp,
    onClick: () -> Unit,
) {
    val colors = FaiTheme.colors
    val interaction = rememberInteraction()
    Box(
        Modifier
            .size(target)
            .focusRing(interaction, CircleShape)
            .activateOnKeys(onClick)
            .clickable(interaction.source, null, role = Role.RadioButton, onClick = onClick)
            .semantics {
                contentDescription = name
                selected = chosen
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(FaiSize.icon + FaiSpace.s6)
                .border(FaiSpace.s2, if (chosen) colors.primary else Color.Transparent, CircleShape)
                .padding(FaiSpace.s4)
                .clip(CircleShape)
                .background(color)
                .border(FaiSize.border, colors.border2, CircleShape),
        )
    }
}

/** A pen width: a short line of that thickness; `primarySoft` behind the chosen one. */
@Composable
private fun WidthButton(
    width: PenWidth,
    name: String,
    chosen: Boolean,
    target: Dp,
    onClick: () -> Unit,
) {
    val colors = FaiTheme.colors
    val interaction = rememberInteraction()
    val shape = RoundedCornerShape(FaiRadius.control)
    val thickness =
        when (width) {
            PenWidth.Thin -> FaiSize.border
            PenWidth.Medium -> FaiSpace.s2
            PenWidth.Thick -> FaiSpace.s4
        }
    Box(
        Modifier
            .size(target)
            .focusRing(interaction, shape)
            .background(if (chosen) colors.primarySoft else Color.Transparent, shape)
            .activateOnKeys(onClick)
            .clickable(interaction.source, null, role = Role.RadioButton, onClick = onClick)
            .semantics {
                contentDescription = name
                selected = chosen
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(FaiSize.icon).height(thickness).background(if (chosen) colors.primaryInk else colors.text2))
    }
}

/** The line under the tools: a save report or failure (with its sign), else the hint of the chosen tool. */
@Composable
private fun AnnotationHint(
    layout: ShellLayout,
    state: PdfAnnotationState,
    save: PdfDocumentSave,
) {
    val colors = FaiTheme.colors
    val report = saveReport(save)
    val (text, sign) =
        when {
            report != null -> report
            state.failed -> stringResource(Res.string.annot_failed) to (FaiIcons.circleAlert to colors.neg)
            else -> stringResource(hintOf(state.tool)) to null
        }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(
                start = if (layout == ShellLayout.Phone) FaiSpace.mobilePad else FaiSpace.pagePadX,
                end = FaiSpace.s8,
                bottom = FaiSpace.s6,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s6),
    ) {
        sign?.let { (icon, tint) -> FaiIcon(icon, tint, size = FaiSize.iconSmall) }
        BasicText(
            text,
            style = FaiTheme.type.small.copy(color = colors.text2),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun hintOf(tool: AnnotationTool): StringResource =
    when {
        tool == AnnotationTool.Select -> Res.string.annot_hint_select
        tool.marksText -> Res.string.annot_hint_markup
        tool == AnnotationTool.Pen -> Res.string.annot_hint_pen
        else -> Res.string.annot_hint_place
    }

/** A line of the strips: the text and, for a result, its sign and colour. */
private typealias Report = Pair<String, Pair<ImageVector, Color>?>

/** What the last save reported, with its sign and colour; null when there is nothing to report. */
@Composable
private fun saveReport(save: PdfDocumentSave): Report? {
    val colors = FaiTheme.colors
    if (save.busy) return stringResource(Res.string.save_saving) to null
    val done = FaiIcons.circleCheck to colors.pos
    val warn = FaiIcons.triangleAlert to colors.warn
    return when (val notice = save.notice) {
        null -> null
        SaveNotice.Saved -> stringResource(Res.string.save_saved) to done
        is SaveNotice.CopySaved -> stringResource(Res.string.save_copy_saved, notice.name) to done
        SaveNotice.Failed -> stringResource(Res.string.save_failed) to (FaiIcons.circleAlert to colors.neg)
        SaveNotice.Locked -> stringResource(Res.string.save_locked) to warn
        SaveNotice.NotHere -> stringResource(Res.string.save_not_here) to warn
    }
}

/**
 * A save report outside annotation mode (Save from the menu or Ctrl+S): a strip under the bar like the read-only
 * notice, with ✕.
 */
@Composable
internal fun SaveNoticeStrip(
    layout: ShellLayout,
    save: PdfDocumentSave,
) {
    val (text, sign) = saveReport(save) ?: return
    val colors = FaiTheme.colors
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = if (layout == ShellLayout.Phone) FaiSpace.mobilePad else FaiSpace.pagePadX),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
        ) {
            sign?.let { (icon, tint) -> FaiIcon(icon, tint, size = FaiSize.iconSmall) }
            BasicText(
                text,
                style = FaiTheme.type.small.copy(color = colors.text2),
                modifier = Modifier.weight(1f).padding(vertical = FaiSpace.s8),
            )
            IconButton(FaiIcons.x, stringResource(Res.string.action_close), layout.controlHeight) { save.notice = null }
        }
        Hairline()
    }
}

// ---- Selected annotation ------------------------------------------------------------------------------------------

/**
 * The selected annotation's card, floating at the top centre of the canvas (`surface`, `border2`, shadow 8, radius
 * `card`): its palette when it can be recoloured, Edit text for a note or text box, Delete, ✕ to unselect.
 */
@Composable
internal fun BoxScope.AnnotationSelectionCard(
    layout: ShellLayout,
    state: PdfAnnotationState,
) {
    if (state.selectedAnnotation == null) return
    val colors = FaiTheme.colors
    val shape = RoundedCornerShape(FaiRadius.card)
    val target = layout.controlHeight
    val scope = rememberCoroutineScope()
    Row(
        Modifier
            .align(Alignment.TopCenter)
            .padding(FaiSpace.s12)
            .shadow(FaiSpace.s8, shape)
            .background(colors.surface, shape)
            .border(FaiSize.border, colors.border2, shape)
            .padding(FaiSpace.s4)
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s2),
    ) {
        if (state.canRecolor) {
            val current = state.selectedAnnotation?.color
            for ((color, name) in annotationPalette(colors)) {
                val argb = color.toArgb()
                Swatch(color, stringResource(name), current == argb, target) { scope.launch { state.recolor(argb) } }
            }
            ToolDivider(target)
        }
        if (state.canEditText) {
            IconButton(FaiIcons.type, stringResource(Res.string.annot_edit_text), target) { state.editText() }
        }
        IconButton(FaiIcons.trash, stringResource(Res.string.annot_delete), target) { scope.launch { state.delete() } }
        IconButton(FaiIcons.x, stringResource(Res.string.action_close), target) { state.select(null) }
    }
}

// ---- Panel --------------------------------------------------------------------------------------------------------

/**
 * The annotation panel: beside the canvas at its end on wider layouts (`sideNav` wide, `surface`, a hairline against
 * the canvas), over the canvas on a phone. Header "Annotations" with ✕, then the annotations page by page: page
 * heading (`numberSmall`, `muted`), rows with the kind's sign in the annotation's colour, its name (`button`) and
 * text (`small`, `text2`, two lines), Delete at the end. A row shows its page and selects the annotation.
 */
@Composable
internal fun AnnotationListPanel(
    layout: ShellLayout,
    state: PdfAnnotationState,
    goTo: (page: Int, ref: AnnotationRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = FaiTheme.colors
    val target = layout.controlHeight
    val scope = rememberCoroutineScope()
    LaunchedEffect(state) { state.loadAll() }
    Column(modifier.background(colors.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(start = FaiSpace.s12, end = FaiSpace.s4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                stringResource(Res.string.annot_list),
                style = FaiTheme.type.cardTitle.copy(color = colors.text),
                modifier = Modifier.weight(1f),
            )
            IconButton(FaiIcons.x, stringResource(Res.string.action_close), target) { state.listOpen = false }
        }
        Hairline()
        val rows = state.rows
        when {
            rows.isEmpty() && !state.allLoaded -> {
                PanelMessage(stringResource(Res.string.annot_list_loading), null)
            }

            rows.isEmpty() -> {
                val body = stringResource(Res.string.annot_list_empty_body)
                PanelMessage(stringResource(Res.string.annot_list_empty_title), body)
            }

            else -> {
                val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
                LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(bottom)) {
                    items(rows, key = { (page, a) -> "$page/${a.index}" }) { (page, annotation) ->
                        val ref = AnnotationRef(page, annotation.index)
                        if (rows.first { it.first == page }.second == annotation) PageHeading(page)
                        AnnotationRow(target, annotation, state.selected == ref, { goTo(page, ref) }) {
                            scope.launch { state.delete(ref) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelMessage(
    title: String,
    body: String?,
) {
    val colors = FaiTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(FaiSpace.cardPad),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FaiSpace.s8),
    ) {
        FaiIcon(FaiIcons.messageSquareText, colors.muted, size = FaiSize.iconLarge)
        BasicText(title, style = FaiTheme.type.cardTitle.copy(color = colors.text))
        body?.let { BasicText(it, style = FaiTheme.type.small.copy(color = colors.text2)) }
    }
}

@Composable
private fun PageHeading(page: Int) {
    BasicText(
        stringResource(Res.string.annot_page, (page + 1).toString()),
        style = FaiTheme.type.numberSmall.copy(color = FaiTheme.colors.muted),
        modifier = Modifier.padding(start = FaiSpace.s12, top = FaiSpace.s12, bottom = FaiSpace.s4),
    )
}

@Composable
private fun AnnotationRow(
    target: Dp,
    annotation: PdfAnnotation,
    chosen: Boolean,
    open: () -> Unit,
    delete: () -> Unit,
) {
    val colors = FaiTheme.colors
    val interaction = rememberInteraction()
    val tool = toolOf(annotation.kind)
    val other = stringResource(Res.string.annot_kind_other, annotation.subtype)
    val name = if (tool != null) stringResource(tool.label) else other
    val back =
        when {
            chosen -> colors.primarySoft
            interaction.hovered -> colors.surface2
            else -> Color.Transparent
        }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = target)
            .background(back)
            .focusRing(interaction, RoundedCornerShape(FaiRadius.control))
            .activateOnKeys(open)
            .clickable(interaction.source, null, role = Role.Button, onClick = open)
            .padding(start = FaiSpace.s12, end = FaiSpace.s4, top = FaiSpace.s4, bottom = FaiSpace.s4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
    ) {
        val tint = annotation.color?.let { Color(it) } ?: colors.text2
        Box(
            Modifier.size(FaiSize.icon + FaiSpace.s8).background(colors.surface2, CircleShape),
            contentAlignment = Alignment.Center,
        ) { FaiIcon(tool?.icon ?: FaiIcons.messageSquareText, tint, size = FaiSize.iconSmall) }
        Column(Modifier.weight(1f)) {
            val ellipsis = TextOverflow.Ellipsis
            BasicText(name, style = FaiTheme.type.button.copy(color = colors.text), maxLines = 1, overflow = ellipsis)
            val contents = annotation.contents?.takeIf { it.isNotBlank() }
            if (contents != null) {
                val style = FaiTheme.type.small.copy(color = colors.text2)
                BasicText(contents, style = style, maxLines = 2, overflow = ellipsis)
            }
        }
        IconButton(FaiIcons.trash, stringResource(Res.string.annot_delete), target, onClick = delete)
    }
}

// ---- Dialogs ------------------------------------------------------------------------------------------------------

/**
 * Text of a sticky note or text box (dialog frame of P4.4b): label "Text" (`small`, `muted`), a multi-line field
 * (`input`, `border2`, `primary` while focused), Cancel and Done (primary, disabled while empty).
 */
@Composable
internal fun AnnotationTextDialog(
    layout: ShellLayout,
    request: AnnotationTextRequest,
    submit: (String) -> Unit,
    dismiss: () -> Unit,
) {
    val colors = FaiTheme.colors
    var text by remember(request) { mutableStateOf(request.text) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(request) { focus.requestFocus() }
    val done: (() -> Unit)? = if (text.isBlank()) null else ({ submit(text) })
    ViewerDialogFrame(layout, stringResource(request.tool.label), dismiss, actions = {
        SecondaryButton(stringResource(Res.string.action_cancel), null, layout.controlHeight, dismiss)
        PrimaryButton(stringResource(Res.string.annot_done), null, layout.controlHeight, done)
    }) {
        BasicText(stringResource(Res.string.annot_text_label), style = FaiTheme.type.small.copy(color = colors.muted))
        val shape = RoundedCornerShape(FaiRadius.control)
        BasicTextField(
            text,
            { text = it },
            textStyle = FaiTheme.type.body.copy(color = colors.text),
            cursorBrush = SolidColor(colors.primary),
            minLines = 3,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .background(colors.input, shape)
                    .border(FaiSize.border, colors.primary, shape)
                    .padding(FaiSpace.s10),
        )
    }
}

/**
 * Leaving the viewer with unsaved changes (dialog frame of P4.4b): "Save the changes?", the file name in the sentence,
 * then Don't save, Cancel and Save (primary). Back, Esc and ✕ cancel.
 */
@Composable
internal fun UnsavedChangesDialog(
    layout: ShellLayout,
    name: String,
    save: () -> Unit,
    discard: () -> Unit,
    cancel: () -> Unit,
) {
    val colors = FaiTheme.colors
    ViewerDialogFrame(layout, stringResource(Res.string.unsaved_title), cancel, actions = {
        SecondaryButton(stringResource(Res.string.unsaved_discard), null, layout.controlHeight, discard)
        SecondaryButton(stringResource(Res.string.action_cancel), null, layout.controlHeight, cancel)
        PrimaryButton(stringResource(Res.string.save_action), FaiIcons.save, layout.controlHeight, save)
    }) {
        BasicText(stringResource(Res.string.unsaved_body, name), style = FaiTheme.type.body.copy(color = colors.text2))
    }
}

/** What the viewer bar needs for annotating and saving (P4.6); [annotations] null where the engine cannot. */
internal class ViewerEdit(
    val annotations: PdfAnnotationState?,
    val save: PdfDocumentSave,
    val saveNow: () -> Unit,
    val saveCopy: () -> Unit,
)

/**
 * The viewer's lowest back layer (P4.6): with unsaved changes back asks first ([PdfDocumentSave.asking]); without
 * them it lets the viewer go. Added before every other layer of the viewer, so panels, dialogs and the annotation
 * mode close before the question comes.
 */
internal class UnsavedLayer(
    private val navigator: ShellNavigator,
) {
    var remove: () -> Unit = {}

    /** Leaves the viewer past this layer (the question was answered, or nothing is unsaved). */
    fun leave() {
        remove()
        navigator.back()
    }
}

@Composable
internal fun rememberUnsavedLayer(
    navigator: ShellNavigator,
    save: PdfDocumentSave,
): UnsavedLayer {
    val layer = remember(navigator) { UnsavedLayer(navigator) }
    DisposableEffect(navigator, save) {
        layer.remove = navigator.addBackLayer { if (save.changed) save.asking = true else layer.leave() }
        onDispose { layer.remove() }
    }
    return layer
}

/** The viewer bar's annotate button (Lucide `pen-line`, `primarySoft` while annotating): opens and closes the mode. */
@Composable
internal fun AnnotateButton(
    state: PdfAnnotationState,
    target: Dp,
) {
    IconButton(FaiIcons.penLine, stringResource(Res.string.annot_mode), target, selected = state.active) {
        if (state.active) state.close() else state.active = true
    }
}

/** A `warn` dot after the file name while there are unsaved changes, read out as "Unsaved changes". */
@Composable
internal fun UnsavedMark() {
    val name = stringResource(Res.string.save_unsaved)
    Box(
        Modifier
            .size(FaiSpace.s8)
            .background(FaiTheme.colors.warn, CircleShape)
            .semantics { contentDescription = name },
    )
}

/**
 * The viewer's more-menu entries of P4.6: Annotate on a [phone] (its bar has no room for the button), Save while there
 * are unsaved changes, Save as copy.
 */
@Composable
internal fun saveMenuItems(
    edit: ViewerEdit,
    phone: Boolean,
): List<MenuItem> {
    val annotate = stringResource(Res.string.annot_mode)
    val save = stringResource(Res.string.save_action)
    val copy = stringResource(Res.string.save_copy)
    return buildList {
        val state = edit.annotations
        if (phone && state != null && !state.active) add(MenuItem(annotate, FaiIcons.penLine) { state.active = true })
        if (edit.save.changed) add(MenuItem(save, FaiIcons.save, edit.saveNow))
        add(MenuItem(copy, FaiIcons.fileOutput, edit.saveCopy))
    }
}

/** A row of the annotation panel: shows the page and selects the annotation (a phone closes the panel). */
internal fun goToAnnotation(
    canvas: PdfViewerState,
    annotations: PdfAnnotationState,
    phone: Boolean,
): (Int, AnnotationRef) -> Unit =
    { page, ref ->
        annotations.active = true
        annotations.tool = AnnotationTool.Select
        annotations.select(ref)
        val found = annotations.annotationsOn(page).firstOrNull { it.index == ref.index }
        if (found != null) canvas.reveal(page, found.rect) else canvas.scrollToPage(page)
        if (phone) annotations.listOpen = false
    }

/** The name proposed for "Save as copy": "name (copy).pdf" without its own ".pdf". */
@Composable
internal fun copyStem(name: String): String = stringResource(Res.string.save_copy_name, pdfStem(name))
