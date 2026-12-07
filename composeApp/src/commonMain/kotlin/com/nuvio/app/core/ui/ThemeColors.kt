package com.nuvio.app.core.ui

import androidx.compose.ui.graphics.Color

data class ThemeColorPalette(
    val secondary: Color,
    val secondaryVariant: Color,
    val accentGradient: List<Color> = listOf(secondary),
    val nativeAccentHex: String,
    val onSecondary: Color = Color.White,
    val onSecondaryVariant: Color = Color.White,
    val focusRing: Color,
    val focusBackground: Color,
    val background: Color = Color(0xFF0D0D0D),
    val backgroundElevated: Color = Color(0xFF1A1A1A),
    val backgroundCard: Color = Color(0xFF242424),
    /** Light palettes switch the Material scheme and text tokens to dark-on-light. */
    val isLight: Boolean = false,
    /** Set by [NuvioTheme] when the animated accent switch is on; see [AnimatedAccent]. */
    val animatedAccent: Boolean = false,
    val accentStyle: AccentStyle = AccentStyle.FLOW,
)

object ThemeColors {

    val Gold = ThemeColorPalette(
        secondary = Color(0xFFE8A91C),
        secondaryVariant = Color(0xFF9A6200),
        accentGradient = listOf(
            Color(0xFF8A5700),
            Color(0xFFE8A91C),
            Color(0xFFFFF1A8),
            Color(0xFFFFD45C),
            Color(0xFF9A6200),
        ),
        nativeAccentHex = "#FFD45C",
        onSecondary = Color(0xFF111111),
        onSecondaryVariant = Color.White,
        focusRing = Color(0xFFFFD45C),
        focusBackground = Color(0xFF3D2D1A),
        background = Color(0xFF0F0E0B),
        backgroundElevated = Color(0xFF1D1A14),
        backgroundCard = Color(0xFF262116),
    )

    val Jade = ThemeColorPalette(
        secondary = Color(0xFF22D37C),
        secondaryVariant = Color(0xFF0BBF9A),
        accentGradient = listOf(Color(0xFF7BF08D), Color(0xFF22D37C), Color(0xFF0BBF9A)),
        nativeAccentHex = "#7BF08D",
        onSecondary = Color(0xFF111111),
        onSecondaryVariant = Color(0xFF111111),
        focusRing = Color(0xFF7BF08D),
        focusBackground = Color(0xFF153A2C),
        background = Color(0xFF0B0F0D),
        backgroundElevated = Color(0xFF141D18),
        backgroundCard = Color(0xFF16251D),
    )

    val RoseGold = ThemeColorPalette(
        secondary = Color(0xFFEC70A9),
        secondaryVariant = Color(0xFFB75AFF),
        accentGradient = listOf(Color(0xFFB75AFF), Color(0xFFEC70A9), Color(0xFFFFB37A)),
        nativeAccentHex = "#FFB37A",
        onSecondary = Color(0xFF111111),
        onSecondaryVariant = Color.White,
        focusRing = Color(0xFFFFB37A),
        focusBackground = Color(0xFF442037),
        background = Color(0xFF100C0F),
        backgroundElevated = Color(0xFF1F161D),
        backgroundCard = Color(0xFF281A24),
    )

    val ArcticBlue = ThemeColorPalette(
        secondary = Color(0xFF3185F5),
        secondaryVariant = Color(0xFF4D55E8),
        accentGradient = listOf(Color(0xFF4DE3FF), Color(0xFF3185F5), Color(0xFF4D55E8)),
        nativeAccentHex = "#4DE3FF",
        onSecondary = Color.White,
        onSecondaryVariant = Color.White,
        focusRing = Color(0xFF4DE3FF),
        focusBackground = Color(0xFF172844),
        background = Color(0xFF0B0E14),
        backgroundElevated = Color(0xFF141A24),
        backgroundCard = Color(0xFF161E2A),
    )

    val Graphite = ThemeColorPalette(
        secondary = Color(0xFFAAB2BE),
        secondaryVariant = Color(0xFF687381),
        accentGradient = listOf(Color(0xFFF3F5F7), Color(0xFFAAB2BE), Color(0xFF687381)),
        nativeAccentHex = "#F3F5F7",
        onSecondary = Color(0xFF111111),
        onSecondaryVariant = Color(0xFFFFFFFF),
        focusRing = Color(0xFFF3F5F7),
        focusBackground = Color(0xFF30343A),
        background = Color(0xFF0C0D0F),
        backgroundElevated = Color(0xFF17191D),
        backgroundCard = Color(0xFF20242A),
    )

