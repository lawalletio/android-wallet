package io.lawallet.wallet.ui.components

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.CompositionLocalProvider
import io.lawallet.wallet.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.lawallet.wallet.ui.theme.GlassLevel
import io.lawallet.wallet.ui.theme.LocalTone
import io.lawallet.wallet.ui.theme.LwShape
import io.lawallet.wallet.ui.theme.LwType
import io.lawallet.wallet.ui.theme.Motion
import io.lawallet.wallet.ui.theme.litFill
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import io.lawallet.wallet.ui.theme.Lw
import io.lawallet.wallet.ui.theme.glass

// Form pieces shared by screens: the text field, captions, a segmented switch and the single-field prompt modal.

private val FieldText = LwType.Body.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium)

/**
 * The app's text field: 50dp of glass with its label above it ([FieldCaption]; pass the same words as [label], the
 * field's name for a screen reader). Focused, its edge becomes a line in the page tone's light step with a halo around
 * it; red on [isError]. Disabled (a form submitting), it fades.
 */
@Composable
fun LwField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = FieldText,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    prefix: (@Composable () -> Unit)? = null,
    suffix: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    label: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    ToneSelection {
        BasicTextField(
            value, onValueChange, modifier.field(enabled, isError), enabled, readOnly, FieldText.merge(textStyle).copy(color = Lw.Text), keyboardOptions, keyboardActions,
            singleLine, maxLines, minLines, visualTransformation, interactionSource = interaction, cursorBrush = SolidColor(LocalTone.current.light),
        ) { inner -> FieldBox(value, inner, enabled, singleLine, visualTransformation, interaction, isError, label, placeholder, leadingIcon, trailingIcon, prefix, suffix, supportingText) }
    }
}

/** [LwField] over a [TextFieldValue], for a field that sets its own selection or cursor. */
@Composable
fun LwField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = FieldText,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    prefix: (@Composable () -> Unit)? = null,
    suffix: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    label: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    ToneSelection {
        BasicTextField(
            value, onValueChange, modifier.field(enabled, isError), enabled, readOnly, FieldText.merge(textStyle).copy(color = Lw.Text), keyboardOptions, keyboardActions,
            singleLine, maxLines, minLines, visualTransformation, interactionSource = interaction, cursorBrush = SolidColor(LocalTone.current.light),
        ) { inner -> FieldBox(value.text, inner, enabled, singleLine, visualTransformation, interaction, isError, label, placeholder, leadingIcon, trailingIcon, prefix, suffix, supportingText) }
    }
}

/** A field's size and fade, and "invalid input" for a screen reader on an error. */
@Composable
private fun Modifier.field(enabled: Boolean, isError: Boolean): Modifier {
    val invalid = stringResource(R.string.field_invalid)
    return defaultMinSize(minWidth = OutlinedTextFieldDefaults.MinWidth, minHeight = 50.dp).alpha(if (enabled) 1f else 0.4f)
        .semantics { if (isError) error(invalid) }
}

