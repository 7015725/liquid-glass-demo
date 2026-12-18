package com.flowglass.demo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults

/**
 * Flat-theme text field dispatcher. The editors keep plain `String` state everywhere; Miuix's
 * canonical field is state-based (`TextFieldState`), so the shared adapter mirrors the caller's
 * String into a field state and pushes edits back (including cursor placement for programmatic
 * writes such as variable insertion or draft restore). COUI renders the ColorOS matte field with
 * the same contract; GLASS callers keep their own BasicTextField branches.
 */
@Composable
internal fun ThemedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    placeholder: String? = null,
    textStyle: TextStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field),
    containerColor: Color = C.Field,
    focusBorderColor: Color = C.Primary,
    insideMargin: DpSize = DpSize(16.dp, 16.dp),
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onDone: (() -> Unit)? = null,
    inputTransformation: InputTransformation? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    initialSelection: TextRange = TextRange.Zero,
    stateKey: Any? = Unit,
) {
    // A new key starts a fresh field session, for example when the rename dialog opens for
    // another command and must select that command's title again.
    val state = key(stateKey) { rememberTextFieldState(value, initialSelection) }
    val currentValue by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    LaunchedEffect(value) {
        if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value)
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { text ->
            if (text != currentValue) currentOnValueChange(text)
        }
    }
    when (AppStyle.current) {
        UiStyle.MIUIX -> MiuixTextFieldStateImpl(
            state = state,
            modifier = modifier,
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            placeholder = placeholder,
            textStyle = textStyle,
            containerColor = containerColor,
            focusBorderColor = focusBorderColor,
            insideMargin = insideMargin,
            keyboardOptions = keyboardOptions,
            onDone = onDone,
            inputTransformation = inputTransformation,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
        )
        UiStyle.COUI -> CouiTextField(
            state = state,
            modifier = modifier,
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            placeholder = placeholder,
            textStyle = textStyle,
            containerColor = containerColor,
            focusBorderColor = focusBorderColor,
            insideMargin = insideMargin,
            keyboardOptions = keyboardOptions,
            onDone = onDone,
            inputTransformation = inputTransformation,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
        )
        UiStyle.GLASS -> CouiTextField(
            state = state,
            modifier = modifier,
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            placeholder = placeholder,
            textStyle = textStyle,
            containerColor = containerColor,
            focusBorderColor = focusBorderColor,
            insideMargin = insideMargin,
            keyboardOptions = keyboardOptions,
            onDone = onDone,
            inputTransformation = inputTransformation,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
        )
    }
}

/**
 * Renders a caller-owned [TextFieldState]. Use this when the caller needs the caret position,
 * for example to insert a variable token at the cursor.
 */
@Composable
internal fun ThemedTextField(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    placeholder: String? = null,
    textStyle: TextStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field),
    containerColor: Color = C.Field,
    focusBorderColor: Color = C.Primary,
    insideMargin: DpSize = DpSize(16.dp, 16.dp),
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onDone: (() -> Unit)? = null,
    inputTransformation: InputTransformation? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
) {
    when (AppStyle.current) {
        UiStyle.MIUIX -> MiuixTextFieldStateImpl(
            state = state,
            modifier = modifier,
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            placeholder = placeholder,
            textStyle = textStyle,
            containerColor = containerColor,
            focusBorderColor = focusBorderColor,
            insideMargin = insideMargin,
            keyboardOptions = keyboardOptions,
            onDone = onDone,
            inputTransformation = inputTransformation,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
        )
        UiStyle.COUI, UiStyle.GLASS -> CouiTextField(
            state = state,
            modifier = modifier,
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            placeholder = placeholder,
            textStyle = textStyle,
            containerColor = containerColor,
            focusBorderColor = focusBorderColor,
            insideMargin = insideMargin,
            keyboardOptions = keyboardOptions,
            onDone = onDone,
            inputTransformation = inputTransformation,
            leadingIcon = leadingIcon,
            trailingIcon = trailingIcon,
        )
    }
}

@Composable
private fun MiuixTextFieldStateImpl(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    placeholder: String? = null,
    textStyle: TextStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field),
    containerColor: Color = C.Field,
    focusBorderColor: Color = C.Primary,
    insideMargin: DpSize = DpSize(16.dp, 16.dp),
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onDone: (() -> Unit)? = null,
    inputTransformation: InputTransformation? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
) {
    // Miuix's TextFieldChrome drops insideMargin.width on whichever side has an icon slot and
    // places the slot directly inside an unspaced Row, so wrap icon slots with outer + inner spacing.
    val paddedLeading: (@Composable () -> Unit)? = leadingIcon?.let { icon ->
        {
            Box(
                Modifier.padding(start = insideMargin.width, end = 8.dp),
                contentAlignment = Alignment.Center,
            ) { icon() }
        }
    }
    val paddedTrailing: (@Composable () -> Unit)? = trailingIcon?.let { icon ->
        @Composable {
            Box(
                Modifier.padding(start = 8.dp, end = (insideMargin.width - 4.dp).coerceAtLeast(0.dp)),
                contentAlignment = Alignment.Center,
            ) { icon() }
        }
    }
    TextField(
        state = state,
        modifier = modifier,
        insideMargin = insideMargin,
        colors = TextFieldDefaults.textFieldColors(
            backgroundColor = containerColor,
            labelColor = C.Muted,
            borderColor = focusBorderColor,
        ),
        cornerRadius = Corners.Md,
        label = placeholder.orEmpty(),
        useLabelAsPlaceholder = placeholder != null,
        enabled = enabled,
        leadingIcon = paddedLeading,
        trailingIcon = paddedTrailing,
        textStyle = textStyle,
        keyboardOptions = keyboardOptions,
        inputTransformation = inputTransformation,
        onKeyboardAction = onDone?.let { done ->
            object : KeyboardActionHandler {
                override fun onKeyboardAction(performDefaultAction: () -> Unit) {
                    done()
                    performDefaultAction()
                }
            }
        },
        lineLimits = if (singleLine) {
            TextFieldLineLimits.SingleLine
        } else {
            TextFieldLineLimits.MultiLine(minHeightInLines = minLines, maxHeightInLines = maxLines)
        },
    )
}

/** Accepts digits only, capped at [max]. Mirrors the glass numeric fields' input filter. */
internal fun digitsOnly(max: Int): InputTransformation = object : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val raw = asCharSequence().toString()
        val filtered = raw.filter(Char::isDigit).take(max)
        if (filtered != raw) replace(0, length, filtered)
    }
}

/** Hard length cap, mirroring the glass fields that call `take(n)` in onValueChange. */
internal fun truncated(max: Int): InputTransformation = object : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (length > max) replace(max, length, "")
    }
}
