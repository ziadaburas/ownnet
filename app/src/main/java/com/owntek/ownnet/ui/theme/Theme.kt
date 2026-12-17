package com.owntek.ownnet.ui.theme

import android.app.Activity
import android.content.res.AssetManager
import android.view.View
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * الهوية البصرية الكلاسيكية لتطبيق OwnNet:
 * برقندي ملكي (Burgundy) + رمادي فحمي داكن مريح للعين (Dark Charcoal) + فضي معدني مصقول (Metallic Silver).
 */
object OwnNetColors {
    // درجات الرمادي الداكن (مريحة للعين بدون سواد قاسٍ)
    val CharcoalBg = Color(0xFF111216)
    val CharcoalSurface = Color(0xFF181A20)
    val CharcoalSurfaceElevated = Color(0xFF20232B)
    val CharcoalSurfaceVariant = Color(0xFF262A34)
    val CharcoalBorder = Color(0xFF343946)
    val CharcoalHairline = Color(0xFF2A2E39)

    // درجات البرقندي الملكي (الهوية الأساسية المطابقة لأيقونة OwnNet مع تباين مريح للقراءة)
    val BurgundyDeep = Color(0xFF420B16)
    val BurgundyRich = Color(0xFF6B1426)
    val BurgundyPrimary = Color(0xFF9E1F3A)
    val BurgundyAccent = Color(0xFFBE3452)
    val BurgundyBright = Color(0xFFD6506C)
    val BurgundyContainer = Color(0xFF38131D)
    val BurgundyBorder = Color(0xFF7A2438)
    val OnBurgundyContainer = Color(0xFFF6DCE2)

    // درجات الفضي المعدني المصقول
    val SilverBright = Color(0xFFECEEF2)
    val SilverMetallic = Color(0xFFC8CDD6)
    val SilverMuted = Color(0xFF9198A6)
    val SilverSubtle = Color(0xFF6B7280)
    val SilverContainer = Color(0xFF2B303A)

    // ألوان وظيفية متناغمة ومريحة على الرمادي الداكن
    val EmeraldActive = Color(0xFF4CAF7D)
    val SteelWifi = Color(0xFF5D9CE6)
    val AmberGold = Color(0xFFE09F3E)
    val CrimsonError = Color(0xFFE25565)
    val PlumUpload = Color(0xFFC45B84)
}

private val OwnNetColorScheme = darkColorScheme(
    primary = OwnNetColors.BurgundyAccent,
    onPrimary = OwnNetColors.SilverBright,
    primaryContainer = OwnNetColors.BurgundyContainer,
    onPrimaryContainer = OwnNetColors.OnBurgundyContainer,

    secondary = OwnNetColors.SilverMetallic,
    onSecondary = OwnNetColors.CharcoalBg,
    secondaryContainer = OwnNetColors.SilverContainer,
    onSecondaryContainer = OwnNetColors.SilverBright,

    tertiary = OwnNetColors.AmberGold,
    onTertiary = OwnNetColors.CharcoalBg,
    tertiaryContainer = Color(0xFF362A18),
    onTertiaryContainer = Color(0xFFF5D8A8),

    background = OwnNetColors.CharcoalBg,
    onBackground = OwnNetColors.SilverBright,

    surface = OwnNetColors.CharcoalSurface,
    onSurface = OwnNetColors.SilverBright,
    surfaceVariant = OwnNetColors.CharcoalSurfaceVariant,
    onSurfaceVariant = OwnNetColors.SilverMuted,
    surfaceContainerLowest = OwnNetColors.CharcoalBg,
    surfaceContainerLow = OwnNetColors.CharcoalSurface,
    surfaceContainer = OwnNetColors.CharcoalSurfaceElevated,
    surfaceContainerHigh = OwnNetColors.CharcoalSurfaceVariant,
    surfaceContainerHighest = Color(0xFF2F3440),

    outline = OwnNetColors.CharcoalBorder,
    outlineVariant = OwnNetColors.CharcoalHairline,

    error = OwnNetColors.CrimsonError,
    onError = OwnNetColors.SilverBright,
    errorContainer = Color(0xFF3D141B),
    onErrorContainer = Color(0xFFFFCFD5)
)

private val OwnNetShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

private fun buildOwnNetFontFamily(assetManager: AssetManager): FontFamily = FontFamily(
    Font(path = "fonts/font_ownnet.otf", assetManager = assetManager, weight = FontWeight.Normal),
    Font(path = "fonts/font_ownnet.otf", assetManager = assetManager, weight = FontWeight.Medium),
    Font(path = "fonts/font_ownnet.otf", assetManager = assetManager, weight = FontWeight.SemiBold),
    Font(path = "fonts/font_ownnet.otf", assetManager = assetManager, weight = FontWeight.Bold),
    Font(path = "fonts/font_ownnet.otf", assetManager = assetManager, weight = FontWeight.ExtraBold)
)

private fun buildOwnNetTypography(fontFamily: FontFamily): Typography = Typography(
    displayLarge = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Bold, fontSize = 44.sp, lineHeight = 52.sp, textDirection = TextDirection.Rtl),
    displayMedium = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Bold, fontSize = 36.sp, lineHeight = 44.sp, textDirection = TextDirection.Rtl),
    displaySmall = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 40.sp, textDirection = TextDirection.Rtl),
    headlineLarge = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.25).sp, textDirection = TextDirection.Rtl),
    headlineMedium = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp, textDirection = TextDirection.Rtl),
    headlineSmall = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp, textDirection = TextDirection.Rtl),
    titleLarge = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 25.sp, textDirection = TextDirection.Rtl),
    titleMedium = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, textDirection = TextDirection.Rtl),
    titleSmall = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, textDirection = TextDirection.Rtl),
    bodyLarge = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp, textDirection = TextDirection.Rtl),
    bodyMedium = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, textDirection = TextDirection.Rtl),
    bodySmall = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 17.sp, textDirection = TextDirection.Rtl),
    labelLarge = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp, textDirection = TextDirection.Rtl),
    labelMedium = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, textDirection = TextDirection.Rtl),
    labelSmall = TextStyle(fontFamily = fontFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp, textDirection = TextDirection.Rtl)
)

@Composable
fun OwnNetTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val typography = remember(context) {
        buildOwnNetTypography(buildOwnNetFontFamily(context.assets))
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            view.layoutDirection = View.LAYOUT_DIRECTION_RTL
            val window = (view.context as? Activity)?.window
            if (window != null) {
                window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
                @Suppress("DEPRECATION")
                window.statusBarColor = OwnNetColors.BurgundyDeep.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = OwnNetColors.CharcoalSurface.toArgb()
                val insetsController = WindowCompat.getInsetsController(window, view)
                insetsController.isAppearanceLightStatusBars = false
                insetsController.isAppearanceLightNavigationBars = false
            }
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(
            colorScheme = OwnNetColorScheme,
            shapes = OwnNetShapes,
            typography = typography,
            content = content
        )
    }
}
