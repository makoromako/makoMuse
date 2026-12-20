package io.github.nanomuse.ui.models

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.core.content.ContextCompat
import com.openminis.app.R
import com.openminis.app.ui.settings.SettingsChoiceRow
import com.openminis.app.ui.settings.SettingsRow
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.speech.MakoAudioDecode
import io.github.nanomuse.speech.MakoLocalModels
import io.github.nanomuse.speech.MakoLocalSpeech
import io.github.nanomuse.ui.home.MuseTones
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * makoMuse: the speech pickers' "Offline on this phone" section: Moonshine for speech to text,
 * Pocket TTS for text to speech. A model not on the phone yet downloads when tapped (tap again
 * to stop) and is picked once it is in place; a downloaded one is picked like any other row and
 * can be removed to free its space.
 */
@Composable
internal fun MakoLocalModelSection(output: Boolean, override: String?, pick: (String?) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val m = if (output) MakoLocalModels.POCKET else MakoLocalModels.MOONSHINE
    val id = MakoLocalModels.pickId(m)
    val states by MakoLocalSpeech.states.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val state = remember(states, tick) { MakoLocalSpeech.stateOf(context, m) }
    var confirmRemove by remember { mutableStateOf(false) }
    val title = stringResource(if (output) R.string.mk_local_pocket else R.string.mk_local_moonshine)

    SettingsSection(
        header = stringResource(R.string.mk_local_section),
        footer = stringResource(if (output) R.string.mk_local_footer_tts else R.string.mk_local_footer_asr),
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
                        if (!output) onBack()
                    }
                    MakoLocalSpeech.State.Unpacking -> Unit
                    else -> MakoLocalSpeech.downloadOrCancel(context, m) {
                        val repo = (app as? com.openminis.app.MinisApp)?.providerRepositoryOrNull
                        if (output) repo?.voiceOutputOverrideEntryId = id else repo?.voiceInputOverrideEntryId = id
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

/**
 * makoMuse: the voice Pocket TTS speaks in: one of the samples that come with it, or a saved one
 * (recorded here as "My voice", taken from an audio file, or cloned by the agent with
 * `pocket-tts clone`), with *Try it* to hear the result.
 */
@Composable
internal fun MakoPocketVoiceSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tick by MakoLocalSpeech.voiceTick.collectAsState()
    val current = remember(tick) { MakoLocalSpeech.voice(context) }
    val voices = remember(tick) { MakoLocalSpeech.allVoices(context) }
    val saved = remember(tick) { MakoLocalSpeech.savedVoices(context) }
    var recording by remember { mutableStateOf(false) }
    var trying by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    DisposableEffect(Unit) { onDispose { player?.release() } }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val decoded = withContext(Dispatchers.IO) { MakoAudioDecode.decode(context, uri) }
            if (decoded == null || decoded.first.size < decoded.second * 3) {
                Toast.makeText(context, R.string.mk_local_voice_unreadable, Toast.LENGTH_LONG).show()
            } else {
                val name = withContext(Dispatchers.IO) {
                    val base = displayName(context, uri)?.substringBeforeLast('.')
                    val key = base?.let { MakoLocalModels.voiceKey(it) } ?: "voice-${MakoLocalSpeech.savedVoices(context).size + 1}"
                    MakoLocalSpeech.saveVoice(context, key, decoded.first, decoded.second)
                }
                Toast.makeText(context, context.getString(R.string.mk_local_voice_saved_as, MakoLocalModels.voiceTitle(name ?: "")), Toast.LENGTH_SHORT).show()
            }
        }
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) recording = true else Toast.makeText(context, R.string.mk_local_mic_denied, Toast.LENGTH_LONG).show()
    }

    SettingsSection(header = stringResource(R.string.mk_local_voice_header), footer = stringResource(R.string.mk_local_voice_footer)) {
        voices.forEach { v ->
            SettingsChoiceRow(
                title = MakoLocalModels.voiceTitle(v),
                selected = v == current,
                onSelect = { MakoLocalSpeech.setVoice(context, v) },
            )
        }
        SettingsRow(
            title = stringResource(R.string.mk_local_voice_record),
            titleColor = MuseTones.action,
            onClick = {
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (granted) recording = true else askMic.launch(Manifest.permission.RECORD_AUDIO)
            },
            showChevron = false,
        )
        SettingsRow(
            title = stringResource(R.string.mk_local_voice_file),
            titleColor = MuseTones.action,
            onClick = { pickFile.launch("audio/*") },
            showChevron = false,
        )
        if (current in saved) {
            SettingsRow(
                title = stringResource(R.string.mk_local_voice_delete, MakoLocalModels.voiceTitle(current)),
                titleColor = MaterialTheme.colorScheme.error,
                onClick = { MakoLocalSpeech.deleteVoice(context, current) },
                showChevron = false,
            )
        }
        SettingsRow(
            title = stringResource(if (trying) R.string.mk_local_voice_trying else R.string.mk_local_voice_try),
            titleColor = MuseTones.action,
            onClick = {
                if (trying) return@SettingsRow
                trying = true
                scope.launch {
                    val text = context.getString(R.string.mk_local_try_text)
                    val wav = withContext(Dispatchers.IO) { runCatching { MakoLocalSpeech.synthesize(context, text) } }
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
            showDivider = false,
            trailing = if (trying) {
                { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MuseTones.action) }
            } else null,
        )
    }

    if (recording) MakoRecordSampleDialog(onDone = { recording = false })
}

