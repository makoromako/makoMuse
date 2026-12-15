package io.github.nanomuse.ui.models

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.chat.voice.VoiceInputPickerSheet
import com.openminis.app.ui.chat.voice.VoiceOutputPickerSheet
import com.openminis.app.ui.settings.SettingsRow
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.models.ModelSlots
import io.github.nanomuse.ui.home.MuseTones

/**
 * makoMuse: Settings → Models also names the speech models: speech to text (ASR, the voice
 * input) and text to speech (TTS, read aloud). Each row shows the one that would serve now and
 * opens the same picker as the voice panel and the read-aloud capsule; a pick is this phone's
 * override and travels with the model layout to the relay.
 */
@Composable
fun MakoVoiceRows(repo: ProviderRepository) {
    val context = LocalContext.current
    val config by repo.config.collectAsState()
    var sheet by remember { mutableStateOf<Int?>(null) }

    val input = remember(config) { runCatching { repo.resolveVoiceInputChoice() }.getOrNull() }
    val inputLabel = when {
        input == null -> null
        input.entry != null -> input.entry.let { (inst, entry) -> ModelSlots.providerLabel(context, inst) + " · " + entry.model.displayName }
        input.systemPreferOffline == true -> stringResource(R.string.voice_system_recognition_offline)
        else -> stringResource(R.string.voice_system_recognition_online)
    }
    val output = remember(config) { runCatching { repo.resolveVoiceOutputChoice() }.getOrNull() }
    val outputLabel = when {
        output == null -> null
        output.entry != null -> output.entry.let { (inst, entry) -> ModelSlots.providerLabel(context, inst) + " · " + entry.model.displayName }
        else -> stringResource(R.string.tts_capsule_system_engine)
    }

    SettingsSection(footer = stringResource(R.string.mk_models_asr_sub)) {
        SettingsRow(
            title = stringResource(R.string.mk_models_asr_title),
            subtitle = inputLabel,
            icon = Icons.Outlined.Mic,
            iconColor = MuseTones.action,
            onClick = { sheet = 0 },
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
            onClick = { sheet = 1 },
            showDivider = false,
            minHeight = 72.dp,
        )
    }
    when (sheet) {
        0 -> VoiceInputPickerSheet(providerRepository = repo, onDismiss = { sheet = null })
        1 -> VoiceOutputPickerSheet(providerRepository = repo, onDismiss = { sheet = null })
    }
}
