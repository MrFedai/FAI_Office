/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.launch
import org.faioffice.app.pdf.FormNotice
import org.faioffice.app.pdf.PdfFormSave
import org.faioffice.app.pdf.PdfFormState
import org.faioffice.app.pdf.PdfPagePoint
import org.faioffice.app.pdf.PdfViewStatus
import org.faioffice.app.pdf.PdfViewerState
import org.faioffice.app.resources.Res
import org.faioffice.app.resources.action_cancel
import org.faioffice.app.resources.action_close
import org.faioffice.app.resources.form_field
import org.faioffice.app.resources.form_field_required
import org.faioffice.app.resources.form_name_filled
import org.faioffice.app.resources.form_no_saving
import org.faioffice.app.resources.form_options
import org.faioffice.app.resources.form_required_body
import org.faioffice.app.resources.form_required_save
import org.faioffice.app.resources.form_required_title
import org.faioffice.app.resources.form_reset
import org.faioffice.app.resources.form_save_copy
import org.faioffice.app.resources.form_save_failed
import org.faioffice.app.resources.form_save_title
import org.faioffice.app.resources.form_saved
import org.faioffice.app.resources.form_scripts
import org.faioffice.app.shell.BackLayer
import org.faioffice.app.shell.FaiIcon
import org.faioffice.app.shell.FaiIcons
import org.faioffice.app.shell.Hairline
import org.faioffice.app.shell.IconButton
import org.faioffice.app.shell.MenuItem
import org.faioffice.app.shell.PrimaryButton
import org.faioffice.app.shell.SecondaryButton
import org.faioffice.app.shell.ShellLayout
import org.faioffice.app.shell.ShellNavigator
import org.faioffice.app.shell.activateOnKeys
import org.faioffice.app.shell.focusRing
import org.faioffice.app.shell.rememberInteraction
import org.faioffice.app.theme.FaiAlpha
import org.faioffice.app.theme.FaiRadius
import org.faioffice.app.theme.FaiSize
import org.faioffice.app.theme.FaiSpace
import org.faioffice.app.theme.FaiTheme
import org.faioffice.engines.pdf.PdfFieldType
import org.faioffice.engines.pdf.PdfFormField
import org.faioffice.engines.pdf.PdfFormFilling
import org.faioffice.engines.pdf.PdfFormType
import org.jetbrains.compose.resources.stringResource
import kotlin.math.max

/** What a viewer opens with for its form (screenshots and tests): a field in edit, typed text, the required dialog. */
data class FormStart(
    val focus: String? = null,
    val draft: String? = null,
    val required: Boolean = false,
    val scriptsNoticeClosed: Boolean = false,
)

/** The form of the viewer (P4.7): its state, "Save a copy" and the file's name for the copy. */
internal class PdfFormUi(
    val state: PdfFormState,
    val save: PdfFormSave,
    private val name: String,
) {
    /** A tap on the page: a fillable field there takes it (true); elsewhere the field in edit is left. */
    fun tap(point: PdfPagePoint?): Boolean {
        val field = point?.let(state::fieldAt)
        if (field == null) state.focus(null) else state.tap(field)
        return field != null
    }

    /** "Save a copy…": asks first when required fields are empty, unless [anyway]. */
    suspend fun saveCopy(
        stemOf: (String) -> String,
        title: String,
        anyway: Boolean = false,
    ) {
        state.focus(null)
        state.settled()
        val missing = state.form.missingRequired
        if (missing.isNotEmpty() && !anyway) {
            state.requiredWarning = missing
            return
        }
        state.requiredWarning = null
        if (save.saveCopy(stemOf(name.removeSuffix(PDF_SUFFIX).removeSuffix(PDF_SUFFIX_UPPER)), title)) state.load()
    }

    private companion object {
        const val PDF_SUFFIX = ".pdf"
        const val PDF_SUFFIX_UPPER = ".PDF"
    }
}

