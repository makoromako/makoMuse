package io.github.nanomuse.talk

import android.content.Context
import android.media.MediaPlayer
import android.util.Log
import com.openminis.app.speech.VoiceOutputState
import com.openminis.app.ui.settings.getAppearancePrefs
import io.github.nanomuse.speech.MakoLocalModels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * makoMuse: what the app is saying aloud right now, for Moo's face. A player hands over each
 * piece of audio as it starts ([start]) and says when it is over ([Speech.end]); the lip sync is
 * worked out beside the playback, so the sound never waits for it. [talking] stays true from
 * one piece to the next while more is queued.
 */
object MakoTalk {
    private const val TAG = "MakoTalk"
    private const val KEY_GROW = "mk.avatar.talk_big"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watch: Job? = null

    /** One piece of audio being played. */
    class Speech internal constructor(private val player: MediaPlayer) {
        /** Its lip sync, once worked out. */
        @Volatile var track: MakoLipTrack? = null
            internal set

        /** How far the player is, in seconds; null once it is gone. Main thread. */
        fun position(): Float? = runCatching { player.currentPosition / 1000f }.getOrNull()

        val speed: Float get() = runCatching { player.playbackParams.speed }.getOrDefault(1f).takeIf { it > 0f } ?: 1f

        /** The audio is over, or was stopped. Any thread. */
        fun end() {
            _speech.compareAndSet(this, null)
        }
    }

    private val _speech = MutableStateFlow<Speech?>(null)
    val speech: StateFlow<Speech?> = _speech

    private val _talking = MutableStateFlow(false)
    val talking: StateFlow<Boolean> = _talking

    /** The person tapped the big face to make it small again; lasts until this speech is over. */
    val keptSmall = MutableStateFlow(false)

    /** [player] has just started playing [audio] (a WAV; any other format only gets the head's movement). */
    fun start(context: Context, player: MediaPlayer, audio: ByteArray): Speech {
        val app = context.applicationContext
        val speech = Speech(player)
        scope.launch {
            _speech.value = speech
            _talking.value = true
            if (watch?.isActive != true) watch = scope.launch { untilOver() }
        }
        scope.launch(Dispatchers.Default) {
            runCatching {
                val (samples, rate) = MakoLocalModels.pcm16Of(audio) ?: return@runCatching
                val heard = MakoLipTrack.to16k(samples, rate)
                speech.track = MakoLipTrack.of(MakoLipNet.weights(app, heard), heard)
            }.onFailure { Log.w(TAG, "no lip sync for this audio: ${it.message}") }
        }
        return speech
    }

    /** Waits until nothing plays and nothing more is queued. */
    private suspend fun untilOver() {
        var still = 0
        while (still < 3) {
            delay(120)
            val now = _speech.value
            // a player that was stopped and released without a word
            if (now != null && now.position() == null) now.end()
            still = if (_speech.value == null && !VoiceOutputState.isSpeaking.value) still + 1 else 0
        }
        _talking.value = false
        keptSmall.value = false
    }

    /** Loads the lip sync, so the first words are not missed. */
    fun warm(context: Context) {
        val app = context.applicationContext
        scope.launch(Dispatchers.Default) {
            runCatching { MakoLipNet.warm(app) }.onFailure { Log.w(TAG, "the lip sync did not load: ${it.message}") }
        }
    }

    /** Settings → Appearance: the face on the chat grows while it talks. On by default. */
    fun grows(context: Context): Boolean = getAppearancePrefs(context).getBoolean(KEY_GROW, true)

    fun setGrows(context: Context, on: Boolean) {
        getAppearancePrefs(context).edit().putBoolean(KEY_GROW, on).apply()
    }
}
