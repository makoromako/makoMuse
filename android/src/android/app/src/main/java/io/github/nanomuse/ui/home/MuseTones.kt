package io.github.nanomuse.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.openminis.app.ui.theme.ChatColors
import io.github.nanomuse.MakoMuse
import io.github.nanomuse.ui.MakoNeu

/**
 * The few neutrals Muse's pages are built from. OpenMinis' Material scheme uses iOS grouped
 * colours (`surface` is the grey page, `surfaceVariant` the white card), which is the opposite
 * of what a Muse page needs, so the shell names its own.
 */
object MuseTones {
    private val dark: Boolean
        @Composable @ReadOnlyComposable get() = ChatColors.background.luminance() < 0.5f

    /** True in the dark theme (the chat palette's, which follows the in-app override). */
    val isDark: Boolean
        @Composable @ReadOnlyComposable get() = dark

    /** Cards, pills, round buttons, sheets, the drawer. */
    val surface: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF1C1C1E) else if (MakoMuse.NEUMORPHIC) MakoNeu.card else Color.White // makoMuse: soft greys

    /** A selected row, the active segment, the disc under the face. */
    val fill: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF2A2A2E) else if (MakoMuse.NEUMORPHIC) MakoNeu.fill else Color(0xFFF1F1F4) // makoMuse

    /** The agent's message bubble and the composer pill (Muse: #E9EAEC on #FCFCFC). */
    val bubble: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF26262A) else if (MakoMuse.NEUMORPHIC) MakoNeu.card else Color(0xFFE9EAEC) // makoMuse

    /** The warm disc under the face (Muse's is a shade warmer than its greys). */
    val disc: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF2A2A2E) else Color(0xFFF1EFEB)

    /** Hairlines and row separators. */
    val hairline: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF3A3A3C) else if (MakoMuse.NEUMORPHIC) MakoNeu.hairline else Color(0xFFE5E5EA) // makoMuse

    /** The grey canvas a page of white cards sits on (the feed). */
    val canvas: Color
        @Composable @ReadOnlyComposable get() = if (dark) Color(0xFF000000) else if (MakoMuse.NEUMORPHIC) MakoNeu.base else Color(0xFFF3F3F5) // makoMuse

    /** Muse's action blue (the "Let's go" button). */
    val action: Color = Color(0xFF0A66E4)

    private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
}