/** The form of [ready]'s document when it is an AcroForm the engine fills; null otherwise (XFA, no form, Web). */
@Composable
internal fun rememberPdfForm(
    view: ViewerScope,
    ready: PdfViewStatus.Ready?,
    canvas: PdfViewerState?,
    start: FormStart?,
): PdfFormUi? {
    val filling = ready?.document as? PdfFormFilling
    if (ready == null || canvas == null || filling == null || ready.formType != PdfFormType.AcroForm) return null
    val scope = rememberCoroutineScope()
    val ui =
        remember(filling, canvas) {
            PdfFormUi(
                PdfFormState(filling, scope, canvas::redrawPages),
                PdfFormSave(ready.document, view.files.actions.pdfPages),
                view.name,
            )
        }
    LaunchedEffect(ui) {
        ui.state.load()
        if (start != null) {
            ui.state.scriptsNoticeClosed = start.scriptsNoticeClosed
            start.focus
                ?.let { name ->
                    ui.state.form.fields
                        .firstOrNull { it.name == name }
                }?.let(ui.state::focus)
            start.draft?.let(ui.state::edit)
            if (start.required) ui.state.requiredWarning = ui.state.form.missingRequired
        }
    }
    return ui
}

/** The viewer's more-menu entries for a fillable form: Reset form and Save a copy…. */
@Composable
internal fun rememberFormMenu(form: PdfFormUi?): List<MenuItem> {
    if (form == null || !form.state.fillable) return emptyList()
    val scope = rememberCoroutineScope()
    val reset = stringResource(Res.string.form_reset)
    val saveCopy = stringResource(Res.string.form_save_copy)
    val title = stringResource(Res.string.form_save_title)
    val filled = stringResource(Res.string.form_name_filled, NAME_SLOT)
    val stemOf = { name: String -> filled.replace(NAME_SLOT, name) }
    return listOf(
        MenuItem(reset, FaiIcons.undo) { form.state.reset() },
        MenuItem(saveCopy, FaiIcons.save) { scope.launch { form.saveCopy(stemOf, title) } },
    )
}

private const val NAME_SLOT = "\u0000"

/**
 * Strips under the viewer bar (as the read-only notice): the script notice once for a form with JavaScript (never
 * run), and the result of "Save a copy". Each closes with ✕.
 */
@Composable
internal fun PdfFormNotices(
    layout: ShellLayout,
    form: PdfFormUi,
) {
    val colors = FaiTheme.colors
    if (form.state.showScriptsNotice) {
        FormStrip(layout, FaiIcons.info, colors.text2, stringResource(Res.string.form_scripts)) {
            form.state.scriptsNoticeClosed = true
        }
    }
    when (val notice = form.save.notice) {
        is FormNotice.Saved -> {
            val text = stringResource(Res.string.form_saved, notice.name)
            FormStrip(layout, FaiIcons.circleCheck, colors.pos, text) { form.save.notice = null }
        }

        FormNotice.SaveFailed -> {
            val text = stringResource(Res.string.form_save_failed)
            FormStrip(layout, FaiIcons.circleAlert, colors.neg, text) { form.save.notice = null }
        }

        FormNotice.NoSaving -> {
            val text = stringResource(Res.string.form_no_saving)
            FormStrip(layout, FaiIcons.triangleAlert, colors.warn, text) { form.save.notice = null }
        }

        null -> {
            Unit
        }
    }
}

@Composable
private fun FormStrip(
    layout: ShellLayout,
    icon: ImageVector,
    tint: Color,
    text: String,
    close: () -> Unit,
) {
    val colors = FaiTheme.colors
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = if (layout == ShellLayout.Phone) FaiSpace.mobilePad else FaiSpace.pagePadX),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
        ) {
            FaiIcon(icon, tint, size = FaiSize.iconSmall)
            BasicText(
                text,
                style = FaiTheme.type.small.copy(color = colors.text2),
                modifier = Modifier.weight(1f).padding(vertical = FaiSpace.s8),
            )
            IconButton(FaiIcons.x, stringResource(Res.string.action_close), layout.controlHeight, onClick = close)
        }
        Hairline()
    }
}

/**
 * The form over the canvas: every fillable field of the visible pages tinted (`primary` at `pdfFormField`), the
 * field in edit outlined in `primary`, required fields still empty outlined in `neg` while the required warning is
 * up; the editor of the field in edit (text field, option list, or a focus stop for a button).
 */
