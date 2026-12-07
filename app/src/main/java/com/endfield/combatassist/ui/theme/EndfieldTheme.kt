package com.endfield.combatassist.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object UiColors {
    val BgMain = Color(0xFF0F1116)
    val BgBar = Color(0xFF14171F)
    val CardBg = Color(0xFF171B23)
    val CardSubtle = Color(0xFF11141B)
    val Border = Color(0xFF262C38)
    val BorderStrong = Color(0xFF363E4F)

    val Accent = Color(0xFFF5C400)
    val AccentDim = Color(0xFF332B0A)
    val Info = Color(0xFF38BDF8)
    val Ok = Color(0xFF10B981)
    val OkDim = Color(0xFF0D2B22)
    val Danger = Color(0xFFEF4444)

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
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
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
                }
                if (!rightText.isNullOrBlank()) {
                    Text(
                        text = rightText,
                        color = UiColors.TextSecondary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            content()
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