    val Crimson = ThemeColorPalette(
        secondary = Color(0xFFE53935),
        secondaryVariant = Color(0xFFC62828),
        nativeAccentHex = "#E53935",
        focusRing = Color(0xFFFF5252),
        focusBackground = Color(0xFF3D1A1A),
        background = Color(0xFF0D0D0D),
        backgroundElevated = Color(0xFF1A1A1A),
        backgroundCard = Color(0xFF241A1A),
    )

    val Ocean = ThemeColorPalette(
        secondary = Color(0xFF1E88E5),
        secondaryVariant = Color(0xFF1565C0),
        nativeAccentHex = "#1E88E5",
        focusRing = Color(0xFF42A5F5),
        focusBackground = Color(0xFF1A2D3D),
        background = Color(0xFF0D0D0F),
        backgroundElevated = Color(0xFF1A1A1E),
        backgroundCard = Color(0xFF1A1F24),
    )

    val Violet = ThemeColorPalette(
        secondary = Color(0xFF8E24AA),
        secondaryVariant = Color(0xFF6A1B9A),
        nativeAccentHex = "#8E24AA",
        focusRing = Color(0xFFAB47BC),
        focusBackground = Color(0xFF2D1A3D),
        background = Color(0xFF0D0D0F),
        backgroundElevated = Color(0xFF1A1A1E),
        backgroundCard = Color(0xFF1F1A24),
    )

    val Emerald = ThemeColorPalette(
        secondary = Color(0xFF43A047),
        secondaryVariant = Color(0xFF2E7D32),
        nativeAccentHex = "#43A047",
        focusRing = Color(0xFF66BB6A),
        focusBackground = Color(0xFF1A3D1E),
        background = Color(0xFF0D0D0D),
        backgroundElevated = Color(0xFF1A1A1A),
        backgroundCard = Color(0xFF1A241A),
    )

    val Amber = ThemeColorPalette(
        secondary = Color(0xFFFB8C00),
        secondaryVariant = Color(0xFFEF6C00),
        nativeAccentHex = "#FB8C00",
        focusRing = Color(0xFFFFA726),
        focusBackground = Color(0xFF3D2D1A),
        background = Color(0xFF0F0D0D),
        backgroundElevated = Color(0xFF1E1A1A),
        backgroundCard = Color(0xFF24201A),
    )

    val Rose = ThemeColorPalette(
        secondary = Color(0xFFD81B60),
        secondaryVariant = Color(0xFFC2185B),
        nativeAccentHex = "#D81B60",
        focusRing = Color(0xFFEC407A),
        focusBackground = Color(0xFF3D1A2D),
        background = Color(0xFF0D0D0D),
        backgroundElevated = Color(0xFF1A1A1A),
        backgroundCard = Color(0xFF241A1F),
    )

    val Messenger = ThemeColorPalette(
        secondary = Color(0xFF168AFF),
        secondaryVariant = Color(0xFF0072FF),
        accentGradient = listOf(
            Color(0xFF006DFF),
            Color(0xFF168AFF),
            Color(0xFF00A8FF),
            Color(0xFF38BDF8),
            Color(0xFF5CC8FF),
            Color(0xFF8AD8FF),
        ),
        nativeAccentHex = "#168AFF",
        focusRing = Color(0xFF38BDF8),
        focusBackground = Color(0xFF132B45),
        background = Color(0xFF090E15),
        backgroundElevated = Color(0xFF131A23),
        backgroundCard = Color(0xFF192432),
    )

    val Amethyst = ThemeColorPalette(
        secondary = Color(0xFF8B5CF6),
        secondaryVariant = Color(0xFF7C3AED),
        accentGradient = listOf(
            Color(0xFF6D28D9),
            Color(0xFF7C3AED),
            Color(0xFF9333EA),
            Color(0xFFA855F7),
            Color(0xFFC084FC),
            Color(0xFFD8B4FE),
        ),
        nativeAccentHex = "#8B5CF6",
        focusRing = Color(0xFFA855F7),
        focusBackground = Color(0xFF281A3D),
        background = Color(0xFF0F0B14),
        backgroundElevated = Color(0xFF1B1522),
        backgroundCard = Color(0xFF251B2F),
    )

