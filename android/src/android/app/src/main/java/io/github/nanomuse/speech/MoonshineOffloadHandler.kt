package io.github.nanomuse.speech

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import androidx.core.content.ContextCompat
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import com.openminis.app.sandbox.offload.OffloadArgs
import io.github.nanomuse.sandbox.SandboxPaths
import io.github.nanomuse.speech.PocketTtsOffloadHandler.Companion.abs
import io.github.nanomuse.speech.PocketTtsOffloadHandler.Companion.err
import io.github.nanomuse.speech.PocketTtsOffloadHandler.Companion.ok
import io.github.nanomuse.speech.PocketTtsOffloadHandler.Companion.statusJson
import org.json.JSONObject
import kotlin.math.sqrt

/**
 * makoMuse: `moonshine`, the agent's speech to text on the phone (Moonshine Tiny through
 * sherpa-onnx, English, no network): an audio file of any format, or a short take from the
 * microphone. Replaces android-speech when the phone's own engines are off.
 */
class MoonshineOffloadHandler(context: Context) : NativeOffloadHandler {

    private val app = context.applicationContext

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), setOf("help", "h"))
        val sub = args.positional.firstOrNull()
        if (args.hasFlag("h", "help") || sub == "help") return NativeOffloadResult(0, HELP)
        return try {
            when (sub) {
                "transcribe" -> transcribe(args, request)
                "listen" -> listen(args, request)
                "status" -> ok(args, statusJson(app, MakoLocalModels.MOONSHINE).put("voice_panel_uses_moonshine", MakoLocalSpeech.effectiveAsr(app) == MakoLocalModels.MOONSHINE))
                "download" -> {
                    val coming = MakoLocalSpeech.startDownload(app, MakoLocalModels.MOONSHINE)
                    ok(
                        args,
                        statusJson(app, MakoLocalModels.MOONSHINE).put("ok", true).put("started", coming)
                            .put("note", if (coming) "Downloading in the background. Check with moonshine status." else "Already on the phone."),
                    )
                }
                null -> NativeOffloadResult(2, "moonshine: missing command\n$HELP")
                else -> NativeOffloadResult(2, "moonshine: unknown command '$sub'\n$HELP")
            }
        } catch (e: Throwable) {
            err(args, "failed", e.message ?: e.javaClass.simpleName)
        }
    }

    private fun ready(args: OffloadArgs): NativeOffloadResult? =
        if (MakoLocalSpeech.isReady(app, MakoLocalModels.MOONSHINE)) null
        else err(args, "not_downloaded", "Moonshine is not on the phone yet. Run `moonshine download`, then `moonshine status` until it says downloaded.")

    private fun transcribe(args: OffloadArgs, req: NativeOffloadRequest): NativeOffloadResult {
        ready(args)?.let { return it }
        val path = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "moonshine transcribe: missing <audio file>\n$HELP")
        val f = SandboxPaths.host(app, abs(path, req.cwd), req.sessionId)?.takeIf { it.isFile }
            ?: return err(args, "bad_path", "Cannot read $path.")
        val (samples, rate) = MakoAudioDecode.decode(app, Uri.fromFile(f), MAX_FILE_SECONDS, targetRate = 16_000)
            ?: return err(args, "bad_audio", "Cannot read $path as audio.")
        return result(args, req, samples, rate)
    }

    @SuppressLint("MissingPermission") // checked just below
    private fun listen(args: OffloadArgs, req: NativeOffloadRequest): NativeOffloadResult {
        ready(args)?.let { return it }
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return err(args, "permission_denied", "makoMuse has no microphone access. Ask the user to allow it in Android settings, or to tap the mic in a chat once.")
        }
        val maxSeconds = (args.getInt("seconds") ?: 10).coerceIn(1, MAX_LISTEN_SECONDS)
        val rate = 16_000
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min.coerceAtLeast(4096) * 4)
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return err(args, "mic_unavailable", "The microphone could not be opened.")
        }
        val frame = ShortArray(rate / 10)
        val out = FloatArray(rate * maxSeconds)
        var n = 0
        var heard = false
        var quietFrames = 0
        MakoAudioGate.silenceForMic() // what the app is playing would be recorded too
        try {
            rec.startRecording()
            while (n < out.size) {
                val got = rec.read(frame, 0, minOf(frame.size, out.size - n))
                if (got <= 0) break
                var sum = 0.0
                for (i in 0 until got) {
                    val v = frame[i] / 32768f
                    out[n + i] = v
                    sum += v * v
                }
                n += got
                val rms = sqrt(sum / got)
                if (rms > SPEECH_RMS) {
                    heard = true
                    quietFrames = 0
                } else if (heard && rms < QUIET_RMS) {
                    quietFrames++
                    if (quietFrames >= QUIET_FRAMES_TO_STOP) break
                }
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
        if (!heard) return ok(args, JSONObject().put("ok", true).put("text", "").put("seconds", n / rate.toDouble()).put("note", "No speech was heard."))
        return result(args, req, out.copyOf(n), rate)
    }

    private fun result(args: OffloadArgs, req: NativeOffloadRequest, samples: FloatArray, rate: Int): NativeOffloadResult {
        val started = System.currentTimeMillis()
        val text = MakoLocalSpeech.transcribeSamples(app, samples, rate)
        val body = JSONObject()
            .put("ok", true)
            .put("text", text)
            .put("seconds", Math.round(samples.size * 10.0 / rate) / 10.0)
            .put("took_ms", System.currentTimeMillis() - started)
        args.get("out")?.let { out ->
            val linux = abs(out, req.cwd)
            val f = SandboxPaths.host(app, linux, req.sessionId) ?: return err(args, "bad_path", "Cannot write $linux.")
            f.parentFile?.mkdirs()
            f.writeText(text + "\n")
            body.put("path", linux)
        }
        return ok(args, body)
    }

    private companion object {
        const val MAX_FILE_SECONDS = 30 * 60
        const val MAX_LISTEN_SECONDS = 120
        const val SPEECH_RMS = 0.02
        const val QUIET_RMS = 0.01
        /** 2 s of quiet after speech ends a take. */
        const val QUIET_FRAMES_TO_STOP = 20

        const val HELP = """moonshine: speech to text on the phone with Moonshine Tiny (offline, English).

  moonshine transcribe <audio file> [--out FILE]
      Any audio format the phone can decode (mp3, m4a, ogg, wav, ...), up to 30 minutes.
      --out also writes the text to a file.
  moonshine listen [--seconds N] [--out FILE]
      Record from the microphone and transcribe. Stops after 2 seconds of quiet once speech
      was heard, or after N seconds (default 10, at most 120). Needs microphone access.
  moonshine status                        downloaded or not, whether the voice panel uses it
  moonshine download                      download the model (about 30 MB) in the background
"""
    }
}
