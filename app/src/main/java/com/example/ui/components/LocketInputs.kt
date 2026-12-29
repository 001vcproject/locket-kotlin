package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.animateFloatAsState
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily

/** Shared rounded glass field shape across Locket forms. */
val LocketFieldShape: Shape = RoundedCornerShape(16.dp)

/**
 * Formats an integer Toman amount into a short, readable Persian magnitude hint
 * (e.g. `2_500_000` -> `۲ میلیون و ۵۰۰ هزار تومان`) so users immediately catch
 * a missing or extra zero while typing.
 */
fun formatTomanMagnitudeFa(toman: Long): String {
    if (toman <= 0L) return ""
    val abs = kotlin.math.abs(toman)
    val billions = abs / 1_000_000_000L
    val millions = (abs % 1_000_000_000L) / 1_000_000L
    val thousands = (abs % 1_000_000L) / 1_000L
    val ones = abs % 1_000L

    val parts = ArrayList<String>(4)
    if (billions > 0L) parts.add("${PersianFormat.formatInteger(billions)} میلیارد")
    if (millions > 0L) parts.add("${PersianFormat.formatInteger(millions)} میلیون")
    if (thousands > 0L) parts.add("${PersianFormat.formatInteger(thousands)} هزار")
    if (ones > 0L && billions == 0L) parts.add(PersianFormat.formatInteger(ones))
    return "${parts.joinToString(" و ")} تومان"
}

/**
 * VisualTransformation that renders integer digit input with Persian digits and
 * thousands separators (٬) while keeping an exact, bidirectional OffsetMapping
 * so cursor movement and mid-string edits never jump.
 *
 * Non-digit invalid input is passed through unchanged as Persian/Latin text so
 * users can still see and correct invalid characters.
 */
class TomanGroupingVisualTransformation(
    private val groupSeparator: Char = '٬'
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.isEmpty()) {
            return TransformedText(text, OffsetMapping.Identity)
        }
        val normalizedLatin = PersianFormat.toLatinDigits(raw)
        if (!normalizedLatin.all { it.isDigit() }) {
            return TransformedText(text, OffsetMapping.Identity)
        }

        val len = normalizedLatin.length
        val out = StringBuilder(len + (len / 3))
        val origToTrans = IntArray(len + 1)
        val transToOrigList = ArrayList<Int>(len + (len / 3) + 1)

        for (i in 0 until len) {
            origToTrans[i] = out.length
            val ch = normalizedLatin[i]
            out.append(('۰' + (ch - '0')))
            transToOrigList.add(i)
            val remaining = len - 1 - i
            if (remaining > 0 && remaining % 3 == 0) {
                out.append(groupSeparator)
                transToOrigList.add(i + 1)
            }
        }
        origToTrans[len] = out.length
        transToOrigList.add(len)

        val transToOrig = transToOrigList.toIntArray()
        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                val safe = offset.coerceIn(0, len)
                return origToTrans[safe]
            }

            override fun transformedToOriginal(offset: Int): Int {
                val safe = offset.coerceIn(0, transToOrig.lastIndex)
                return transToOrig[safe]
            }
        }
        return TransformedText(AnnotatedString(out.toString()), mapping)
    }
}

