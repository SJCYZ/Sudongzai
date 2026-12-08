package com.endfield.combatassist.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object UiColors {
    val BgMain = Color(0xFF0F1116)
    val BgBar = Color(0xFF14171F)
    val CardBg = Color(0xFF171B23)
    val BgCard = CardBg
    val CardSubtle = Color(0xFF11141B)
    val Border = Color(0xFF262C38)
    val BorderStrong = Color(0xFF363E4F)

    val Accent = Color(0xFFF5C400)
    val AccentDim = Color(0xFF332B0A)
    val Info = Color(0xFF38BDF8)
    val Ok = Color(0xFF10B981)
    val OkDim = Color(0xFF0D2B22)
    val Danger = Color(0xFFEF4444)
    val DangerDim = Color(0xFF331418)

    val TextPrimary = Color(0xFFF1F4F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
    val TextOnAccent = Color(0xFF0F1116)
}

private val CleanDarkScheme = darkColorScheme(
    primary = UiColors.Accent,
    onPrimary = UiColors.TextOnAccent,
    primaryContainer = UiColors.AccentDim,
    onPrimaryContainer = UiColors.Accent,
    secondary = UiColors.Info,
    onSecondary = UiColors.BgMain,
    tertiary = UiColors.Ok,
    background = UiColors.BgMain,
    onBackground = UiColors.TextPrimary,
    surface = UiColors.CardBg,
    onSurface = UiColors.TextPrimary,
    surfaceVariant = UiColors.CardSubtle,
    onSurfaceVariant = UiColors.TextSecondary,
    outline = UiColors.Border,
    error = UiColors.Danger,
    onError = Color.White,
)

val CardShape = RoundedCornerShape(8.dp)
val ControlShape = RoundedCornerShape(6.dp)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CleanDarkScheme,
        content = content,
    )
}

@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    rightText: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardShape,
        color = UiColors.CardBg,
        border = BorderStroke(1.dp, UiColors.Border),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(14.dp)
                            .background(UiColors.Accent),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = title,
                        color = UiColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!rightText.isNullOrBlank()) {
                    Text(
                        text = rightText,
                        color = UiColors.TextSecondary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            content()
        }
    }
}

@Composable
fun CollapsibleSectionCard(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    summaryText: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CardShape,
        color = UiColors.CardBg,
        border = BorderStroke(1.dp, UiColors.Border),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle() }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(14.dp)
                            .background(UiColors.Accent),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = title,
                        color = UiColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (!summaryText.isNullOrBlank() && !expanded) {
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = summaryText,
                            color = UiColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起" else "展开",
                    tint = UiColors.TextSecondary,
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content,
                )
            }
        }
    }
}

/**
 * Responsive container: single scrollable column in portrait, two independently scrollable columns
 * side-by-side in wide/landscape layouts (phones in landscape, tablets, emulators).
 */
@Composable
fun ResponsivePaneLayout(
    isWideOrLandscape: Boolean,
    leftContent: @Composable ColumnScope.() -> Unit,
    rightContent: @Composable ColumnScope.() -> Unit,
) {
    if (isWideOrLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = leftContent,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = rightContent,
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            leftContent()
            rightContent()
        }
    }
}

@Composable
fun MetricItem(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(ControlShape)
            .background(UiColors.CardSubtle)
            .border(1.dp, UiColors.Border, ControlShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            color = UiColors.TextMuted,
            fontSize = 11.sp,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            color = UiColors.TextPrimary,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun EnvBadge(
    label: String,
    status: String,
    ready: Boolean,
    modifier: Modifier = Modifier,
) {
    val accent = if (ready) UiColors.Ok else UiColors.TextSecondary
    val bg = if (ready) UiColors.OkDim else UiColors.CardSubtle
    Row(
        modifier = modifier
            .clip(ControlShape)
            .background(bg)
            .border(1.dp, if (ready) UiColors.Ok.copy(alpha = 0.4f) else UiColors.Border, ControlShape)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, color = UiColors.TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.width(6.dp))
        Text(text = status, color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun ReadinessPill(
    label: String,
    ready: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dotColor = if (ready) UiColors.Ok else UiColors.Accent
    val bg = if (ready) UiColors.OkDim else UiColors.AccentDim
    val borderColor = if (ready) UiColors.Ok.copy(alpha = 0.45f) else UiColors.Accent.copy(alpha = 0.55f)
    Row(
        modifier = modifier
            .clip(ControlShape)
            .background(bg)
            .border(1.dp, borderColor, ControlShape)
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            color = if (ready) UiColors.Ok else UiColors.Accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = UiColors.TextPrimary,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = UiColors.TextOnAccent,
                checkedTrackColor = UiColors.Accent,
                uncheckedThumbColor = UiColors.TextSecondary,
                uncheckedTrackColor = UiColors.CardSubtle,
                uncheckedBorderColor = UiColors.BorderStrong,
            ),
        )
    }
}

@Composable
fun OptionChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(ControlShape)
            .background(if (selected) UiColors.AccentDim else UiColors.CardSubtle)
            .border(
                width = 1.dp,
                color = if (selected) UiColors.Accent else UiColors.Border,
                shape = ControlShape,
            )
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (selected) UiColors.Accent else UiColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun StatusDot(
    ok: Boolean,
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (ok) UiColors.Ok else UiColors.Accent),
        )
        Text(
            text = text,
            color = if (ok) UiColors.TextPrimary else UiColors.TextSecondary,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