/** Selection handles and highlight in the tone where the field is (a Home page's, a dialog's), like its caret. */
@Composable
private fun ToneSelection(content: @Composable () -> Unit) {
    val tone = LocalTone.current
    CompositionLocalProvider(LocalTextSelectionColors provides remember(tone) { TextSelectionColors(tone.light, tone.base.copy(alpha = 0.4f)) }, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FieldBox(
    text: String, inner: @Composable () -> Unit, enabled: Boolean, singleLine: Boolean, visualTransformation: VisualTransformation, interaction: MutableInteractionSource, isError: Boolean,
    label: String?, placeholder: (@Composable () -> Unit)?, leadingIcon: (@Composable () -> Unit)?, trailingIcon: (@Composable () -> Unit)?, prefix: (@Composable () -> Unit)?, suffix: (@Composable () -> Unit)?, supportingText: (@Composable () -> Unit)?,
) = OutlinedTextFieldDefaults.DecorationBox(
    text, inner, enabled, singleLine, visualTransformation, interaction, isError,
    placeholder = placeholder, leadingIcon = leadingIcon, trailingIcon = trailingIcon, prefix = prefix, suffix = suffix, supportingText = supportingText,
    colors = OutlinedTextFieldDefaults.colors(
        focusedPlaceholderColor = Lw.Text3, unfocusedPlaceholderColor = Lw.Text3, disabledPlaceholderColor = Lw.Text3, errorPlaceholderColor = Lw.Text3,
        focusedLeadingIconColor = Lw.Text3, unfocusedLeadingIconColor = Lw.Text3, focusedTrailingIconColor = Lw.Text2, unfocusedTrailingIconColor = Lw.Text2,
        focusedPrefixColor = Lw.Text2, unfocusedPrefixColor = Lw.Text2, focusedSuffixColor = Lw.Text2, unfocusedSuffixColor = Lw.Text2,
        focusedSupportingTextColor = Lw.Text3, unfocusedSupportingTextColor = Lw.Text3, errorSupportingTextColor = Lw.Danger, errorTrailingIconColor = Lw.Danger,
    ),
    contentPadding = OutlinedTextFieldDefaults.contentPadding(start = 16.dp, top = 13.dp, end = 16.dp, bottom = 13.dp),
    container = {
        val tone = LocalTone.current
        val focused by interaction.collectIsFocusedAsState()
        val line = if (isError) Lw.Danger else tone.light
        val on = animateFloatAsState(if (focused || isError) 1f else 0f, tween(Motion.Control, easing = Motion.Ui), label = "field") // read at draw time
        // The field's name ([label], the caption above it) on a node inside the field, where a Material label sits: it
        // merges into the field, which stays an EditText for a screen reader and speaks its value and then its name.
        Box(Modifier.then(if (label != null) Modifier.semantics { this.text = AnnotatedString(label) } else Modifier).drawBehind {
            val p = on.value
            val r = 16.dp.toPx()
            if (p > 0f) { // the halo is a solid ring around the field, not a blur
                val h = 4.dp.toPx()
                drawRoundRect(line.copy(alpha = (if (isError) 0.18f else 0.25f) * p), Offset(-h / 2, -h / 2), Size(size.width + h, size.height + h), CornerRadius(r + h / 2), Stroke(h))
            }
            drawRoundRect(Color.White.copy(alpha = 0.05f), cornerRadius = CornerRadius(r))
            if (p > 0f && !isError) drawRoundRect(tone.base.copy(alpha = 0.08f * p), cornerRadius = CornerRadius(r))
            val w = (1f + 0.5f * p).dp.toPx()
            drawRoundRect(lerp(Lw.Rim, line, p), Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(r - w / 2), Stroke(w))
        })
    },
)

/** A field's label, above it. */
@Composable
internal fun FieldCaption(text: String) = Txt(text, Modifier.padding(start = 4.dp), size = 13.sp, weight = FontWeight.Medium, color = Lw.Text2)

@Composable
internal fun TextPrompt(title: String, initial: String, onDismiss: () -> Unit, saveLabel: String = title, placeholder: String? = null, maxLength: Int = 64, onSave: (String) -> Unit) {
    // Opens focused with the current text selected: type to replace, Done (or the button) to save.
    var v by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length))) }
    val save = { if (v.text.isNotBlank()) onSave(v.text.trim()) }
    LwAlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(title) },
        text = {
            LwField(
                v, { v = it.copy(text = it.text.take(maxLength)) }, Modifier.fillMaxWidth().autoFocus().testTag("prompt-field"),
                placeholder = placeholder?.let { p -> { Txt(p, size = 16.sp, color = Lw.Text3) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { save() }),
            )
        },
        confirmButton = { ModalAction(saveLabel, save, Modifier.testTag("prompt-save"), enabled = v.text.isNotBlank()) },
    )
}

/** A segmented switch: a glass track, and a pill in the page tone that slides to the selected segment. */
@Composable
internal fun TabSwitch(labels: List<String>, selected: Int, tag: String = "bunker-tab", onSelect: (Int) -> Unit) {
    val tone = LocalTone.current
    val at = animateFloatAsState(selected.toFloat(), tween(280, easing = Motion.Pop), label = "tab") // read at placement: the slide never recomposes
    Box(Modifier.fillMaxWidth().glass(LwShape.Pill, GlassLevel.Thin).padding(4.dp)) {
        Box(
            Modifier.matchParentSize().layout { m, c ->
                val w = c.maxWidth / labels.size
                val p = m.measure(Constraints.fixed(w, c.maxHeight))
                layout(c.maxWidth, c.maxHeight) { p.placeWithLayer(IntOffset.Zero) { translationX = at.value * w } }
            }.litFill { tone.base },
        )
        Row {
            labels.forEachIndexed { i, label ->
                Box(Modifier.weight(1f).height(36.dp).clip(LwShape.Pill).clickable { onSelect(i) }.testTag("$tag-$i"), contentAlignment = Alignment.Center) {
                    Txt(label, size = 14.sp, weight = FontWeight.SemiBold, color = if (i == selected) Lw.Text else Lw.Text2, maxLines = 1)
                }
            }
        }
    }
}
