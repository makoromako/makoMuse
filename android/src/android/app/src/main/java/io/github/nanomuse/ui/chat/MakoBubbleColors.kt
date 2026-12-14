package io.github.nanomuse.ui.chat

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.ui.settings.SettingsSection
import com.openminis.app.ui.settings.getAppearancePrefs
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.theme.ChatPalette
import com.openminis.app.ui.theme.LocalChatPalette

/**
 * makoMuse: a colour of your own for your message bubbles and for the agent's, set with three
 * sliders (hue, saturation, brightness) under Settings → Appearance.
 *
 * The colour is the same in light and dark mode. The words on a coloured bubble switch between a
 * dark and a light ink by the bubble's brightness, so they stay readable whatever is picked.
 * Nothing set means the theme's own bubbles, as before.
 */
object MakoBubbleColors {
    const val KEY_USER = "mk.bubble_user"
    const val KEY_AGENT = "mk.bubble_agent"

    /** Hue 0..360, saturation and brightness 0..1. */
    data class Hsv(val h: Float, val s: Float, val v: Float) {
        val color: Color get() = Color.hsv(h.coerceIn(0f, 360f), s.coerceIn(0f, 1f), v.coerceIn(0f, 1f))
    }

    fun read(prefs: SharedPreferences, key: String): Hsv? {
        val parts = prefs.getString(key, null)?.split(',')?.mapNotNull { it.trim().toFloatOrNull() } ?: return null
        return if (parts.size == 3) Hsv(parts[0], parts[1], parts[2]) else null
    }

    fun write(prefs: SharedPreferences, key: String, hsv: Hsv) {
        prefs.edit().putString(key, "${hsv.h},${hsv.s},${hsv.v}").apply()
    }

    fun clear(prefs: SharedPreferences, key: String) {
        prefs.edit().remove(key).apply()
    }

    fun hsvOf(c: Color): Hsv {
        val out = FloatArray(3)
        android.graphics.Color.colorToHSV(c.toArgb(), out)
        return Hsv(out[0], out[1], out[2])
    }

    /** Dark words on a light bubble, light words on a dark one. */
    fun ink(bubble: Color): Color = if (bubble.luminance() > 0.42f) Color(0xFF111111) else Color(0xFFF4F4F4)
    fun softInk(bubble: Color): Color = ink(bubble).copy(alpha = 0.7f)

    /** [base] with the bubbles of your own choosing. */
    fun apply(base: ChatPalette, user: Hsv?, agent: Hsv?): ChatPalette =
        if (user == null && agent == null) base else base.copy(
            userBubble = user?.color ?: base.userBubble,
            onUserBubble = user?.let { ink(it.color) } ?: base.onUserBubble,
            assistantBubble = agent?.color ?: base.assistantBubble,
        )
}

private class BubblePrefs(val user: Hsv?, val agent: Hsv?)
private typealias Hsv = MakoBubbleColors.Hsv

@Composable
private fun rememberBubblePrefs(): BubblePrefs {
    val context = LocalContext.current
    val prefs = remember(context) { getAppearancePrefs(context) }
    val state = remember(prefs) {
        mutableStateOf(BubblePrefs(MakoBubbleColors.read(prefs, MakoBubbleColors.KEY_USER), MakoBubbleColors.read(prefs, MakoBubbleColors.KEY_AGENT)))
    }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == null || key == MakoBubbleColors.KEY_USER || key == MakoBubbleColors.KEY_AGENT) {
                state.value = BubblePrefs(MakoBubbleColors.read(p, MakoBubbleColors.KEY_USER), MakoBubbleColors.read(p, MakoBubbleColors.KEY_AGENT))
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return state.value
}

/** makoMuse: the theme's chat palette with the bubble colours from Appearance; follows changes as they are made. */
@Composable
fun rememberMakoBubblePalette(base: ChatPalette): ChatPalette {
    val p = rememberBubblePrefs()
    return remember(base, p) { MakoBubbleColors.apply(base, p.user, p.agent) }
}

