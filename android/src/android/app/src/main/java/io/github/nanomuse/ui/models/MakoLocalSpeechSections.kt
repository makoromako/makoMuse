package io.github.nanomuse.ui.models

import android.media.MediaPlayer
import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.ui.settings.SettingsRow
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.speech.MakoLocalModels
import io.github.nanomuse.speech.MakoLocalSpeech
import io.github.nanomuse.speech.MakoPiper
import io.github.nanomuse.speech.gsv.GsvSampling
import io.github.nanomuse.ui.home.MuseTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import kotlin.math.roundToInt

/**
 * makoMuse: the speech pickers' "Offline on this phone" section. Speech to text: Moonshine, which
 * downloads when tapped (tap again to stop), is picked once it is in place, and can be removed.
 * Text to speech: [MakoPiperVoiceSection].
 */
@Composable
internal fun MakoLocalModelSection(output: Boolean, override: String?, pick: (String?) -> Unit, onBack: () -> Unit) {
    if (output) {
        MakoPiperVoiceSection(override = override, pick = pick, onBack = onBack)
        return
    }
    val context = LocalContext.current
    val app = context.applicationContext
    val m = MakoLocalModels.MOONSHINE
    val id = MakoLocalModels.pickId(m)
    val states by MakoLocalSpeech.states.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val state = remember(states, tick) { MakoLocalSpeech.stateOf(context, m) }
    var confirmRemove by remember { mutableStateOf(false) }
    val title = stringResource(R.string.mk_local_moonshine)

    SettingsSection(
        header = stringResource(R.string.mk_local_section),
        footer = stringResource(R.string.mk_local_footer_asr),
    ) {
        val subtitle = when (state) {
            MakoLocalSpeech.State.Missing -> stringResource(R.string.mk_local_download, Formatter.formatShortFileSize(context, m.archiveBytes))
            is MakoLocalSpeech.State.Downloading -> stringResource(
                R.string.mk_local_downloading,
                ((state.done * 100) / state.total.coerceAtLeast(1)).toInt().coerceIn(0, 100),
            )
            MakoLocalSpeech.State.Unpacking -> stringResource(R.string.mk_local_unpacking)
            is MakoLocalSpeech.State.Failed -> stringResource(R.string.mk_local_failed, state.message)
            MakoLocalSpeech.State.Ready -> stringResource(
                R.string.mk_local_ready,
                remember(tick) { Formatter.formatShortFileSize(context, MakoLocalSpeech.bytesOnDisk(context, m)) },
            )
        }
        val ready = state == MakoLocalSpeech.State.Ready
        SettingsRow(
            title = title,
            subtitle = subtitle,
            onClick = {
                when (state) {
                    MakoLocalSpeech.State.Ready -> {
                        pick(id)
                        onBack()
                    }
                    MakoLocalSpeech.State.Unpacking -> Unit
                    else -> MakoLocalSpeech.downloadOrCancel(context, m) {
                        val repo = (app as? com.openminis.app.MinisApp)?.providerRepositoryOrNull
                        repo?.voiceInputOverrideEntryId = id
                        tick++
                    }
                }
            },
            showChevron = false,
            showDivider = ready,
            minHeight = 72.dp,
            trailing = {
                when (state) {
                    MakoLocalSpeech.State.Ready -> MakoRadio(selected = override == id)
                    is MakoLocalSpeech.State.Downloading, MakoLocalSpeech.State.Unpacking ->
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MuseTones.action)
                    else -> Icon(Icons.Outlined.Download, contentDescription = null, tint = MuseTones.action, modifier = Modifier.size(22.dp))
                }
            },
        )
        if (ready) {
            SettingsRow(
                title = stringResource(R.string.mk_local_remove),
                titleColor = MaterialTheme.colorScheme.error,
                onClick = { confirmRemove = true },
                showChevron = false,
                showDivider = false,
            )
        }
    }

    if (confirmRemove) {
        val size = remember { Formatter.formatShortFileSize(context, MakoLocalSpeech.bytesOnDisk(context, m)) }
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.mk_local_remove_title, title)) },
            text = { Text(stringResource(R.string.mk_local_remove_body, size)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    if (override == id) pick(null)
                    MakoLocalSpeech.remove(context, m)
                    tick++
                }) { Text(stringResource(R.string.mk_local_remove_yes), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.mk_local_cancel)) } },
        )
    }
}

/** A voice's two files, found among what was picked, ready to be named and added. */
private class PickedVoice(val model: File, val config: String, val suggested: String)

