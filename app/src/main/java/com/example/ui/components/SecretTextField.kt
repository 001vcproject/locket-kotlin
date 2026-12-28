package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocketMotion
import com.example.ui.theme.VazirmatnFamily

/**
 * H-07: the one way secret text is entered — password keyboard, autocorrect
 * off, masked by default with an explicit reveal toggle. Callers must hold
 * the value in `remember`, never `rememberSaveable`, so secrets are not
 * written into saved-instance-state.
 */
@Composable
fun SecretTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    colors: TextFieldColors? = null,
    keyboardType: KeyboardType = KeyboardType.Password,
    testTag: String? = null
) {
    var revealed by remember { mutableStateOf(false) }
    val animationsEnabled = LocalAnimationsEnabled.current
    val fieldModifier = if (testTag != null) modifier.testTag(testTag) else modifier
    val effectiveColors = colors ?: locketTextFieldColors()
    val trailing: @Composable () -> Unit = {
        IconButton(
            onClick = { revealed = !revealed },
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            AnimatedContent(
                targetState = revealed,
                transitionSpec = {
                    (fadeIn(LocketMotion.smoothTween(140, animationsEnabled)) + scaleIn(initialScale = 0.85f, animationSpec = LocketMotion.bouncySpring(animationsEnabled))) togetherWith
                        (fadeOut(LocketMotion.exitTween(100, animationsEnabled)) + scaleOut(targetScale = 0.85f))
                },
                label = "secret_eye_toggle"
            ) { isShown ->
                Icon(
                    if (isShown) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (isShown) "مخفی کردن" else "نمایش"
                )
            }
        }
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Text(label)
                }
            },
            singleLine = true,
            shape = LocketFieldShape,
            colors = effectiveColors,
            textStyle = MaterialTheme.typography.titleSmall.copy(
                fontFamily = VazirmatnFamily,
                fontFeatureSettings = "tnum",
                textDirection = TextDirection.Ltr
            ),
            visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false),
            trailingIcon = trailing,
            modifier = fieldModifier
        )
    }
}
