package io.github.nanomuse.ui.chat

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.openminis.app.R
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.speech.RecognitionError
import com.openminis.app.speech.RecognitionState
import com.openminis.app.speech.SpeechRecognitionManager
import com.openminis.app.speech.SystemSpeechRecognitionEngine
import com.openminis.app.ui.theme.ChatColors
import io.github.nanomuse.MakoMuse
import io.github.nanomuse.speech.MakoAudioGate
import io.github.nanomuse.speech.MakoLocalSpeech
import kotlinx.coroutines.launch

/**
 * makoMuse: the chat's mic, hold to talk. Pressing it starts listening with the speech model
 * the voice panel would use; letting go stops, and the words go to the agent as a message
 * (after anything already typed). A press shorter than [SHORT_MS] says to hold instead.
 */
object MakoHoldToTalk {
    const val SHORT_MS = 350L

    /**
     * Starts listening; [onWords] gets the words once the person lets go and the model has
     * them. False when there is no speech model to listen with.
     */
    fun start(
        context: Context,
        providers: ProviderRepository,
        onWords: (String) -> Unit,
        onError: (String) -> Unit,
    ): Boolean {
        providers.ensureDefaultVoiceInputGroup()
        val choice = providers.resolveVoiceInputChoice()
        val local = MakoLocalSpeech.effectiveAsr(context)
        if (choice.isSystem && local == null && !MakoMuse.SYSTEM_SPEECH) return false
        // the same routing as the voice panel: on-phone models run in the provider engine
        val engineId = if (choice.isSystem && local == null) "system" else "provider"
        SpeechRecognitionManager.clearDegradationAndRefresh()
        SpeechRecognitionManager.selectEngine(engineId)
        (SpeechRecognitionManager.availableEngines().firstOrNull { it.id == "system" } as? SystemSpeechRecognitionEngine)
            ?.preferOffline = (choice.systemPreferOffline == true)
        MakoAudioGate.silenceForMic() // a playing clip would be heard too
        // the engines may answer on their own threads; sending and toasts belong on the main one
        val main = Handler(Looper.getMainLooper())
        SpeechRecognitionManager.startRecording(
            onPartialOrFinal = { text, isFinal ->
                if (isFinal && text.isNotBlank()) main.post { onWords(text.trim()) }
            },
            onError = { error, message ->
                if (error != RecognitionError.NO_MATCH) main.post { onError(message ?: error.name) }
            },
        )
        return true
    }

    /** Let go: the model finishes and hands its words to [start]'s callback. */
    fun stop() = SpeechRecognitionManager.stopRecording()

    /** Too short, or the press was taken over by a scroll: nothing is sent. */
    fun cancel() {
        if (SpeechRecognitionManager.state.value != RecognitionState.IDLE) SpeechRecognitionManager.cancelRecording()
    }

    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
}

/**
 * The mic button for the composer, drawn like the one it replaces: a bare glyph in the pill
 * ([plain]) or a disc, red while it listens. Without the mic permission a press asks for it and
 * does not listen; the next press does.
 */
@Composable
fun MakoHoldMic(
    plain: Boolean,
    providers: ProviderRepository,
    ensureMicPermission: suspend () -> Boolean,
    onWords: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val send by rememberUpdatedState(onWords)
    val state by SpeechRecognitionManager.state.collectAsState()
    val listening = state == RecognitionState.STARTING || state == RecognitionState.RECORDING
    val hold = stringResource(R.string.mk_mic_hold)
    val noModel = stringResource(R.string.mk_mic_no_model)
    val bg = if (listening) Color.Red.copy(alpha = 0.15f) else if (plain) Color.Transparent else ChatColors.inputIconBg
    val border = if (listening || plain) Color.Transparent else ChatColors.inputIconBorder
    Box(
        modifier = Modifier
            .size(38.dp)
            .background(bg, CircleShape)
            .border(0.5.dp, border, CircleShape)
            .clip(CircleShape)
            .pointerInput(providers) {
                detectTapGestures(
                    onPress = {
                        if (!MakoHoldToTalk.hasMicPermission(context)) {
                            scope.launch { ensureMicPermission() }
                            return@detectTapGestures
                        }
                        if (SpeechRecognitionManager.state.value != RecognitionState.IDLE) return@detectTapGestures
                        val started = MakoHoldToTalk.start(
                            context,
                            providers,
                            onWords = { words -> send(words) },
                            onError = { message -> Toast.makeText(context, message, Toast.LENGTH_SHORT).show() },
                        )
                        if (!started) {
                            Toast.makeText(context, noModel, Toast.LENGTH_LONG).show()
                            return@detectTapGestures
                        }
                        val down = System.currentTimeMillis()
                        val released = tryAwaitRelease()
                        when {
                            !released -> MakoHoldToTalk.cancel()
                            System.currentTimeMillis() - down < MakoHoldToTalk.SHORT_MS -> {
                                MakoHoldToTalk.cancel()
                                Toast.makeText(context, hold, Toast.LENGTH_SHORT).show()
                            }
                            else -> MakoHoldToTalk.stop()
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (plain && !listening) Icons.Outlined.Mic else Icons.Filled.Mic,
            contentDescription = hold,
            tint = if (listening) Color.Red else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(if (plain) 22.dp else 20.dp),
        )
    }
}

/**
 * What the pill shows in the field's place while the mic listens: a red line that follows the
 * voice, no words, buttons or language badge (the composer keeps its + and its mic).
 */
@Composable
fun MakoRecordingLine(modifier: Modifier = Modifier) {
    val levels by SpeechRecognitionManager.audioLevels.collectAsState()
    Box(
        modifier = modifier.heightIn(min = 38.dp).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        com.openminis.app.ui.chat.AudioWaveformView(
            levels = levels,
            barColor = Color.Red.copy(alpha = 0.8f),
            heightDp = 24,
        )
    }
}