/** Animated inline helper or error caption beneath Locket input fields. */
@Composable
private fun FieldFeedbackCaption(
    errorText: String?,
    helperText: String?,
    modifier: Modifier = Modifier
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val hasError = !errorText.isNullOrBlank()
    val message = if (hasError) errorText else helperText
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
        enter = fadeIn(LocketMotion.smoothTween(150, animationsEnabled)) + expandVertically(LocketMotion.fluidSpring(animationsEnabled)),
        exit = fadeOut(LocketMotion.exitTween(100, animationsEnabled)) + shrinkVertically(LocketMotion.fluidSpring(animationsEnabled)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (hasError) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = message.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = if (hasError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Polished RTL frosted-glass text field with animated clear action,
 * consistent corner radius, WCAG AA colors, and animated error/helper text.
 */
@Composable
fun LocketTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    leadingIcon: ImageVector? = null,
    helperText: String? = null,
    errorText: String? = null,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    showClearButton: Boolean = singleLine,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    testTag: String? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val animationsEnabled = LocalAnimationsEnabled.current
    val fieldMod = if (testTag != null) Modifier.fillMaxWidth().testTag(testTag) else Modifier.fillMaxWidth()

    Column(modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            placeholder = placeholder?.let { p -> { Text(p, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)) } },
            leadingIcon = leadingIcon?.let { ic ->
                {
                    Icon(
                        imageVector = ic,
                        contentDescription = null,
                        tint = if (errorText != null) MaterialTheme.colorScheme.error
                        else if (focused) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            },
            trailingIcon = if (showClearButton && enabled) {
                {
                    AnimatedVisibility(
                        visible = value.isNotEmpty() && focused,
                        enter = fadeIn(LocketMotion.smoothTween(120, animationsEnabled)) + scaleIn(LocketMotion.bouncySpring(animationsEnabled)),
                        exit = fadeOut(LocketMotion.exitTween(100, animationsEnabled)) + scaleOut(LocketMotion.exitTween(100, animationsEnabled))
                    ) {
                        IconButton(onClick = { onValueChange("") }) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = "پاک کردن $label",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else null,
            enabled = enabled,
            isError = !errorText.isNullOrBlank(),
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            shape = LocketFieldShape,
            colors = locketTextFieldColors(),
            interactionSource = interactionSource,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            modifier = fieldMod
        )
        FieldFeedbackCaption(errorText = errorText, helperText = helperText)
    }
}

/**
 * Effortless integer Toman input field:
 * - Accepts Persian, Arabic-Indic, and Latin digits
 * - Displays live thousands-separated Persian digits with exact cursor mapping
 * - Preserves invalid text untouched so users can spot & fix mistakes
 * - Shows a live Persian magnitude readout ("۲ میلیون و ۵۰۰ هزار تومان")
 * - Optional quick-fill preset chips (e.g. remaining balance)
 */
@Composable
fun LocketAmountField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    errorText: String? = null,
    helperText: String? = null,
    enabled: Boolean = true,
    quickPresetsToman: List<Pair<String, Long>> = emptyList(),
    imeAction: ImeAction = ImeAction.Next,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    testTag: String? = null
) {
    val parsedToman = remember(value) { Money.parseTomanInput(value) }
    val magnitudeHint = remember(parsedToman, value) {
        if (parsedToman != null && parsedToman > 0L) formatTomanMagnitudeFa(parsedToman) else null
    }
    val visualTransformation = remember { TomanGroupingVisualTransformation() }
    val fieldMod = if (testTag != null) Modifier.fillMaxWidth().testTag(testTag) else Modifier.fillMaxWidth()

    Column(modifier = modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = { next ->
                // Preserve user input without silently wiping invalid characters; only normalize separators when clean.
                onValueChange(next)
            },
            label = { Text(label) },
            placeholder = {
                Text(
                    "مثلاً ۲۵۰٬۰۰۰",
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            },
            trailingIcon = {
                Box(
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "تومان",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            enabled = enabled,
            isError = !errorText.isNullOrBlank(),
            singleLine = true,
            shape = LocketFieldShape,
            colors = locketTextFieldColors(),
            textStyle = MaterialTheme.typography.titleMedium.copy(
                fontFamily = VazirmatnFamily,
                fontFeatureSettings = "tnum",
                fontWeight = FontWeight.SemiBold,
                textDirection = TextDirection.Ltr
            ),
            visualTransformation = visualTransformation,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = imeAction,
                autoCorrectEnabled = false
            ),
            keyboardActions = keyboardActions,
            modifier = fieldMod
        )
        FieldFeedbackCaption(
            errorText = errorText,
            helperText = magnitudeHint ?: helperText
        )
        if (quickPresetsToman.isNotEmpty() && enabled) {
            FlowRow(
                modifier = Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                quickPresetsToman.forEach { (chipLabel, presetToman) ->
                    AssistChip(
                        onClick = { onValueChange(presetToman.toString()) },
                        label = {
                            Text(
                                text = chipLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}

/**
 * Strictly-LTR glass field for codes, card/check tails, Base32 secrets, URLs, emails,
 * invite codes, and usernames inside Locket's strict RTL UI.
 */
@Composable
fun LocketCodeField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    helperText: String? = null,
    errorText: String? = null,
    enabled: Boolean = true,
    digitsOnly: Boolean = false,
    maxLength: Int? = null,
    keyboardType: KeyboardType = if (digitsOnly) KeyboardType.Number else KeyboardType.Ascii,
    imeAction: ImeAction = ImeAction.Next,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    testTag: String? = null
) {
    val fieldMod = if (testTag != null) Modifier.fillMaxWidth().testTag(testTag) else Modifier.fillMaxWidth()

    Column(modifier = modifier.fillMaxWidth()) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            OutlinedTextField(
                value = value,
                onValueChange = { incoming ->
                    val normalized = if (digitsOnly) PersianFormat.toLatinDigits(incoming).filter(Char::isDigit) else incoming
                    val clipped = if (maxLength != null) normalized.take(maxLength) else normalized
                    onValueChange(clipped)
                },
                label = {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        Text(label)
                    }
                },
                placeholder = placeholder?.let { p ->
                    {
                        Text(
                            p,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                    }
                },
                enabled = enabled,
                isError = !errorText.isNullOrBlank(),
                singleLine = true,
                shape = LocketFieldShape,
                colors = locketTextFieldColors(),
                textStyle = MaterialTheme.typography.titleSmall.copy(
                    fontFamily = VazirmatnFamily,
                    fontFeatureSettings = "tnum",
                    letterSpacing = if (digitsOnly) 1.sp else 0.3.sp,
                    textDirection = TextDirection.Ltr
                ),
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType,
                    imeAction = imeAction,
                    autoCorrectEnabled = false
                ),
                keyboardActions = keyboardActions,
                modifier = fieldMod
            )
        }
        FieldFeedbackCaption(errorText = errorText, helperText = helperText)
    }
}

/**
 * Glass picker-field card for Jalali dates — replaces bare OutlinedButtons with
 * a crisp field hierarchy showing calendar icon tile, label, formatted Jalali date,
 * and relative day badge.
 */
@Composable
fun LocketDateField(
    label: String,
    date: JalaliDate,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    relativeBadge: String? = null,
    testTag: String? = null
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = LocketMotion.pressSpring(animationsEnabled),
        label = "date_field_press"
    )
    val computedBadge = relativeBadge ?: remember(date) {
        val today = JalaliCalendar.today()
        when (date) {
            today -> "امروز"
            JalaliCalendar.addDays(today, 1) -> "فردا"
            else -> null
        }
    }
    val baseMod = if (testTag != null) modifier.testTag(testTag) else modifier
    Row(
        modifier = baseMod
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(LocketFieldShape)
            .background(if (glass.isDark) Color(0xFF141A26) else Color(0xFFF9FAFC))
            .border(0.75.dp, glass.glassBorder, LocketFieldShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                role = Role.Button,
                onClick = onClick
            )
            .semantics { contentDescription = "$label: ${date.formatLong()}" }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        LocketIconTile(
            icon = Icons.Rounded.CalendarMonth,
            tint = MaterialTheme.colorScheme.primary,
            size = 38.dp,
            iconSize = 19.dp,
            cornerRadius = 11.dp
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = date.formatLong(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (computedBadge != null) {
            LocketBadgePill(computedBadge, MaterialTheme.colorScheme.primary)
        }
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowLeft, // non-mirrored RTL forward chevron
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp)
        )
    }
}

/** Glass picker-field card for 24-hour time selection with Persian digits. */
@Composable
fun LocketTimeField(
    label: String,
    hour: Int,
    minute: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String? = null
) {
    val glass = LocalLocketGlass.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (pressed) 0.985f else 1f,
        animationSpec = LocketMotion.pressSpring(animationsEnabled),
        label = "time_field_press"
    )
    val formatted = "${PersianFormat.pad2(hour)}:${PersianFormat.pad2(minute)}"
    val baseMod = if (testTag != null) modifier.testTag(testTag) else modifier
    Row(
        modifier = baseMod
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(LocketFieldShape)
            .background(if (glass.isDark) Color(0xFF141A26) else Color(0xFFF9FAFC))
            .border(0.75.dp, glass.glassBorder, LocketFieldShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                role = Role.Button,
                onClick = onClick
            )
            .semantics { contentDescription = "$label: $formatted" }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        LocketIconTile(
            icon = Icons.Rounded.Schedule,
            tint = glass.cyanText,
            size = 38.dp,
            iconSize = 19.dp,
            cornerRadius = 11.dp
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = formatted,
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowLeft, // non-mirrored RTL forward chevron
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(20.dp)
        )
    }
}