/** A GPT-SoVITS voice file that was picked, ready to be named and unpacked. */
private class PickedGsv(val uri: Uri, val suggested: String, val bytes: Long)

/**
 * makoMuse: Text to speech's "Voices on this phone": each voice the person added is a choice
 * like any model; *Add a voice* takes a Piper voice's `.onnx` and `.onnx.json` (picked together,
 * or in a .zip or .tar.bz2) or a GPT-SoVITS `.gsv.zip`, and asks for its name; *Try it* speaks
 * a line with the voice in use; the voice in use can be removed.
 */
@Composable
private fun MakoPiperVoiceSection(override: String?, pick: (String?) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tick by MakoLocalSpeech.voiceTick.collectAsState()
    val voices = remember(tick) { MakoLocalSpeech.voices(context) }
    val inUse = remember(tick, override) { MakoLocalSpeech.effectiveVoice(context) }
    var busy by remember { mutableStateOf(false) }
    var trying by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<PickedVoice?>(null) }
    var namingGsv by remember { mutableStateOf<PickedGsv?>(null) }
    var unpacked by remember { mutableIntStateOf(-1) }
    var confirmRemove by remember { mutableStateOf<String?>(null) }
    var choosingMood by remember { mutableStateOf(false) }
    var tuning by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    DisposableEffect(Unit) { onDispose { player?.release() } }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val gsv = withContext(Dispatchers.IO) { runCatching { findGsv(context, uris) } }
            gsv.onFailure {
                busy = false
                Toast.makeText(context, context.getString(R.string.mk_piper_failed, it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show()
                return@launch
            }
            gsv.getOrNull()?.let {
                busy = false
                namingGsv = it
                return@launch
            }
            val found = withContext(Dispatchers.IO) { runCatching { findVoice(context, uris) } }
            busy = false
            found.onSuccess { v ->
                if (v == null) Toast.makeText(context, R.string.mk_piper_need_both, Toast.LENGTH_LONG).show() else naming = v
            }.onFailure {
                Toast.makeText(context, context.getString(R.string.mk_piper_failed, it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show()
            }
        }
    }

    SettingsSection(header = stringResource(R.string.mk_piper_section), footer = stringResource(R.string.mk_piper_footer)) {
        if (voices.isEmpty()) {
            SettingsRow(
                title = stringResource(R.string.mk_piper_none),
                titleColor = MaterialTheme.colorScheme.onSurfaceVariant,
                showChevron = false,
            )
        }
        voices.forEach { key ->
            val id = MakoPiper.pickId(key)
            val size = remember(tick, key) { Formatter.formatShortFileSize(context, MakoLocalSpeech.voiceBytes(context, key)) }
            val gsv = remember(tick, key) { MakoLocalSpeech.isGsvVoice(context, key) }
            val moodCount = remember(tick, key) { MakoLocalSpeech.moods(context, key).size }
            SettingsRow(
                title = MakoLocalSpeech.title(context, key),
                subtitle = when {
                    moodCount > 1 -> stringResource(R.string.mk_gsv_size_moods, moodCount, size)
                    gsv -> stringResource(R.string.mk_gsv_size, size)
                    else -> stringResource(R.string.mk_piper_size, size)
                },
                onClick = {
                    pick(id)
                    onBack()
                },
                showChevron = false,
                minHeight = 64.dp,
                trailing = { MakoRadio(selected = override == id) },
            )
        }
        SettingsRow(
            title = when {
                unpacked >= 0 -> stringResource(R.string.mk_gsv_unpacking, unpacked)
                busy -> stringResource(R.string.mk_piper_adding)
                else -> stringResource(R.string.mk_piper_add)
            },
            titleColor = MuseTones.action,
            onClick = { if (!busy) pickFiles.launch(arrayOf("*/*")) },
            showChevron = false,
            trailing = if (busy) {
                { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MuseTones.action) }
            } else null,
        )
        if (inUse != null) {
            SettingsRow(
                title = stringResource(if (trying) R.string.mk_local_voice_trying else R.string.mk_local_voice_try),
                titleColor = MuseTones.action,
                onClick = {
                    if (trying) return@SettingsRow
                    trying = true
                    scope.launch {
                        val text = context.getString(R.string.mk_local_try_text)
                        val wav = withContext(Dispatchers.IO) { runCatching { MakoLocalSpeech.synthesize(context, text, inUse) } }
                        trying = false
                        wav.onSuccess { bytes ->
                            val file = withContext(Dispatchers.IO) { File(context.cacheDir, "mako_try.wav").apply { writeBytes(bytes) } }
                            player?.release()
                            player = MediaPlayer().apply {
                                runCatching {
                                    setDataSource(file.absolutePath)
                                    prepare()
                                    start()
                                }
                            }
                        }.onFailure {
                            Toast.makeText(context, it.message ?: it.javaClass.simpleName, Toast.LENGTH_LONG).show()
                        }
                    }
                },
                showChevron = false,
                trailing = if (trying) {
                    { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MuseTones.action) }
                } else null,
            )
            val inUseMoods = remember(tick, inUse) { MakoLocalSpeech.moods(context, inUse) }
            if (inUseMoods.size > 1) {
                val mood = remember(tick, inUse) { MakoLocalSpeech.defaultMood(context, inUse).orEmpty() }
                SettingsRow(
                    title = stringResource(R.string.mk_gsv_mood, mood.replaceFirstChar { it.uppercase() }),
                    onClick = { choosingMood = true },
                )
            }
            val sampling = remember(tick, inUse) { MakoLocalSpeech.sampling(context, inUse) }
            if (sampling != null) {
                SettingsRow(
                    title = stringResource(
                        R.string.mk_gsv_sampling,
                        sampling.topK,
                        "%.2f".format(sampling.topP),
                        "%.2f".format(sampling.temperature),
                    ),
                    onClick = { tuning = true },
                )
            }
            // whether chat bubbles show the tags; also shown while on, so a voice without moods
            // does not hide the way to turn it off
            val tagsShown = remember(context) { io.github.nanomuse.ui.chat.MakoMoodTags.state(context) }
            if (inUseMoods.size > 1 || tagsShown.value) {
                com.openminis.app.ui.settings.SettingsSwitchRow(
                    title = stringResource(R.string.mk_mood_tags_show),
                    subtitle = stringResource(R.string.mk_mood_tags_subtitle),
                    checked = tagsShown.value,
                    onCheckedChange = { io.github.nanomuse.ui.chat.MakoMoodTags.set(context, it) },
                )
            }
            SettingsRow(
                title = stringResource(R.string.mk_piper_remove, MakoLocalSpeech.title(context, inUse)),
                titleColor = MaterialTheme.colorScheme.error,
                onClick = { confirmRemove = inUse },
                showChevron = false,
                showDivider = false,
            )
        }
    }

    naming?.let { v ->
        var name by remember(v) { mutableStateOf(v.suggested) }
        AlertDialog(
            onDismissRequest = { v.model.delete(); naming = null },
            title = { Text(stringResource(R.string.mk_piper_name_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.mk_piper_name_hint)) },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = MakoLocalModels.voiceKey(name) != null,
                    onClick = {
                        naming = null
                        busy = true
                        scope.launch {
                            val added = withContext(Dispatchers.IO) {
                                runCatching { v.model.inputStream().use { MakoLocalSpeech.addVoice(context, name, it, v.config) } }
                                    .also { v.model.delete() }
                            }
                            busy = false
                            added.onSuccess { key ->
                                pick(MakoPiper.pickId(key))
                                Toast.makeText(context, context.getString(R.string.mk_piper_added, name.trim()), Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                Toast.makeText(context, context.getString(R.string.mk_piper_failed, it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                ) { Text(stringResource(R.string.mk_piper_name_add)) }
            },
            dismissButton = { TextButton(onClick = { v.model.delete(); naming = null }) { Text(stringResource(R.string.mk_local_cancel)) } },
        )
    }

    namingGsv?.let { v ->
        var name by remember(v) { mutableStateOf(v.suggested) }
        AlertDialog(
            onDismissRequest = { namingGsv = null },
            title = { Text(stringResource(R.string.mk_piper_name_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.mk_gsv_name_body))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(60) },
                        singleLine = true,
                        label = { Text(stringResource(R.string.mk_piper_name_hint)) },
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = MakoLocalModels.voiceKey(name) != null,
                    onClick = {
                        namingGsv = null
                        busy = true
                        unpacked = 0
                        scope.launch {
                            val added = withContext(Dispatchers.IO) {
                                runCatching {
                                    val input = context.contentResolver.openInputStream(v.uri) ?: error("the file could not be opened")
                                    var shown = 0
                                    input.use {
                                        MakoLocalSpeech.addGsvVoice(context, name, it) { done ->
                                            val pct = if (v.bytes > 0) ((done * 100) / v.bytes).toInt().coerceIn(0, 99) else 0
                                            if (pct != shown) {
                                                shown = pct
                                                scope.launch(Dispatchers.Main) { unpacked = pct }
                                            }
                                        }
                                    }
                                }
                            }
                            busy = false
                            unpacked = -1
                            added.onSuccess { key ->
                                pick(MakoPiper.pickId(key))
                                Toast.makeText(context, context.getString(R.string.mk_piper_added, name.trim()), Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                Toast.makeText(context, context.getString(R.string.mk_piper_failed, it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                ) { Text(stringResource(R.string.mk_piper_name_add)) }
            },
            dismissButton = { TextButton(onClick = { namingGsv = null }) { Text(stringResource(R.string.mk_local_cancel)) } },
        )
    }

    if (choosingMood && inUse != null) {
        val moods = remember(tick, inUse) { MakoLocalSpeech.moods(context, inUse) }
        val current = remember(tick, inUse) { MakoLocalSpeech.defaultMood(context, inUse) }
        AlertDialog(
            onDismissRequest = { choosingMood = false },
            title = { Text(stringResource(R.string.mk_gsv_mood_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.mk_gsv_mood_body))
                    moods.forEach { m ->
                        SettingsRow(
                            title = m.replaceFirstChar { it.uppercase() },
                            onClick = {
                                MakoLocalSpeech.setDefaultMood(context, inUse, m)
                                choosingMood = false
                            },
                            showChevron = false,
                            trailing = { MakoRadio(selected = m == current) },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingMood = false }) { Text(stringResource(R.string.mk_local_cancel)) } },
        )
    }

    if (tuning && inUse != null) {
        val saved = remember(tick, inUse) { MakoLocalSpeech.sampling(context, inUse) ?: GsvSampling.DEFAULT }
        var topK by remember(saved) { mutableIntStateOf(saved.topK) }
        var temperature by remember(saved) { mutableStateOf(saved.temperature) }
        var topP by remember(saved) { mutableStateOf(saved.topP) }
        AlertDialog(
            onDismissRequest = { tuning = false },
            title = { Text(stringResource(R.string.mk_gsv_sampling_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.mk_gsv_sampling_body))
                    Text(stringResource(R.string.mk_gsv_top_k, topK), Modifier.padding(top = 16.dp))
                    Slider(
                        value = topK.toFloat(),
                        onValueChange = { topK = it.roundToInt() },
                        valueRange = 1f..GsvSampling.MAX_TOP_K.toFloat(),
                        steps = GsvSampling.MAX_TOP_K - 2,
                    )
                    Text(stringResource(R.string.mk_gsv_top_p, "%.2f".format(topP)))
                    Slider(
                        value = topP,
                        onValueChange = { topP = Math.round(it * 20) / 20f },
                        valueRange = 0f..1f,
                        steps = 19,
                    )
                    Text(stringResource(R.string.mk_gsv_temperature, "%.2f".format(temperature)))
                    Slider(
                        value = temperature,
                        onValueChange = { temperature = Math.round(it * 20) / 20f },
                        valueRange = GsvSampling.MIN_TEMPERATURE..GsvSampling.MAX_TEMPERATURE,
                        steps = 18,
                    )
                    TextButton(onClick = {
                        topK = GsvSampling.DEFAULT_TOP_K
                        topP = GsvSampling.DEFAULT_TOP_P
                        temperature = GsvSampling.DEFAULT_TEMPERATURE
                    }) { Text(stringResource(R.string.mk_gsv_sampling_reset)) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    MakoLocalSpeech.setSampling(context, inUse, GsvSampling(topK, temperature, topP))
                    tuning = false
                }) { Text(stringResource(R.string.mk_gsv_sampling_save)) }
            },
            dismissButton = { TextButton(onClick = { tuning = false }) { Text(stringResource(R.string.mk_local_cancel)) } },
        )
    }

    confirmRemove?.let { key ->
        val title = MakoLocalSpeech.title(context, key)
        val size = remember(key) { Formatter.formatShortFileSize(context, MakoLocalSpeech.voiceBytes(context, key)) }
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text(stringResource(R.string.mk_local_remove_title, title)) },
            text = { Text(stringResource(R.string.mk_piper_remove_body, size)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = null
                    if (override == MakoPiper.pickId(key)) pick(null)
                    MakoLocalSpeech.deleteVoice(context, key)
                }) { Text(stringResource(R.string.mk_local_remove_yes), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text(stringResource(R.string.mk_local_cancel)) } },
        )
    }
}

/**
 * The `.onnx` and `.onnx.json` among [uris]: picked as two files, or inside one .zip, .tar.bz2,
 * .tar.gz or .tar. The model is copied to the cache (the caller deletes it). Null when the two
 * are not both there.
 */
private fun findVoice(context: android.content.Context, uris: List<Uri>): PickedVoice? {
    val named = uris.map { it to (displayName(context, it) ?: it.lastPathSegment.orEmpty()) }
    val json = named.firstOrNull { it.second.endsWith(".json", ignoreCase = true) }
    val onnx = named.firstOrNull { it.second.endsWith(".onnx", ignoreCase = true) }
    val tmp = File(context.cacheDir, "mako-voice-${System.nanoTime()}.onnx")
    if (json != null && onnx != null) {
        val config = context.contentResolver.openInputStream(json.first)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return null
        context.contentResolver.openInputStream(onnx.first)?.use { input -> tmp.outputStream().use { input.copyTo(it) } } ?: return null
        return PickedVoice(tmp, config, MakoPiper.suggestedName(onnx.second, runCatching { MakoPiper.parseConfig(config) }.getOrNull()))
    }
    val archive = named.firstOrNull { (_, n) -> ARCHIVES.any { n.endsWith(it, ignoreCase = true) } } ?: return null
    var config: String? = null
    var modelName: String? = null
    context.contentResolver.openInputStream(archive.first)?.use { raw ->
        val buffered = BufferedInputStream(raw, 256 * 1024)
        val n = archive.second.lowercase()
        val stream: ArchiveInputStream<*> = when {
            n.endsWith(".zip") -> ZipArchiveInputStream(buffered)
            n.endsWith(".tar.bz2") || n.endsWith(".tbz2") -> TarArchiveInputStream(BZip2CompressorInputStream(buffered))
            n.endsWith(".tar.gz") || n.endsWith(".tgz") -> TarArchiveInputStream(GzipCompressorInputStream(buffered))
            else -> TarArchiveInputStream(buffered)
        }
        stream.use { s ->
            while (true) {
                val e = s.nextEntry ?: break
                if (e.isDirectory) continue
                val entry = e.name.substringAfterLast('/')
                when {
                    entry.endsWith(".onnx.json", ignoreCase = true) && config == null -> config = s.readBytes().toString(Charsets.UTF_8)
                    entry.endsWith(".onnx", ignoreCase = true) && modelName == null -> {
                        tmp.outputStream().use { s.copyTo(it) }
                        modelName = entry
                    }
                }
            }
        }
    }
    val c = config
    if (c == null || modelName == null) {
        tmp.delete()
        return null
    }
    return PickedVoice(tmp, c, MakoPiper.suggestedName(modelName!!, runCatching { MakoPiper.parseConfig(c) }.getOrNull()))
}

private val ARCHIVES = listOf(".zip", ".tar.bz2", ".tbz2", ".tar.gz", ".tgz", ".tar")

/**
 * A GPT-SoVITS voice file among [uris]: one .zip whose first entries hold `gsv.json`. Only the
 * start of the file is read. Null when the pick is something else; throws when it is a voice
 * file this build cannot take (a newer format, another language).
 */
private fun findGsv(context: android.content.Context, uris: List<Uri>): PickedGsv? {
    if (uris.size != 1) return null
    val uri = uris[0]
    val name = displayName(context, uri) ?: uri.lastPathSegment.orEmpty()
    if (!name.endsWith(".zip", ignoreCase = true)) return null
    val meta = context.contentResolver.openInputStream(uri)?.use { raw ->
        java.util.zip.ZipInputStream(BufferedInputStream(raw, 64 * 1024)).use { zip ->
            var found: io.github.nanomuse.speech.gsv.GsvVoice.Meta? = null
            for (i in 0 until 3) {
                val e = zip.nextEntry ?: break
                if (e.name == io.github.nanomuse.speech.gsv.GsvVoice.META) {
                    found = io.github.nanomuse.speech.gsv.GsvVoice.parse(zip.readBytes().toString(Charsets.UTF_8))
                    break
                }
            }
            found
        }
    } ?: return null
    val suggested = meta.name.ifBlank { name.removeSuffix(".zip").removeSuffix(".gsv") }
    return PickedGsv(uri, suggested, fileSize(context, uri))
}

/** The size a picked document reports, or 0. */
private fun fileSize(context: android.content.Context, uri: Uri): Long =
    runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        }
    }.getOrNull() ?: 0L

/** Muse's radio, as on the choice rows. */
@Composable
private fun MakoRadio(selected: Boolean) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .then(
                if (selected) Modifier.background(MaterialTheme.colorScheme.onSurface, CircleShape)
                else Modifier.border(1.5.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.surface, modifier = Modifier.size(14.dp))
        }
    }
}

/** The file name a picked document goes by, if the provider says. */
private fun displayName(context: android.content.Context, uri: android.net.Uri): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