@Composable
internal fun BoxScope.PdfFormOverlay(
    layout: ShellLayout,
    navigator: ShellNavigator,
    form: PdfFormUi,
    canvas: PdfViewerState,
) {
    val state = form.state
    val colors = FaiTheme.colors
    val density = LocalDensity.current
    val line = with(density) { FaiSize.border.toPx() }
    val warned = state.requiredWarning.orEmpty().toSet()
    val focused = state.focusedField
    val pages = canvas.layout.pagesBetween(canvas.scrollY, canvas.scrollY + canvas.viewportHeight, canvas.scale)
    val fields = state.form.fields.filter { it.fillable && it.id.pageIndex in pages }
    Canvas(Modifier.matchParentSize()) {
        for (field in fields) {
            val box = boundsOf(canvas, field)
            drawRect(colors.primary.copy(alpha = FaiAlpha.PDF_FORM_FIELD), box.topLeft, box.size)
            val outline =
                when {
                    field.id == focused?.id -> colors.primary
                    field.required && field.name in warned && !field.filled -> colors.neg
                    else -> null
                }
            if (outline != null) drawRect(outline, box.topLeft, box.size, style = Stroke(2 * line))
        }
    }
    if (focused == null || focused.id.pageIndex !in pages) return
    BackLayer(navigator) { state.focus(null) }
    val box = boundsOf(canvas, focused)
    when (focused.type) {
        PdfFieldType.Text -> FieldTextEditor(layout, state, focused, box, canvas)
        PdfFieldType.ComboBox, PdfFieldType.ListBox -> FieldOptions(layout, state, focused, box, canvas)
        else -> FieldFocusStop(state, focused, box)
    }
}

/** The field's rectangle in viewport pixels. */
private fun boundsOf(
    canvas: PdfViewerState,
    field: PdfFormField,
): Rect {
    val page = field.id.pageIndex
    val scale = canvas.scale
    val left = canvas.layout.pageLeft(page, scale, canvas.viewportWidth) - canvas.scrollX
    val top = canvas.layout.pageTop(page, scale) - canvas.scrollY
    return Rect(
        Offset(left + field.rect.left.toFloat() * scale, top + field.rect.top.toFloat() * scale),
        Size(field.rect.width.toFloat() * scale, field.rect.height.toFloat() * scale),
    )
}

/** Tab / Shift+Tab move between fields, Esc leaves the field: the keys every field editor shares. */
private fun fieldKey(
    event: KeyEvent,
    state: PdfFormState,
    extra: (Key) -> Boolean = { false },
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    return when (event.key) {
        Key.Tab -> {
            state.moveFocus(backwards = event.isShiftPressed)
            true
        }

        Key.Escape -> {
            state.cancelEdit()
            true
        }

        else -> {
            extra(event.key)
        }
    }
}

/**
 * The text editor over a text field: `input` fill, `primary` line, radius `control`, `body` text; at least the
 * control height (several lines for a multi-line field) and `sideNav` wide, so a small field stays readable at any
 * zoom; kept inside the canvas. The field's maximum length holds while typing; Enter on one line ends the edit.
 */
