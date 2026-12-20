package io.github.nanomuse.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.MinisApp
import com.openminis.app.R
import com.openminis.app.data.db.compositeEntryKey
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.model.SystemVoiceIds
import com.openminis.app.data.model.hasAudioInput
import com.openminis.app.data.model.hasAudioOutput
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.settings.SettingsChoiceRow
import com.openminis.app.ui.settings.SettingsRow
import com.openminis.app.ui.settings.SettingsScaffold
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.cloud.NanoMuseCloud
import io.github.nanomuse.media.MakoOpenRouterMedia
import io.github.nanomuse.media.MakoOpenRouterSpeech
import io.github.nanomuse.models.ModelSlots
import io.github.nanomuse.models.PickerList
import io.github.nanomuse.speech.MakoLocalModels
import io.github.nanomuse.speech.MakoLocalSpeech
import io.github.nanomuse.ui.home.MuseTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val MAKO_ROUTE_VOICE_PICK = "mako/models/voice/{kind}"
fun makoVoicePickRoute(output: Boolean): String = "mako/models/voice/" + if (output) "tts" else "asr"

/**
 * makoMuse: the picker behind the speech rows of Settings → Models, laid out like the other
 * model pickers: *Automatic* (follow the voice group), the phone's own engine (when on), then one group
 * per provider with the models that can do it. For OpenRouter that is its own speech or
 * transcription list (read once a day per key), since those models are not in its model list;
 * picking one adds it to the provider. Text to speech also lists the chosen model's voices.
 * A pick is the same per-phone choice the voice panel and the read-aloud capsule write.
 * Under the phone's own engine come the models that run offline on the phone (sherpa-onnx).
 */