private const val RECORD_RATE = 24_000
private const val RECORD_MIN_SECONDS = 5

/** Records up to [MakoLocalModels.SAMPLE_MAX_SECONDS] seconds from the microphone and keeps it as your sample. */
@SuppressLint("MissingPermission") // asked for before the dialog opens
@Composable
private fun MakoRecordSampleDialog(onDone: () -> Unit) {
    val context = LocalContext.current
    var running by remember { mutableStateOf(false) }
    var seconds by remember { mutableIntStateOf(0) }
    val captured = remember { Captured() }
    val script = stringResource(R.string.mk_local_record_script)

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val min = AudioRecord.getMinBufferSize(RECORD_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = runCatching {
                AudioRecord(MediaRecorder.AudioSource.MIC, RECORD_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min.coerceAtLeast(4096) * 4)
            }.getOrNull()
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release()
                withContext(Dispatchers.Main) { running = false }
                return@withContext
            }
            val max = RECORD_RATE * MakoLocalModels.SAMPLE_MAX_SECONDS
            val buf = ShortArray(RECORD_RATE / 10)
            try {
                rec.startRecording()
                while (isActive && captured.size < max) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) captured.add(buf, n)
                    seconds = captured.size / RECORD_RATE
                }
            } finally {
                runCatching { rec.stop() }
                rec.release()
            }
            if (captured.size >= max) withContext(Dispatchers.Main) { running = false }
        }
    }

    fun save() {
        running = false
        if (captured.size < RECORD_RATE * RECORD_MIN_SECONDS) {
            Toast.makeText(context, R.string.mk_local_record_short, Toast.LENGTH_LONG).show()
        } else {
            MakoLocalSpeech.saveVoice(context, MakoLocalModels.MY_VOICE, captured.floats(), RECORD_RATE)
            Toast.makeText(context, context.getString(R.string.mk_local_voice_saved_as, MakoLocalModels.voiceTitle(MakoLocalModels.MY_VOICE)), Toast.LENGTH_SHORT).show()
        }
        onDone()
    }

    // Reaching the limit stops the capture; the sample is saved then.
    LaunchedEffect(running, captured.size) {
        if (!running && captured.size >= RECORD_RATE * MakoLocalModels.SAMPLE_MAX_SECONDS) {
            delay(100)
            save()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!running) onDone() },
        title = { Text(stringResource(R.string.mk_local_record_title)) },
        text = {
            Column {
                Text(stringResource(R.string.mk_local_record_body, script))
                if (running) {
                    Text(
                        stringResource(R.string.mk_local_record_seconds, seconds, MakoLocalModels.SAMPLE_MAX_SECONDS),
                        color = MuseTones.action,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        },
        confirmButton = {
            if (running) {
                TextButton(onClick = { save() }) { Text(stringResource(R.string.mk_local_record_stop)) }
            } else {
                TextButton(onClick = { captured.clear(); seconds = 0; running = true }) { Text(stringResource(R.string.mk_local_record_start)) }
            }
        },
        dismissButton = {
            TextButton(onClick = { running = false; onDone() }) { Text(stringResource(R.string.mk_local_cancel)) }
        },
    )
}

/** The recording so far, as 16-bit samples. */
private class Captured {
    private var a = ShortArray(RECORD_RATE * 4)
    @Volatile var size = 0
        private set

    @Synchronized fun add(buf: ShortArray, n: Int) {
        if (size + n > a.size) a = a.copyOf(maxOf(a.size * 2, size + n))
        System.arraycopy(buf, 0, a, size, n)
        size += n
    }

    @Synchronized fun clear() { size = 0 }

    @Synchronized fun floats(): FloatArray = FloatArray(size) { a[it] / 32768f }
}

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
