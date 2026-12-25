package io.github.nanomuse.ui.chat

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.openminis.app.R
import com.openminis.app.ui.settings.SettingsSection
import com.openminis.app.ui.settings.SettingsSwitchRow
import com.openminis.app.ui.settings.getAppearancePrefs
import io.github.nanomuse.speech.MakoMoods

/**
 * makoMuse: whether chat bubbles show the voice's mood tags (`[mood: joking]`). Off by default,
 * which hides them. The stored reply keeps its tags either way, so read-aloud still uses them
 * and switching this on shows them on earlier replies too.
 */
object MakoMoodTags {
    const val KEY = "mk.show_mood_tags"

    // one value for the whole app, so each bubble reads it without a listener of its own
    private val shown = mutableStateOf(false)
    @Volatile private var loaded = false
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** The setting as Compose state; the first call reads it and follows later changes. */
    fun state(context: Context): State<Boolean> {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    val prefs = getAppearancePrefs(context.applicationContext)
                    shown.value = prefs.getBoolean(KEY, false)
                    val follow = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
                        if (key == null || key == KEY) shown.value = p.getBoolean(KEY, false)
                    }
                    // SharedPreferences holds listeners weakly, so this field keeps it alive
                    listener = follow
                    prefs.registerOnSharedPreferenceChangeListener(follow)
                    loaded = true
                }
            }
        }
        return shown
    }

    /** The setting as it is stored, for code outside Compose. */
    fun shown(context: Context): Boolean = getAppearancePrefs(context.applicationContext).getBoolean(KEY, false)

    fun set(context: Context, show: Boolean) {
        state(context)
        shown.value = show
        getAppearancePrefs(context.applicationContext).edit().putBoolean(KEY, show).apply()
    }
}

/** [text] as a chat bubble shows it: with its mood tags when the setting is on, else without. */
@Composable
fun moodTagsForChat(text: String, streaming: Boolean): String {
    val context = LocalContext.current
    val show = remember(context) { MakoMoodTags.state(context) }.value
    return if (show) text else MakoMoods.hide(text, streaming)
}

/** The Appearance section with the one switch. */
@Composable
fun MakoMoodTagsSettings() {
    val context = LocalContext.current
    val shown = remember(context) { MakoMoodTags.state(context) }
    SettingsSection(
        header = stringResource(R.string.mk_mood_tags_title),
        footer = stringResource(R.string.mk_mood_tags_footer),
    ) {
        SettingsSwitchRow(
            title = stringResource(R.string.mk_mood_tags_show),
            checked = shown.value,
            onCheckedChange = { MakoMoodTags.set(context, it) },
            showDivider = false,
        )
    }
}