@Composable
fun MakoVoicePickerScreen(output: Boolean, onBack: () -> Unit, onAddProvider: () -> Unit) {
    val context = LocalContext.current
    val repo = (context.applicationContext as? MinisApp)?.providerRepositoryOrNull ?: return
    val config by repo.config.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var query by rememberSaveable { mutableStateOf("") }
    val kind = if (output) MakoOpenRouterSpeech.Kind.TTS else MakoOpenRouterSpeech.Kind.ASR

    LaunchedEffect(Unit) {
        val stale = repo.config.value.instances.filter { it.isEnabled && MakoOpenRouterMedia.speaks(it) && !MakoOpenRouterSpeech.isFresh(context, it) }
        if (stale.isEmpty()) return@LaunchedEffect
        checking = true
        stale.forEach { inst ->
            val key = withContext(Dispatchers.IO) { repo.usableApiKey(inst) }
            if (key != null) runCatching { MakoOpenRouterSpeech.refresh(context, inst, key) }
        }
        checking = false
        tick++
    }

    val override = remember(config, tick) { if (output) repo.voiceOutputOverrideEntryId else repo.voiceInputOverrideEntryId }
    val groups = remember(config, tick) { voiceGroups(context, repo, kind) }

    fun pick(id: String?) {
        if (output) repo.voiceOutputOverrideEntryId = id else repo.voiceInputOverrideEntryId = id
        // leaving an on-phone model lets go of its memory; it loads again when picked
        if (MakoLocalModels.modelOfPick(id) == null) {
            MakoLocalSpeech.release(if (output) MakoLocalModels.POCKET else MakoLocalModels.MOONSHINE)
        }
        tick++
    }

    SettingsScaffold(title = stringResource(if (output) R.string.mk_models_tts_title else R.string.mk_models_asr_title), onBack = onBack) {
        Text(
            text = stringResource(if (output) R.string.mk_models_tts_sub else R.string.mk_models_asr_sub),
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp).padding(top = 12.dp),
        )
        // An old pick of the phone's own engine (off in this build) goes back to Automatic.
        LaunchedEffect(override) {
            if (!io.github.nanomuse.MakoMuse.SYSTEM_SPEECH && override != null &&
                override.startsWith(SystemVoiceIds.BUILTIN_PROVIDER_ID) && MakoLocalModels.modelOfPick(override) == null
            ) {
                pick(null)
            }
        }
        SettingsSection(footer = if (io.github.nanomuse.MakoMuse.SYSTEM_SPEECH) null else stringResource(R.string.mk_local_auto_footer)) {
            SettingsChoiceRow(
                title = stringResource(R.string.nm_models_auto),
                selected = override == null,
                onSelect = { pick(null); onBack() },
                showDivider = false,
            )
        }
        if (io.github.nanomuse.MakoMuse.SYSTEM_SPEECH) SettingsSection(header = stringResource(R.string.mk_voice_this_phone)) {
            val ids = if (output) {
                listOf("${SystemVoiceIds.BUILTIN_PROVIDER_ID}/${SystemVoiceIds.SYSTEM_TTS}" to R.string.tts_capsule_system_engine)
            } else {
                listOf(
                    "${SystemVoiceIds.BUILTIN_PROVIDER_ID}/${SystemVoiceIds.SYSTEM_ASR_ONLINE}" to R.string.voice_system_recognition_online,
                    "${SystemVoiceIds.BUILTIN_PROVIDER_ID}/${SystemVoiceIds.SYSTEM_ASR_OFFLINE}" to R.string.voice_system_recognition_offline,
                )
            }
            ids.forEachIndexed { i, (id, label) ->
                SettingsChoiceRow(
                    title = stringResource(label),
                    selected = override == id,
                    onSelect = { pick(id); onBack() },
                    showDivider = i < ids.lastIndex,
                )
            }
        }

        MakoLocalModelSection(output = output, override = override, pick = { pick(it) }, onBack = onBack)
        val localStates by MakoLocalSpeech.states.collectAsState()
        val pocketServes = remember(override, tick, localStates) {
            output && MakoLocalSpeech.isReady(context, MakoLocalModels.POCKET) && MakoLocalSpeech.effectiveTts(context) == MakoLocalModels.POCKET
        }
        if (pocketServes) {
            MakoPocketVoiceSection()
        }

        // the chosen OpenRouter speech model's voices
        if (output) {
            val chosen = override?.let { id -> repo.config.value.modelEntries.firstOrNull { it.id == id } }
            val voices = chosen?.let { MakoOpenRouterSpeech.voicesOf(it.baseModel.id) }.orEmpty()
            if (chosen != null && voices.isNotEmpty()) {
                val current = remember(tick, chosen.id) { MakoOpenRouterSpeech.voiceFor(chosen.baseModel.id, null, voices.first()) }
                val shown = PickerList.collapse(voices, expanded = "voices" in expanded)
                SettingsSection(header = stringResource(R.string.mk_voice_voices, chosen.model.displayName)) {
                    shown.rows.forEachIndexed { i, v ->
                        SettingsChoiceRow(
                            title = v,
                            selected = v == current,
                            onSelect = { MakoOpenRouterSpeech.setVoice(context, chosen.baseModel.id, v); tick++ },
                            showDivider = shown.hidden > 0 || i < shown.rows.lastIndex,
                        )
                    }
                    if (shown.hidden > 0) {
                        SettingsRow(
                            title = stringResource(R.string.nm_models_show_more, shown.hidden),
                            titleColor = MuseTones.action,
                            onClick = { expanded = expanded + "voices" },
                            showChevron = false,
                            showDivider = false,
                        )
                    }
                }
            }
        }

        val searchable = PickerList.searchable(groups.sumOf { it.second.size })
        if (searchable) VoiceSearchField(query) { query = it }
        val searching = searchable && PickerList.searching(query)
        val shownGroups = if (searching) {
            val q = query.trim().lowercase()
            groups.map { (inst, rows) -> inst to rows.filter { it.modelId.lowercase().contains(q) || it.name.lowercase().contains(q) } }
                .filter { it.second.isNotEmpty() }
        } else groups
        if (searching && shownGroups.isEmpty()) {
            Text(
                text = stringResource(R.string.nm_models_no_match),
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 32.dp).padding(top = 24.dp),
            )
        }
        shownGroups.forEach { (inst, rows) ->
            val shown = PickerList.collapse(rows, expanded = searching || inst.id in expanded)
            SettingsSection(header = ModelSlots.providerLabel(context, inst)) {
                shown.rows.forEachIndexed { i, option ->
                    SettingsChoiceRow(
                        title = if (option.name != option.modelId) "${option.name} · ${option.modelId}" else option.modelId,
                        selected = override != null && override == option.entryId,
                        onSelect = {
                            val id = option.entryId ?: addSpeechEntry(repo, inst, option, kind)
                            pick(id)
                            onBack()
                        },
                        showDivider = shown.hidden > 0 || i < shown.rows.lastIndex,
                    )
                }
                if (shown.hidden > 0) {
                    SettingsRow(
                        title = stringResource(R.string.nm_models_show_more, shown.hidden),
                        titleColor = MuseTones.action,
                        onClick = { expanded = expanded + inst.id },
                        showChevron = false,
                        showDivider = false,
                    )
                }
            }
        }
        if (checking) {
            SettingsRow(
                title = stringResource(R.string.nm_media_checking),
                titleColor = MaterialTheme.colorScheme.onSurfaceVariant,
                showDivider = false,
                trailing = { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MuseTones.action) },
            )
        }
        SettingsSection(footer = if (groups.isEmpty() && !checking) stringResource(R.string.mk_voice_none) else null) {
            SettingsRow(
                title = stringResource(R.string.nm_media_add_provider),
                titleColor = MuseTones.action,
                onClick = onAddProvider,
                showChevron = false,
                showDivider = false,
            )
        }
        Spacer(Modifier.height(32.dp))
    }
}

