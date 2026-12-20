package io.github.nanomuse.ui.models

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.settings.SettingsRow
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.models.ModelSlots
import io.github.nanomuse.ui.home.MuseTones

/**
 * makoMuse: Settings → Models also names the speech models: speech to text (ASR, the voice
 * input) and text to speech (TTS, read aloud). Each row shows the one that would serve now and
 * opens [MakoVoicePickerScreen]; a pick is the same per-phone choice the voice panel and the
 * read-aloud capsule write, and it travels with the model layout to the relay.
 */
@Composable
fun MakoVoiceRows(repo: ProviderRepository, onPick: (output: Boolean) -> Unit) {
    val context = LocalContext.current
    val config by repo.config.collectAsState()

    val input = remember(config) { runCatching { repo.resolveVoiceInputChoice() }.getOrNull() }
    val tick by io.github.nanomuse.speech.MakoLocalSpeech.voiceTick.collectAsState()
    val localStates by io.github.nanomuse.speech.MakoLocalSpeech.states.collectAsState()
    val localAsr = remember(config, localStates) { io.github.nanomuse.speech.MakoLocalSpeech.effectiveAsr(context) }
    val localTts = remember(config, localStates) { io.github.nanomuse.speech.MakoLocalSpeech.effectiveTts(context) }
    val systemOn = io.github.nanomuse.MakoMuse.SYSTEM_SPEECH
    val localVoice = remember(tick) { localVoiceName(context) }
    val inputLabel = when {
        localAsr != null -> stringResource(R.string.mk_local_moonshine) + " · " + stringResource(R.string.mk_local_on_phone)
        input == null -> null
        input.entry != null -> input.entry.let { (inst, entry) -> ModelSlots.providerLabel(context, inst) + " · " + entry.model.displayName }
        !systemOn -> stringResource(R.string.mk_local_no_asr)
        input.systemPreferOffline == true -> stringResource(R.string.voice_system_recognition_offline)
        else -> stringResource(R.string.voice_system_recognition_online)
    }
    val output = remember(config) { runCatching { repo.resolveVoiceOutputChoice() }.getOrNull() }
    val outputLabel = when {
        localTts != null -> stringResource(R.string.mk_local_pocket) + " · " + localVoice
        output == null -> null
        output.entry != null -> output.entry.let { (inst, entry) ->
            val voice = io.github.nanomuse.media.MakoOpenRouterSpeech.voicesOf(entry.baseModel.id).takeIf { it.isNotEmpty() }
                ?.let { io.github.nanomuse.media.MakoOpenRouterSpeech.voiceFor(entry.baseModel.id, null, it.first()) }
            ModelSlots.providerLabel(context, inst) + " · " + entry.model.displayName + (voice?.let { " · $it" } ?: "")
        }
        !systemOn -> stringResource(R.string.mk_local_no_tts_short)
        else -> stringResource(R.string.tts_capsule_system_engine)
    }

    SettingsSection(footer = stringResource(R.string.mk_models_asr_sub)) {
        SettingsRow(
            title = stringResource(R.string.mk_models_asr_title),
            subtitle = inputLabel,
            icon = Icons.Outlined.Mic,
            iconColor = MuseTones.action,
            onClick = { onPick(false) },
            showDivider = false,
            minHeight = 72.dp,
        )
    }
    SettingsSection(footer = stringResource(R.string.mk_models_tts_sub)) {
        SettingsRow(
            title = stringResource(R.string.mk_models_tts_title),
            subtitle = outputLabel,
            icon = Icons.Outlined.RecordVoiceOver,
            iconColor = MuseTones.action,
            onClick = { onPick(true) },
            showDivider = false,
            minHeight = 72.dp,
        )
    }
}

/** The chosen Pocket voice as shown. */
internal fun localVoiceName(context: android.content.Context): String =
    io.github.nanomuse.speech.MakoLocalModels.voiceTitle(io.github.nanomuse.speech.MakoLocalSpeech.voice(context))
