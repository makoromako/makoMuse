package io.github.nanomuse.ui.chat

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.ui.settings.SettingsChoiceRow
import com.openminis.app.ui.settings.SettingsSection
import com.openminis.app.ui.settings.getAppearancePrefs
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.theme.ChatPalette

/**
 * makoMuse: the chat background as any hue, picked on a gradient bar, instead of upstream's four
 * preset colors ([ChatBackground], which stays for merges and reads as Default here).
 *
 * Only the hue is stored. Light mode turns it into a pale wash and dark mode into a deep one,
 * so text stays readable in both, the way the presets were chosen.
 */
object MakoChatTint {
    const val KEY = "mk.chat_tint_hue"

    /** The canvas color for [hue] (0..360) in [palette]'s mode. */
    fun color(hue: Float, palette: ChatPalette): Color {
        val h = ((hue % 360f) + 360f) % 360f
        return if (palette.isDark) Color.hsv(h, 0.45f, 0.13f) else Color.hsv(h, 0.10f, 1f)
    }

    /** The bright version of [hue], for the bar and the swatch. */
    fun vivid(hue: Float): Color = Color.hsv(((hue % 360f) + 360f) % 360f, 0.85f, 0.95f)

    fun read(prefs: SharedPreferences): Float? =
        if (prefs.contains(KEY)) prefs.getFloat(KEY, 0f) else null

    fun set(prefs: SharedPreferences, hue: Float) {
        // the hue replaces any preset; the preset key going away makes ChatBackground read Default
        prefs.edit().putFloat(KEY, hue.coerceIn(0f, 360f)).remove(ChatBackground.KEY).apply()
    }

    fun clear(prefs: SharedPreferences) {
        prefs.edit().remove(KEY).remove(ChatBackground.KEY).apply()
    }
}

/** The stored hue, or null for the theme's own canvas; follows changes made on the settings page. */
@Composable
fun rememberChatTintHue(): State<Float?> {
    val context = LocalContext.current
    val prefs = remember(context) { getAppearancePrefs(context) }
    val state = remember(prefs) { mutableStateOf(MakoChatTint.read(prefs)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { updated, key ->
            if (key == null || key == MakoChatTint.KEY) state.value = MakoChatTint.read(updated)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        state.value = MakoChatTint.read(prefs)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return state
}

/** A horizontal rainbow; a tap or a drag along it picks the hue under the finger. */
@Composable
fun MakoHueBar(hue: Float?, onHue: (Float) -> Unit, modifier: Modifier = Modifier) {
    val pick by rememberUpdatedState(onHue)
    val stops = remember { (0..12).map { MakoChatTint.vivid(it * 30f) } }
    var widthPx by remember { mutableFloatStateOf(1f) }
    val label = stringResource(R.string.mk_chat_background_a11y)
    Box(
        modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.horizontalGradient(stops))
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                detectTapGestures { offset -> pick((offset.x / widthPx).coerceIn(0f, 1f) * 360f) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    pick((change.position.x / widthPx).coerceIn(0f, 1f) * 360f)
                }
            }
            .semantics { contentDescription = label },
    ) {
        if (hue != null) {
            Canvas(Modifier.matchParentSize()) {
                val r = size.height / 2f - 3.dp.toPx()
                val x = (hue / 360f * size.width).coerceIn(r + 3.dp.toPx(), size.width - r - 3.dp.toPx())
                drawCircle(Color.White, radius = r, center = Offset(x, size.height / 2f), style = Stroke(width = 3.dp.toPx()))
            }
        }
    }
}

/** The settings section: Default, or a color from the bar. Replaces upstream's list of presets. */
@Composable
fun MakoChatBackgroundSettings() {
    val context = LocalContext.current
    val prefs = remember(context) { getAppearancePrefs(context) }
    val hue by rememberChatTintHue()
    SettingsSection(
        header = stringResource(R.string.nm_chat_background_title),
        footer = stringResource(R.string.mk_chat_background_footer),
    ) {
        SettingsChoiceRow(
            title = stringResource(R.string.mk_chat_background_default),
            selected = hue == null,
            onSelect = { MakoChatTint.clear(prefs) },
            leading = {
                Box(
                    Modifier.size(24.dp)
                        .background(ChatColors.background, CircleShape)
                        .border(1.dp, ChatColors.separator, CircleShape),
                )
            },
            showDivider = true,
        )
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val current = hue
                Box(
                    Modifier.size(24.dp)
                        .background(if (current == null) ChatColors.background else MakoChatTint.color(current, ChatColors), CircleShape)
                        .border(1.dp, ChatColors.separator, CircleShape),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.mk_chat_background_pick),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(12.dp))
            MakoHueBar(hue = hue, onHue = { MakoChatTint.set(prefs, it) })
        }
    }
}
