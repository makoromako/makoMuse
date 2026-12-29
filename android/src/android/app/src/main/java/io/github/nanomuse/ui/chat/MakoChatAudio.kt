package io.github.nanomuse.ui.chat

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * makoMuse: the one player behind every audio file in the chat. It lives outside the message
 * list, so a clip keeps playing while its message scrolls away and shows where it is when you
 * scroll back; starting another clip stops the first. Each file remembers where it was left, so
 * an earlier clip picks up from there, and [MakoAudioCard] can always replay it from the start.
 *
 * It holds audio focus while it plays (music pauses, then resumes) and pauses when something
 * else takes the sound over: another app, a video, Read replies, the agent speaking, the
 * microphone, or the app going to the background. The chat screen stops it when you leave
 * the chat.
 */
object MakoChatAudio {

    data class State(val path: String? = null, val playing: Boolean = false, val positionMs: Int = 0, val durationMs: Int = 0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var player: MediaPlayer? = null
    private var ticker: Job? = null
    private val left = ConcurrentHashMap<String, Int>()
    private val durations = ConcurrentHashMap<String, Int>()
    private var audioManager: AudioManager? = null
    private var focus: AudioFocusRequest? = null
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** From the app's start, on the main thread: audio focus and pausing in the background. */
    fun init(context: Context) {
        audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        runCatching {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStop(owner: LifecycleOwner) = pause()
            })
        }
        // every other sound stops too: Read replies (and what it had queued), a piper speak
        io.github.nanomuse.speech.MakoAudioGate.watchApp {
            com.openminis.app.speech.VoiceOutputState.activePlayer?.stop()
        }
    }

    /** Pauses what is playing, keeping its place. */
    fun pause() {
        scope.launch {
            val p = player ?: return@launch
            runCatching { if (p.isPlaying) p.pause() }
            publish(playing = false, positionMs = runCatching { p.currentPosition }.getOrDefault(_state.value.positionMs))
            letGo()
        }
    }

    /** Takes the sound: the app's other players stop, other apps pause or duck. */
    private fun takeSound() {
        io.github.nanomuse.speech.MakoAudioGate.claim(this) { pause() }
        val am = audioManager ?: return
        if (focus != null) return
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change -> if (change < 0) pause() }
            .build()
            .also { runCatching { am.requestAudioFocus(it) } }
    }

    private fun letGo() {
        io.github.nanomuse.speech.MakoAudioGate.release(this)
        focus?.let { f -> runCatching { audioManager?.abandonAudioFocusRequest(f) } }
        focus = null
    }

    /** Where [path] was left (0 when it never played or finished). */
    fun positionOf(path: String): Int = if (_state.value.path == path) _state.value.positionMs else left[path] ?: 0

    /** [file]'s length in milliseconds, read once (off the main thread) and kept. */
    suspend fun duration(file: File): Int {
        val key = file.absolutePath + ":" + file.lastModified()
        durations[key]?.let { return it }
        val ms = withContext(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(file.absolutePath)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
            } catch (_: Exception) {
                0
            } finally {
                runCatching { r.release() }
            }
        }
        durations[key] = ms
        return ms
    }

    /** Plays [file] from where it was left, or pauses it when it is the one playing. False when it cannot play. */
    fun toggle(file: File): Boolean {
        val s = _state.value
        val p = player
        if (s.path == file.absolutePath && p != null) {
            return runCatching {
                if (p.isPlaying) {
                    p.pause()
                    publish(playing = false)
                    letGo()
                } else {
                    takeSound()
                    p.start()
                    publish(playing = true)
                    tick()
                }
            }.isSuccess
        }
        return start(file, left[file.absolutePath] ?: 0)
    }

    /** Plays [file] from the start. */
    fun replay(file: File): Boolean {
        val p = player
        if (_state.value.path == file.absolutePath && p != null) {
            return runCatching {
                takeSound()
                p.seekTo(0)
                p.start()
                publish(playing = true, positionMs = 0)
                tick()
            }.isSuccess
        }
        return start(file, 0)
    }

    /** Moves [file] to [ms]; it keeps playing if it was. */
    fun seek(file: File, ms: Int) {
        val p = player
        if (_state.value.path == file.absolutePath && p != null) {
            runCatching { p.seekTo(ms) }
            publish(positionMs = ms)
        } else {
            left[file.absolutePath] = ms
            _state.value = _state.value.copy() // redraw the cards
        }
    }

    fun stop() {
        val s = _state.value
        s.path?.let { left[it] = s.positionMs }
        ticker?.cancel()
        runCatching { player?.release() }
        player = null
        _state.value = State()
        letGo()
    }

    private fun start(file: File, fromMs: Int): Boolean {
        stop()
        return runCatching {
            val p = MediaPlayer()
            p.setAudioAttributes(attributes)
            p.setDataSource(file.absolutePath)
            p.prepare()
            val duration = p.duration.coerceAtLeast(0)
            val from = if (fromMs in 1 until duration - 250) fromMs else 0
            if (from > 0) p.seekTo(from)
            p.setOnCompletionListener {
                left.remove(file.absolutePath)
                ticker?.cancel()
                publish(playing = false, positionMs = 0)
                runCatching { it.seekTo(0) }
                letGo()
            }
            takeSound()
            p.start()
            player = p
            _state.value = State(file.absolutePath, true, from, duration)
            tick()
        }.onFailure {
            runCatching { player?.release() }
            player = null
            _state.value = State()
            letGo()
        }.isSuccess
    }

    private fun publish(playing: Boolean = _state.value.playing, positionMs: Int = _state.value.positionMs) {
        _state.value = _state.value.copy(playing = playing, positionMs = positionMs)
        _state.value.path?.let { left[it] = positionMs }
    }

    private fun tick() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                val p = player ?: break
                val playing = runCatching { p.isPlaying }.getOrDefault(false)
                publish(playing = playing, positionMs = runCatching { p.currentPosition }.getOrDefault(0))
                if (!playing) break
                delay(200)
            }
        }
    }
}

