package com.example.ui.components

import android.app.Activity
import android.os.Build
import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.BuildConfig
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.core.util.Money
import com.example.core.util.PersianFormat
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketMotion


/**
 * Exact Jalali Date Picker Dialog.
 * Weekday columns strictly run Saturday (ش) through Friday (ج) in RTL order.
 */
@Composable
fun JalaliDatePickerDialog(
    initialDate: JalaliDate,
    onDismiss: () -> Unit,
    onConfirm: (JalaliDate) -> Unit
) {
    var displayYear by remember { mutableIntStateOf(initialDate.year) }
    var displayMonth by remember { mutableIntStateOf(initialDate.month) }
    var slideForward by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf(initialDate) }
    val today = remember { JalaliCalendar.today() }
    val animsOn = com.example.ui.theme.LocalAnimationsEnabled.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        GlassCard(
            elevated = true,
            shape = RoundedCornerShape(30.dp),
            padding = 18.dp,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth()
                // Landscape / large font scale: cap the height and scroll
                // instead of pushing the confirm row off-screen.
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = {
                    slideForward = false
                    val prev = JalaliCalendar.addMonths(JalaliDate(displayYear, displayMonth, 1), -1)
                    displayYear = prev.year
                    displayMonth = prev.month
                }) {
                    Icon(
                        Icons.Rounded.KeyboardArrowRight, // H-11: prev month in RTL points right (non-mirrored)
                        contentDescription = "ماه قبل"
                    )
                }
                AnimatedContent(
                    targetState = displayYear to displayMonth,
                    transitionSpec = {
                        fadeIn(LocketMotion.smoothTween(160, animsOn)) togetherWith
                            fadeOut(LocketMotion.exitTween(100, animsOn))
                    },
                    label = "jalali_month_title"
                ) { (y, m) ->
                    Text(
                        text = "${JalaliCalendar.monthName(m)} ${PersianFormat.toPersianDigits(y.toString())}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(onClick = {
                    slideForward = true
                    val next = JalaliCalendar.addMonths(JalaliDate(displayYear, displayMonth, 1), 1)
                    displayYear = next.year
                    displayMonth = next.month
                }) {
                    Icon(
                        Icons.Rounded.KeyboardArrowLeft, // H-11: next month in RTL points left (non-mirrored)
                        contentDescription = "ماه بعد"
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                JalaliCalendar.WEEKDAY_NAMES_SHORT.forEachIndexed { idx, dayName ->
                    Text(
                        text = dayName,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (idx == 6) MaterialTheme.colorScheme.error.copy(alpha = 0.85f)
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            AnimatedContent(
                targetState = displayYear to displayMonth,
                transitionSpec = {
                    val dir = if (slideForward) -1 else 1
                    val spec = LocketMotion.smoothTween<androidx.compose.ui.unit.IntOffset>(200, animsOn)
                    ((fadeIn(LocketMotion.smoothTween(180, animsOn)) +
                        slideInHorizontally(animationSpec = spec) { dir * it / 4 }) togetherWith
                        (fadeOut(LocketMotion.exitTween(120, animsOn)) +
                            slideOutHorizontally(animationSpec = LocketMotion.exitTween(120, animsOn)) { -dir * it / 4 }))
                        .using(SizeTransform(clip = false))
                },
                label = "jalali_month_slide"
            ) { (y, m) ->
                val cells = remember(y, m) { JalaliCalendar.buildMonthGrid(y, m) }
                Column {
                    cells.chunked(7).forEach { week ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            week.forEachIndexed { dayCol, date ->
                                if (date == null) {
                                    Spacer(modifier = Modifier.weight(1f).height(48.dp))
                                } else {
                                    val isSelected = date == selected
                                    val isToday = date == today
                                    val circleScaleState = animateFloatAsState(
                                        targetValue = if (isSelected) 1f else 0.92f,
                                        animationSpec = LocketMotion.snappySpring(animsOn),
                                        label = "jalali_day_scale"
                                    )
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .clip(CircleShape)
                                            .semantics(mergeDescendants = true) {
                                                contentDescription = date.formatLong() +
                                                    if (isToday) "، امروز" else ""
                                            }
                                            .selectable(
                                                selected = isSelected,
                                                role = Role.Button,
                                                onClick = { selected = date }
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(38.dp)
                                                .graphicsLayer {
                                                    val s = circleScaleState.value
                                                    scaleX = s
                                                    scaleY = s
                                                }
                                                .clip(CircleShape)
                                                .background(
                                                    when {
                                                        isSelected -> MaterialTheme.colorScheme.primary
                                                        isToday -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                                        else -> Color.Transparent
                                                    }
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = PersianFormat.toPersianDigits(date.day.toString()),
                                                color = when {
                                                    isSelected -> MaterialTheme.colorScheme.onPrimary
                                                    dayCol == 6 -> MaterialTheme.colorScheme.error.copy(alpha = 0.9f)
                                                    else -> MaterialTheme.colorScheme.onSurface
                                                },
                                                fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
                                                fontSize = 13.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                TextButton(
                    onClick = {
                        val currentYm = displayYear * 12 + displayMonth
                        val todayYm = today.year * 12 + today.month
                        slideForward = todayYm >= currentYm
                        displayYear = today.year
                        displayMonth = today.month
                        selected = today
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("امروز") }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text("انصراف") }
                Button(
                    onClick = { onConfirm(selected) },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("jalali_picker_confirm")
                ) { Text("تأیید") }
            }
        }
    }
}