/**
 * makoMuse: the words inside the agent's bubble in an ink that reads on its colour. Only when a
 * colour of your own is set; the theme's bubble keeps the theme's words.
 */
@Composable
fun MakoAgentBubbleInk(content: @Composable () -> Unit) {
    val agent = rememberBubblePrefs().agent
    if (agent == null) {
        content()
        return
    }
    val base = LocalChatPalette.current
    val bubble = agent.color
    val inked = remember(base, bubble) {
        base.copy(primaryText = MakoBubbleColors.ink(bubble), secondaryText = MakoBubbleColors.softInk(bubble))
    }
    CompositionLocalProvider(LocalChatPalette provides inked, content = content)
}

/** makoMuse: the Appearance sections, one for your bubbles and one for the agent's. */
@Composable
fun MakoBubbleColorSettings() {
    val context = LocalContext.current
    val prefs = remember(context) { getAppearancePrefs(context) }
    val current = rememberBubblePrefs()
    val palette = ChatColors
    BubbleSection(
        header = stringResource(R.string.mk_bubble_user_title),
        sample = stringResource(R.string.mk_bubble_user_sample),
        chosen = current.user,
        theme = palette.userBubble,
        themeInk = palette.onUserBubble,
        onPick = { MakoBubbleColors.write(prefs, MakoBubbleColors.KEY_USER, it) },
        onReset = { MakoBubbleColors.clear(prefs, MakoBubbleColors.KEY_USER) },
    )
    BubbleSection(
        header = stringResource(R.string.mk_bubble_agent_title),
        sample = stringResource(R.string.mk_bubble_agent_sample),
        chosen = current.agent,
        theme = palette.assistantBubble,
        themeInk = palette.primaryText,
        onPick = { MakoBubbleColors.write(prefs, MakoBubbleColors.KEY_AGENT, it) },
        onReset = { MakoBubbleColors.clear(prefs, MakoBubbleColors.KEY_AGENT) },
    )
}

@Composable
private fun BubbleSection(
    header: String,
    sample: String,
    chosen: Hsv?,
    theme: Color,
    themeInk: Color,
    onPick: (Hsv) -> Unit,
    onReset: () -> Unit,
) {
    // the sliders start where the bubble is now: the colour you picked, or the theme's
    val shown = chosen ?: MakoBubbleColors.hsvOf(theme)
    val bubble = chosen?.color ?: theme
    val ink = if (chosen != null) MakoBubbleColors.ink(bubble) else themeInk
    SettingsSection(header = header, footer = stringResource(R.string.mk_bubble_footer)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    sample,
                    color = ink,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(bubble)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
                Spacer(Modifier.weight(1f))
                if (chosen != null) {
                    TextButton(onClick = onReset) { Text(stringResource(R.string.mk_bubble_default), maxLines = 1) }
                }
            }
            Spacer(Modifier.height(12.dp))
            SliderLabel(stringResource(R.string.mk_bubble_hue))
            MakoHueBar(
                hue = if (chosen != null) shown.h else null,
                onHue = { h ->
                    // from a grey (the theme's white or black) a hue alone would not show: give it some colour
                    val s = if (shown.s < 0.05f) 0.35f else shown.s
                    val v = if (shown.v < 0.15f) 0.6f else shown.v
                    onPick(Hsv(h, s, v))
                },
            )
            Spacer(Modifier.height(8.dp))
            SliderLabel(stringResource(R.string.mk_bubble_saturation))
            Slider(value = shown.s, onValueChange = { onPick(shown.copy(s = it)) }, valueRange = 0f..1f)
            SliderLabel(stringResource(R.string.mk_bubble_brightness))
            Slider(value = shown.v, onValueChange = { onPick(shown.copy(v = it)) }, valueRange = 0f..1f)
        }
    }
}

@Composable
private fun SliderLabel(text: String) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp)) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
    }
}
