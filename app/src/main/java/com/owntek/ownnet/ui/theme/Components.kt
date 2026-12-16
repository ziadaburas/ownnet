package com.owntek.ownnet.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * بطاقة رئيسية فاخرة بتدرج برقندي عميق إلى رمادي فحمي وإطار فضي-برقندي مصقول.
 */
@Composable
fun BurgundyHeroCard(
    modifier: Modifier = Modifier,
    active: Boolean = true,
    cornerRadius: Dp = 18.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val gradient = if (active) {
        Brush.linearGradient(
            colors = listOf(
                Color(0xFF4A0E1B),
                Color(0xFF28141A),
                OwnNetColors.CharcoalSurface
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                OwnNetColors.CharcoalSurfaceElevated,
                OwnNetColors.CharcoalSurface
            )
        )
    }
    val borderColor = if (active) OwnNetColors.BurgundyBorder else OwnNetColors.CharcoalBorder

    Surface(
        modifier = modifier,
        shape = shape,
        color = Color.Transparent,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 4.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(gradient)
                .padding(14.dp),
            content = content
        )
    }
}

/**
 * بطاقة كلاسيكية بالرمادي الداكن مع حدود فضية دقيقة مريحة للعين.
 */
@Composable
fun ClassicCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    highlighted: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(cornerRadius),
        color = if (highlighted) OwnNetColors.CharcoalSurfaceElevated else OwnNetColors.CharcoalSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) OwnNetColors.BurgundyBorder else OwnNetColors.CharcoalBorder.copy(alpha = 0.75f)
        ),
        shadowElevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content
        )
    }
}

/**
 * شارة حالة كلاسيكية مع نقطة متوهجة (للحالات: نشط / متوقف / مفعّل / مقيّد).
 */
@Composable
fun ClassicStatusPill(
    text: String,
    accent: Color,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    val bg = if (active) accent.copy(alpha = 0.16f) else OwnNetColors.CharcoalSurfaceVariant
    val border = if (active) accent.copy(alpha = 0.45f) else OwnNetColors.CharcoalBorder
    val fg = if (active) accent else OwnNetColors.SilverMuted

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = bg,
        border = BorderStroke(1.dp, border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(fg)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = fg,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/**
 * أيقونة داخل إطار معدني برقندي/رمادي كلاسيكي لعناوين البطاقات.
 */
@Composable
fun ClassicIconBadge(
    icon: ImageVector,
    active: Boolean = true,
    size: Dp = 40.dp,
    tint: Color = if (active) OwnNetColors.SilverBright else OwnNetColors.SilverMuted
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (active) OwnNetColors.BurgundyPrimary.copy(alpha = 0.45f) else OwnNetColors.CharcoalSurfaceVariant,
        border = BorderStroke(
            1.dp,
            if (active) OwnNetColors.BurgundyBright.copy(alpha = 0.55f) else OwnNetColors.CharcoalBorder
        ),
        modifier = Modifier.size(size)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(size * 0.52f)
            )
        }
    }
}

/**
 * ألوان موحّدة لمفاتيح التبديل (Switch) بتناسق البرقندي والفضي والرمادي.
 */
@Composable
fun ownNetSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = OwnNetColors.SilverBright,
    checkedTrackColor = OwnNetColors.BurgundyPrimary,
    checkedBorderColor = OwnNetColors.BurgundyBright,
    uncheckedThumbColor = OwnNetColors.SilverMuted,
    uncheckedTrackColor = OwnNetColors.CharcoalSurfaceVariant,
    uncheckedBorderColor = OwnNetColors.CharcoalBorder
)
