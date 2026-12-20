package com.Fusion.Btremix.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Ocean Cobalt + Electric Teal + Warm Coral expressive fallback palette.
 *
 * Dynamic color stays the default (minSdk 35 always has it), so these values apply when
 * 动态取色 is switched off. The palette keeps the Material 3 role structure intact with crisp
 * saturation and cool slate tonal separation so surfaces read as layered expressive blocks.
 */
object FusionPalette {

    // ---- Light ----
    val LPrimary = Color(0xFF005AC1)
    val LOnPrimary = Color(0xFFFFFFFF)
    val LPrimaryContainer = Color(0xFFD8E6FF)
    val LOnPrimaryContainer = Color(0xFF001A41)

    val LSecondary = Color(0xFF006A6A)
    val LOnSecondary = Color(0xFFFFFFFF)
    val LSecondaryContainer = Color(0xFF9DF2EE)
    val LOnSecondaryContainer = Color(0xFF002020)

    val LTertiary = Color(0xFFB8452C)
    val LOnTertiary = Color(0xFFFFFFFF)
    val LTertiaryContainer = Color(0xFFFFDBD2)
    val LOnTertiaryContainer = Color(0xFF3D0700)

    val LError = Color(0xFFBA1A1A)
    val LOnError = Color(0xFFFFFFFF)
    val LErrorContainer = Color(0xFFFFDAD6)
    val LOnErrorContainer = Color(0xFF410002)

    val LBackground = Color(0xFFF7F9FF)
    val LOnBackground = Color(0xFF171C24)
    val LSurface = Color(0xFFF7F9FF)
    val LOnSurface = Color(0xFF171C24)
    val LSurfaceVariant = Color(0xFFDEE3F0)
    val LOnSurfaceVariant = Color(0xFF434854)
    val LOutline = Color(0xFF737885)
    val LOutlineVariant = Color(0xFFC3C8D6)
    val LInverseSurface = Color(0xFF2C313A)
    val LInverseOnSurface = Color(0xFFEDF1FA)
    val LInversePrimary = Color(0xFF9ECAFF)

    val LSurfaceContainerLowest = Color(0xFFFFFFFF)
    val LSurfaceContainerLow = Color(0xFFF0F4FC)
    val LSurfaceContainer = Color(0xFFE9EFF9)
    val LSurfaceContainerHigh = Color(0xFFE2E9F5)
    val LSurfaceContainerHighest = Color(0xFFDCE4F2)

    // ---- Dark ----
    val DPrimary = Color(0xFF9ECAFF)
    val DOnPrimary = Color(0xFF003069)
    val DPrimaryContainer = Color(0xFF004393)
    val DOnPrimaryContainer = Color(0xFFD8E6FF)

    val DSecondary = Color(0xFF66DAD5)
    val DOnSecondary = Color(0xFF003737)
    val DSecondaryContainer = Color(0xFF004F4F)
    val DOnSecondaryContainer = Color(0xFF9DF2EE)

    val DTertiary = Color(0xFFFFB4A1)
    val DOnTertiary = Color(0xFF631403)
    val DTertiaryContainer = Color(0xFF8C2A14)
    val DOnTertiaryContainer = Color(0xFFFFDBD2)

    val DError = Color(0xFFFFB4AB)
    val DOnError = Color(0xFF690005)
    val DErrorContainer = Color(0xFF93000A)
    val DOnErrorContainer = Color(0xFFFFDAD6)

    val DBackground = Color(0xFF0E131B)
    val DOnBackground = Color(0xFFE1E6F0)
    val DSurface = Color(0xFF0E131B)
    val DOnSurface = Color(0xFFE1E6F0)
    val DSurfaceVariant = Color(0xFF434854)
    val DOnSurfaceVariant = Color(0xFFC3C8D6)
    val DOutline = Color(0xFF8D92A0)
    val DOutlineVariant = Color(0xFF3E4452)
    val DInverseSurface = Color(0xFFE1E6F0)
    val DInverseOnSurface = Color(0xFF2C313A)
    val DInversePrimary = Color(0xFF005AC1)

    val DSurfaceContainerLowest = Color(0xFF090D14)
    val DSurfaceContainerLow = Color(0xFF161C26)
    val DSurfaceContainer = Color(0xFF1B222E)
    val DSurfaceContainerHigh = Color(0xFF252D3B)
    val DSurfaceContainerHighest = Color(0xFF303949)
}