    val Blossom = ThemeColorPalette(
        secondary = Color(0xFFEC4899),
        secondaryVariant = Color(0xFFDB2777),
        accentGradient = listOf(
            Color(0xFFDB2777),
            Color(0xFFEC4899),
            Color(0xFFF472B6),
            Color(0xFFFDA4AF),
            Color(0xFFF43F7D),
            Color(0xFFFB7185),
        ),
        nativeAccentHex = "#EC4899",
        focusRing = Color(0xFFF472B6),
        focusBackground = Color(0xFF3D1830),
        background = Color(0xFF120A10),
        backgroundElevated = Color(0xFF21141D),
        backgroundCard = Color(0xFF2D1926),
    )

    val Lagoon = ThemeColorPalette(
        secondary = Color(0xFF14B8A6),
        secondaryVariant = Color(0xFF0891B2),
        accentGradient = listOf(
            Color(0xFF0891B2),
            Color(0xFF06B6D4),
            Color(0xFF22D3EE),
            Color(0xFF14B8A6),
            Color(0xFF2DD4BF),
            Color(0xFF5EEAD4),
        ),
        nativeAccentHex = "#14B8A6",
        focusRing = Color(0xFF2DD4BF),
        focusBackground = Color(0xFF123A3A),
        background = Color(0xFF081110),
        backgroundElevated = Color(0xFF121E1D),
        backgroundCard = Color(0xFF182A28),
    )

    val Sunset = ThemeColorPalette(
        secondary = Color(0xFFF97316),
        secondaryVariant = Color(0xFFF43F5E),
        accentGradient = listOf(
            Color(0xFFF43F5E),
            Color(0xFFFB7185),
            Color(0xFFFDA4AF),
            Color(0xFFF97316),
            Color(0xFFFB923C),
            Color(0xFFFDBA74),
        ),
        nativeAccentHex = "#F97316",
        focusRing = Color(0xFFFB7185),
        focusBackground = Color(0xFF402019),
        background = Color(0xFF120C09),
        backgroundElevated = Color(0xFF211713),
        backgroundCard = Color(0xFF2D1E18),
    )

    val White = ThemeColorPalette(
        secondary = Color(0xFFF5F5F5),
        secondaryVariant = Color(0xFFE0E0E0),
        nativeAccentHex = "#F5F5F5",
        onSecondary = Color(0xFF111111),
        onSecondaryVariant = Color(0xFF111111),
        focusRing = Color(0xFFFFFFFF),
        focusBackground = Color(0xFF303030),
        background = Color(0xFF0D0D0D),
        backgroundElevated = Color(0xFF1A1A1A),
        backgroundCard = Color(0xFF222222),
    )

    /** Light mode: off-white surfaces with a near-black accent. */
    val Light = ThemeColorPalette(
        secondary = Color(0xFF18181B),
        secondaryVariant = Color(0xFF3F3F46),
        nativeAccentHex = "#18181B",
        onSecondary = Color(0xFFFAFAFA),
        onSecondaryVariant = Color(0xFFFAFAFA),
        focusRing = Color(0xFF18181B),
        focusBackground = Color(0xFFE4E4E7),
        background = Color(0xFFF7F7F8),
        backgroundElevated = Color(0xFFFFFFFF),
        backgroundCard = Color(0xFFEDEDF0),
        isLight = true,
    )

    fun getColorPalette(
        theme: AppTheme,
        customColors: CustomThemeColors = CustomThemeColors.Default,
    ): ThemeColorPalette = when (theme) {
        AppTheme.CUSTOM -> customColors.toColorPalette()
        AppTheme.GOLD -> Gold
        AppTheme.JADE -> Jade
        AppTheme.ROSE_GOLD -> RoseGold
        AppTheme.ARCTIC_BLUE -> ArcticBlue
        AppTheme.GRAPHITE -> Graphite
        AppTheme.CRIMSON -> Crimson
        AppTheme.OCEAN -> Ocean
        AppTheme.VIOLET -> Violet
        AppTheme.EMERALD -> Emerald
        AppTheme.AMBER -> Amber
        AppTheme.ROSE -> Rose
        AppTheme.MESSENGER -> Messenger
        AppTheme.AMETHYST -> Amethyst
        AppTheme.BLOSSOM -> Blossom
        AppTheme.LAGOON -> Lagoon
        AppTheme.SUNSET -> Sunset
        AppTheme.WHITE -> White
        AppTheme.LIGHT -> Light
    }
}
