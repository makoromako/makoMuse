package io.github.nanomuse.speech

import android.content.Context
import com.openminis.app.logging.AppLogger
import com.openminis.app.sandbox.PRootKernel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * makoMuse: what `pocket-tts speak` keeps of each line it says aloud, a `speech-<date>-<time>.wav`
 * in the chat's attachments so the reply can carry a player. Those files are removed a week
 * after they were made, at start and each time another one is kept; anything saved to the phone
 * or named otherwise stays.
 */
object MakoKeptSpeech {
    const val KEEP_DAYS = 7
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private val NAME = Regex("speech-\\d{8}-\\d{6}\\.wav")

    /** The name for a line spoken at [atMs]. */
    fun nameFor(atMs: Long = System.currentTimeMillis()): String =
        "speech-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(atMs)) + ".wav"

    fun isKeptSpeech(name: String): Boolean = NAME.matches(name)

    /** Whether a kept line named [name], last written at [modifiedMs], is due to go at [nowMs]. */
    fun expired(name: String, modifiedMs: Long, nowMs: Long): Boolean =
        isKeptSpeech(name) && modifiedMs > 0 && nowMs - modifiedMs > KEEP_DAYS * DAY_MS

    /** Removes the expired lines from every chat's attachments; answers how many went. */
    fun sweep(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        val dirs = mutableListOf<File>()
        File(context.applicationContext.filesDir, "minis-sessions").listFiles()?.forEach { session ->
            File(session, "attachments").takeIf { it.isDirectory }?.let { dirs += it }
        }
        runCatching { PRootKernel.resolveHostPath("/var/minis/attachments") }.getOrNull()
            ?.takeIf { it.isDirectory }?.let { dirs += it }
        var gone = 0
        for (dir in dirs.distinctBy { it.absolutePath }) {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && expired(f.name, f.lastModified(), nowMs) && f.delete()) gone++
            }
        }
        if (gone > 0) AppLogger.info("MakoKeptSpeech", "removed $gone spoken line(s) older than $KEEP_DAYS days")
        return gone
    }
}