@Composable
private fun FieldTextEditor(
    layout: ShellLayout,
    state: PdfFormState,
    field: PdfFormField,
    box: Rect,
    canvas: PdfViewerState,
) {
    val colors = FaiTheme.colors
    val density = LocalDensity.current
    val focus = remember(field.id) { FocusRequester() }
    LaunchedEffect(field.id) { focus.requestFocus() }
    val shape = RoundedCornerShape(FaiRadius.control)
    val minHeight = if (field.multiline) layout.controlHeight * MULTILINE_ROWS else layout.controlHeight
    val width = with(density) { max(box.width, FaiSize.sideNav.toPx()) }
    val height = with(density) { max(box.height, minHeight.toPx()) }
    val label = fieldLabel(field)
    BasicTextField(
        value = state.draft,
        onValueChange = state::edit,
        singleLine = !field.multiline,
        textStyle = FaiTheme.type.body.copy(color = colors.text),
        cursorBrush = SolidColor(colors.primary),
        visualTransformation = if (field.password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(imeAction = if (field.multiline) ImeAction.Default else ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { state.moveFocus() }),
        modifier =
            Modifier
                .placedAt(box.left, box.top, width, height, canvas)
                .width(with(density) { width.toDp() })
                .heightIn(min = with(density) { height.toDp() })
                .background(colors.input, shape)
                .border(FaiSize.border * 2, colors.primary, shape)
                .padding(horizontal = FaiSpace.s8, vertical = FaiSpace.s6)
                .focusRequester(focus)
                .onPreviewKeyEvent { event ->
                    fieldKey(event, state) { key ->
                        val enter = key == Key.Enter || key == Key.NumPadEnter
                        if (enter && !field.multiline) state.focus(null)
                        enter && !field.multiline
                    }
                }.semantics { contentDescription = label },
    )
}

/**
 * The options of a combo or list box, under the field (above it when the canvas has no room below): a floating
 * `surface` card (`border2` line, shadow 8, radius `card`), rows at the control height with a `check` sign before
 * the chosen ones; a combo box closes on a choice, a list box stays open (several choices if it allows them).
 */
@Composable
private fun FieldOptions(
    layout: ShellLayout,
    state: PdfFormState,
    field: PdfFormField,
    box: Rect,
    canvas: PdfViewerState,
) {
    val colors = FaiTheme.colors
    val density = LocalDensity.current
    val shape = RoundedCornerShape(FaiRadius.card)
    val rowHeight = layout.controlHeight
    val rows = field.options.size.coerceIn(1, MAX_VISIBLE_OPTIONS)
    val heightPx = with(density) { (rowHeight * rows + FaiSpace.s4 * 2).toPx() }
    val widthPx = with(density) { max(box.width, FaiSize.sideNav.toPx()) }
    val below = box.bottom + heightPx <= canvas.viewportHeight || box.top < heightPx
    val top = if (below) box.bottom else box.top - heightPx
    val focus = remember(field.id) { FocusRequester() }
    LaunchedEffect(field.id) { focus.requestFocus() }
    val label = stringResource(Res.string.form_options, field.name)
    Column(
        Modifier
            .placedAt(box.left, top, widthPx, heightPx, canvas)
            .width(with(density) { widthPx.toDp() })
            .widthIn(max = FaiSize.dialogNarrow)
            .shadow(FaiSpace.s8, shape)
            .background(colors.surface, shape)
            .border(FaiSize.border, colors.border2, shape)
            .heightIn(max = with(density) { heightPx.toDp() })
            .verticalScroll(rememberScrollState())
            .padding(vertical = FaiSpace.s4)
            .focusRequester(focus)
            .onPreviewKeyEvent { fieldKey(it, state) }
            .focusable()
            .semantics { contentDescription = label },
    ) {
        field.options.forEachIndexed { index, option ->
            OptionRow(option.label, option.selected, rowHeight, field.type == PdfFieldType.ListBox) {
                val chosen =
                    when {
                        field.type == PdfFieldType.ComboBox || !field.multiSelect -> {
                            setOf(index)
                        }

                        option.selected -> {
                            field.options.indices
                                .filter { field.options[it].selected }
                                .toSet() - index
                        }

                        else -> {
                            field.options.indices
                                .filter { field.options[it].selected }
                                .toSet() + index
                        }
                    }
                state.choose(chosen)
            }
        }
    }
}

@Composable
private fun OptionRow(
    label: String,
    selected: Boolean,
    height: Dp,
    checkbox: Boolean,
    onClick: () -> Unit,
) {
    val colors = FaiTheme.colors
    val interaction = rememberInteraction()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .focusRing(interaction, RoundedCornerShape(FaiRadius.control))
            .background(if (interaction.hovered) colors.surface2 else colors.surface)
            .activateOnKeys(onClick)
            .clickable(interaction.source, null, role = if (checkbox) Role.Checkbox else Role.RadioButton) { onClick() }
            .semantics { this.selected = selected }
            .padding(horizontal = FaiSpace.s12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
    ) {
        Box(Modifier.size(FaiSize.iconSmall)) {
            if (selected) FaiIcon(FaiIcons.check, colors.primary, size = FaiSize.iconSmall)
        }
        BasicText(label, style = FaiTheme.type.button.copy(color = colors.text), maxLines = 1)
    }
}

/** A check box or radio button reached with Tab: a focus stop on it; Space or Enter changes it. */
@Composable
private fun FieldFocusStop(
    state: PdfFormState,
    field: PdfFormField,
    box: Rect,
) {
    val density = LocalDensity.current
    val focus = remember(field.id) { FocusRequester() }
    LaunchedEffect(field.id) { focus.requestFocus() }
    val label = fieldLabel(field)
    Box(
        Modifier
            .offset { IntOffset(box.left.toInt(), box.top.toInt()) }
            .size(with(density) { box.width.toDp() }, with(density) { box.height.toDp() })
            .focusRequester(focus)
            .onPreviewKeyEvent { event ->
                fieldKey(event, state) { key ->
                    val press = key == Key.Spacebar || key == Key.Enter
                    if (press) state.tap(field)
                    press
                }
            }.focusable()
            .semantics {
                contentDescription = label
                role = if (field.type == PdfFieldType.RadioButton) Role.RadioButton else Role.Checkbox
                selected = field.checked
            },
    )
}

@Composable
private fun fieldLabel(field: PdfFormField): String =
    if (field.required) {
        stringResource(Res.string.form_field_required, field.name)
    } else {
        stringResource(Res.string.form_field, field.name)
    }

/** At ([x], [y]) viewport pixels, moved inside the canvas for a [width] x [height] pixel box. */
private fun Modifier.placedAt(
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    canvas: PdfViewerState,
): Modifier =
    offset {
        IntOffset(
            x.coerceIn(0f, max(0f, canvas.viewportWidth - width)).toInt(),
            y.coerceIn(0f, max(0f, canvas.viewportHeight - height)).toInt(),
        )
    }

/**
 * "Required fields are empty" (dialog frame of P4.4b): the sentence, the names of the empty required fields (`body`,
 * `text`, on `surface2`), Cancel and Save anyway (primary). The fields stay outlined in `neg` until filled.
 */
@Composable
internal fun PdfFormDialogs(
    layout: ShellLayout,
    navigator: ShellNavigator,
    form: PdfFormUi,
) {
    val names = form.state.requiredWarning ?: return
    val scope = rememberCoroutineScope()
    val colors = FaiTheme.colors
    val title = stringResource(Res.string.form_save_title)
    val filled = stringResource(Res.string.form_name_filled, NAME_SLOT)
    val close = { form.state.requiredWarning = null }
    BackLayer(navigator, close)
    ViewerDialogFrame(
        layout,
        stringResource(Res.string.form_required_title),
        close,
        actions = {
            SecondaryButton(stringResource(Res.string.action_cancel), null, layout.controlHeight, close)
            PrimaryButton(stringResource(Res.string.form_required_save), FaiIcons.save, layout.controlHeight) {
                scope.launch { form.saveCopy({ filled.replace(NAME_SLOT, it) }, title, anyway = true) }
            }
        },
    ) {
        val body = if (layout == ShellLayout.Phone) FaiTheme.type.bodyMobile else FaiTheme.type.body
        BasicText(stringResource(Res.string.form_required_body), style = body.copy(color = colors.text2))
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.surface2, RoundedCornerShape(FaiRadius.control))
                .padding(horizontal = FaiSpace.s12, vertical = FaiSpace.s8),
            verticalArrangement = Arrangement.spacedBy(FaiSpace.s4),
        ) {
            for (name in names) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FaiSpace.s8),
                ) {
                    FaiIcon(FaiIcons.circleAlert, colors.neg, size = FaiSize.iconSmall)
                    BasicText(name, style = body.copy(color = colors.text))
                }
            }
        }
    }
}

private const val MULTILINE_ROWS = 3
private const val MAX_VISIBLE_OPTIONS = 6
