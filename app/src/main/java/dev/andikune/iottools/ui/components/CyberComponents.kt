package dev.andikune.iottools.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import dev.andikune.iottools.R
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.andikune.iottools.ui.theme.*

/**
 * Modern Studio Card with refined border and soft elevation.
 */
@Composable
fun CyberCard(
    modifier: Modifier = Modifier,
    borderColor: Color = SlateBorder,
    glow: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (glow) PrimaryIndigoLight.copy(alpha = 0.5f) else borderColor,
                shape = RoundedCornerShape(16.dp)
            ),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = SlateElevated
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            content = content
        )
    }
}

/**
 * Modern Studio Section Header with status badge.
 */
@Composable
fun CyberTerminalHeader(
    title: String,
    subtitle: String? = null,
    statusText: String = "ACTIVE",
    statusColor: Color = AccentEmerald
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                fontWeight = FontWeight.Bold
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
        }

        // Status Badge Pill
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(statusColor.copy(alpha = 0.12f))
                .border(1.dp, statusColor.copy(alpha = 0.3f), RoundedCornerShape(20.dp))
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = statusColor,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/**
 * Matte action-button palette. Each label gets its own stable word-color
 * combination; spaces and punctuation stay attached to their words.
 */
private fun actionWordColor(seed: Int, wordIndex: Int): Color {
    // Normalize the text hash before converting to Float. Multiplying an arbitrary
    // Int hash by a Float first loses precision and can collapse distinct word hues.
    val baseHue = Math.floorMod(seed, 360).toFloat()
    val hue = (baseHue + wordIndex * 137.508f) % 360f
    return Color.hsv(hue, 0.56f, 0.88f)
}

private val ActionButtonFont = FontFamily(
    Font(R.font.titan_one, weight = FontWeight.Bold)
)

/**
 * Every complete word receives its own matte multi-color blend.
 * The gradient is scoped to the word span, never to individual letters.
 */
@Composable
private fun ActionButtonLabel(text: String, enabled: Boolean, bold: Boolean) {
    val seed = text.hashCode() and Int.MAX_VALUE
    val styled = buildAnnotatedString {
        val words = Regex("\\S+").findAll(text).toList()
        var cursor = 0
        words.forEachIndexed { index, match ->
            if (match.range.first > cursor) append(text.substring(cursor, match.range.first))
            val wordColor = actionWordColor(seed, index)
            val wordBrush = Brush.horizontalGradient(
                colors = listOf(
                    wordColor,
                    actionWordColor(seed, index + 1),
                    actionWordColor(seed, index + 2)
                )
            )
            val wordStyle = if (words.size == 1) {
                SpanStyle(
                    brush = if (enabled) wordBrush else Brush.horizontalGradient(listOf(TextMuted, TextMuted)),
                    fontFamily = ActionButtonFont,
                    fontWeight = FontWeight.Normal
                )
            } else {
                SpanStyle(
                    color = if (enabled) wordColor else TextMuted,
                    fontFamily = ActionButtonFont,
                    fontWeight = FontWeight.Normal
                )
            }
            withStyle(wordStyle) {
                append(match.value)
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) append(text.substring(cursor))
    }
    Text(
        text = styled,
        style = MaterialTheme.typography.labelLarge.copy(fontFamily = ActionButtonFont),
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.1.sp
    )
}

/**
 * Matte white action button with individually colored words.
 */
@Composable
fun CyberButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = PrimaryIndigo,
    textColor: Color = Color.White,
    enabled: Boolean = true
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFFF5F5F0),
            contentColor = Color(0xFF347FC1),
            disabledContainerColor = Color(0xFFE4E4DF),
            disabledContentColor = TextMuted
        ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
        modifier = modifier.height(50.dp).fillMaxWidth()
    ) {
        ActionButtonLabel(text = text, enabled = enabled, bold = true)
    }
}

/**
 * Shared action button for screens that previously used Material buttons directly.
 * Keeps the rounded matte surface and applies the per-word label treatment.
 */
@Composable
fun CyberActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 48.dp,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFFF5F5F0),
            contentColor = Color(0xFF347FC1),
            disabledContainerColor = Color(0xFFE4E4DF),
            disabledContentColor = TextMuted
        ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        modifier = modifier.heightIn(min = height)
    ) {
        if (leadingIcon != null) {
            CompositionLocalProvider(LocalContentColor provides Color(0xFF347FC1)) {
                leadingIcon()
            }
            Spacer(Modifier.width(7.dp))
        }
        ActionButtonLabel(text = text, enabled = enabled, bold = true)
    }
}

/**
 * Secondary matte action button; retains its original dimensions and shape.
 */
@Composable
fun CyberSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = PrimaryIndigoLight
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFFF5F5F0),
            contentColor = Color(0xFF347FC1)
        ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
        modifier = modifier.height(46.dp).fillMaxWidth()
    ) {
        ActionButtonLabel(text = text, enabled = true, bold = false)
    }
}

/**
 * Modern Text Field with comfortable padding and floating style.
 */
@Composable
fun CyberTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    trailingIcon: @Composable (() -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, style = MaterialTheme.typography.bodyMedium, color = TextSecondary) },
        placeholder = { Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = TextMuted) },
        singleLine = singleLine,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        trailingIcon = trailingIcon,
        shape = RoundedCornerShape(12.dp),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextPrimary),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryIndigo,
            unfocusedBorderColor = SlateBorder,
            focusedContainerColor = SlateSurface,
            unfocusedContainerColor = SlateSurface,
            cursorColor = PrimaryIndigo
        ),
        modifier = modifier.fillMaxWidth()
    )
}

/**
 * Modern Toggle Row with clean Switch and status tag.
 */
@Composable
fun CyberToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    accentColor: Color = PrimaryIndigo
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (checked) TextPrimary else TextSecondary,
                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (checked) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(AccentEmeraldSoft)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("AKTIF", style = MaterialTheme.typography.labelSmall, color = AccentEmerald, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = TextMuted,
                fontSize = 12.sp
            )
        }

        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = accentColor,
                uncheckedThumbColor = TextMuted,
                uncheckedTrackColor = SlateSurface,
                uncheckedBorderColor = SlateBorder
            )
        )
    }
}

/**
 * Modern Code Box with clean dark editor styling and one-click copy.
 */
@Composable
fun CyberCodeBox(
    code: String,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 220.dp
) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, SlateBorder, RoundedCornerShape(12.dp))
            .background(SlateCanvas, RoundedCornerShape(12.dp))
            .padding(14.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(AccentRose.copy(alpha = 0.8f)))
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(AccentAmber.copy(alpha = 0.8f)))
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(AccentEmerald.copy(alpha = 0.8f)))
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Source Code & Config",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                }

                IconButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Code", code))
                        copied = true
                        Toast.makeText(context, "Kode disalin!", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = "Copy Code",
                        tint = if (copied) AccentEmerald else PrimaryIndigoLight,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = code,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = JetBrainsMono,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                ),
                color = AccentCyan,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