/**
 * makoMuse: an audio file in a reply: play or pause, a bar to drag to any point, the time,
 * replay from the start, and save to the phone (Music/makoMuse). When the phone cannot play the
 * file it offers to open it in another app; when the file is gone (spoken lines are kept for a
 * week) it says so.
 */
@Composable
fun MakoAudioCard(
    file: File?,
    title: String,
    text: Color,
    muted: Color,
    accent: Color,
    background: Color,
    border: Color,
    onOpenElsewhere: (File) -> Unit,
) {
    val state by MakoChatAudio.state.collectAsState()
    val context = LocalContext.current
    val saveScope = rememberCoroutineScope()
    @Suppress("NAME_SHADOWING")
    val file = remember(file?.absolutePath) { file?.takeIf { it.isFile } }
    val path = file?.absolutePath
    val mine = path != null && state.path == path
    var duration by remember(path) { mutableIntStateOf(0) }
    LaunchedEffect(path) { if (file != null) duration = MakoChatAudio.duration(file) }
    val total = if (mine && state.durationMs > 0) state.durationMs else duration
    val position = if (mine) state.positionMs else path?.let { MakoChatAudio.positionOf(it) } ?: 0
    val playing = mine && state.playing
    var failed by remember(path) { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .border(0.5.dp, border, RoundedCornerShape(12.dp))
            .padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.14f))
                .clickable(enabled = file != null) {
                    if (file != null && !MakoChatAudio.toggle(file)) failed = true
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (playing) R.string.mk_audio_pause else R.string.mk_audio_play),
                tint = accent,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp, end = 2.dp)) {
            Text(title, fontSize = 13.sp, color = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val fraction = if (total > 0) (position.toFloat() / total).coerceIn(0f, 1f) else 0f
            Slider(
                value = if (dragging) dragValue else fraction,
                onValueChange = {
                    dragging = true
                    dragValue = it
                },
                onValueChangeFinished = {
                    if (file != null && total > 0) MakoChatAudio.seek(file, (dragValue * total).toInt())
                    dragging = false
                },
                enabled = file != null && total > 0 && !failed,
                colors = SliderDefaults.colors(
                    thumbColor = accent,
                    activeTrackColor = accent,
                    inactiveTrackColor = accent.copy(alpha = 0.2f),
                ),
                modifier = Modifier.fillMaxWidth().height(28.dp),
            )
            val shownPos = if (dragging) (dragValue * total).toInt() else position
            Text(
                text = if (file == null) stringResource(R.string.mk_audio_gone)
                else if (failed) stringResource(R.string.mk_audio_cannot_play)
                else if (total > 0) "${clock(shownPos)} / ${clock(total)}" else "",
                fontSize = 11.sp,
                color = muted,
            )
        }
        if (file != null) {
            IconButton(onClick = { saveScope.launch { io.github.nanomuse.media.MakoSaveMedia.saveAndTell(context, file, file.name) } }) {
                Icon(Icons.Filled.Download, contentDescription = stringResource(R.string.mk_save_to_device), tint = accent)
            }
        }
        if (failed && file != null) {
            IconButton(onClick = { onOpenElsewhere(file) }) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = stringResource(R.string.mk_audio_open), tint = accent)
            }
        } else {
            IconButton(onClick = { if (file != null && !MakoChatAudio.replay(file)) failed = true }, enabled = file != null) {
                Icon(Icons.Filled.Replay, contentDescription = stringResource(R.string.mk_audio_replay), tint = accent)
            }
        }
    }
}

private fun clock(ms: Int): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