/** A model a provider offers for speech; [entryId] once it is one of the provider's models here. */
private data class VoiceOption(val modelId: String, val name: String, val entryId: String?)

/**
 * The providers that can do [kind], each with its models: the ones already added that take or
 * make audio, then (for OpenRouter) the rest of its own speech or transcription list.
 */
private fun voiceGroups(context: android.content.Context, repo: ProviderRepository, kind: MakoOpenRouterSpeech.Kind): List<Pair<ProviderInstance, List<VoiceOption>>> {
    val cfg = repo.config.value
    val relayId = runCatching { NanoMuseCloud.instance(context)?.id }.getOrNull()
    val out = ArrayList<Pair<ProviderInstance, List<VoiceOption>>>()
    for (inst in cfg.instances) {
        if (!inst.isEnabled) continue
        if (inst.id == relayId && !io.github.nanomuse.MakoMuse.RELAY_MODELS) continue
        val have = cfg.modelEntries.filter {
            it.providerInstanceId == inst.id && !it.isHidden &&
                (if (kind == MakoOpenRouterSpeech.Kind.TTS) it.model.hasAudioOutput else it.model.hasAudioInput)
        }
        val rows = have.map { VoiceOption(it.baseModel.id, it.model.displayName, it.id) }.toMutableList()
        if (MakoOpenRouterMedia.speaks(inst)) {
            MakoOpenRouterSpeech.cached(context, inst, kind).orEmpty().forEach { m ->
                val entry = cfg.modelEntries.firstOrNull { it.providerInstanceId == inst.id && it.baseModel.id == m.id }
                if (rows.none { it.modelId == m.id }) rows += VoiceOption(m.id, m.name, entry?.id)
            }
        }
        if (rows.isNotEmpty()) out += inst to rows
    }
    return out
}

/** Adds an OpenRouter speech or transcription model to its provider, marked for what it does; answers its id. */
private fun addSpeechEntry(repo: ProviderRepository, inst: ProviderInstance, option: VoiceOption, kind: MakoOpenRouterSpeech.Kind): String {
    val tts = kind == MakoOpenRouterSpeech.Kind.TTS
    val id = compositeEntryKey(inst.id, option.modelId)
    repo.addEntry(
        ModelEntry(
            providerInstanceId = inst.id,
            baseModel = LLMModel(
                id = option.modelId,
                displayName = option.name,
                provider = inst.providerType.name,
                inputModalities = if (tts) listOf("text") else listOf("audio"),
                outputModalities = if (tts) listOf("audio") else listOf("text"),
            ),
            uuid = id,
        ),
    )
    return repo.config.value.modelEntries.firstOrNull { it.providerInstanceId == inst.id && it.baseModel.id == option.modelId }?.id ?: id
}

@Composable
private fun VoiceSearchField(query: String, onChange: (String) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 24.dp)
            .height(44.dp)
            .clip(CircleShape)
            .background(MuseTones.fill)
            .padding(start = 14.dp, end = 6.dp),
    ) {
        Icon(Icons.Outlined.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(stringResource(R.string.nm_models_search), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
            BasicTextField(
                value = query,
                onValueChange = onChange,
                singleLine = true,
                textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            IconButton(onClick = { onChange("") }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.nm_models_search_clear), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            }
        }
    }
}
