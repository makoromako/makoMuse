package io.github.nanomuse.avatar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.openminis.app.logging.AppLogger
import io.github.nanomuse.avatar.MakoClipLibrary.Clip
import io.github.nanomuse.avatar.MakoClipLibrary.Condition
import io.github.nanomuse.avatar.MakoClipLibrary.Library
import io.github.nanomuse.avatar.MakoClipLibrary.Trigger
import io.github.nanomuse.ui.avatar.AgentMood
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * makoMuse: the clip library on this phone ([MakoClipLibrary]): `files/mako_clips/library.json`,
 * each clip as `<sha256>.mp4` with its first frame as `<sha256>.png`, Moo's own clips from the
 * app's resources. The avatar asks [choose] what to play; the chat tells it how a reply ended
 * through [beginCall].
 */
object MakoClips {
    private const val TAG = "MakoClips"

    private val _library = MutableStateFlow(MakoClipLibrary.defaults())
    val library: StateFlow<Library> = _library

    @Volatile private var root: File? = null
    private val posters = ConcurrentHashMap<String, ImageBitmap>()

    /** Told when the library changed here, for the backup ([io.github.nanomuse.sync.MakoClipsSync]). */
    @Volatile var onChanged: (() -> Unit)? = null

    fun init(context: Context) {
        val dir = File(context.filesDir, "mako_clips").apply { mkdirs() }
        root = dir
        val saved = runCatching { MakoClipLibrary.fromJson(JSONObject(libFile(dir).readText())) }.getOrNull()
        if (saved != null) _library.value = saved
    }

    private fun libFile(dir: File) = File(dir, "library.json")

    fun file(id: String): File? = root?.let { File(it, "$id.mp4") }
    private fun posterFile(id: String): File? = root?.let { File(it, "$id.png") }

    /** A clip's file is here (Moo's own always are). */
    fun available(clip: Clip): Boolean = clip.isBuiltin || file(clip.id)?.isFile == true

    /** Moo's mood for one of its own clips. */
    fun builtinMood(clip: Clip): AgentMood? = when (clip.builtin) {
        "idle" -> AgentMood.IDLE
        "working" -> AgentMood.WORKING
        "waiting" -> AgentMood.WAITING
        "happy" -> AgentMood.HAPPY
        "error" -> AgentMood.ERROR
        else -> null
    }

    /** A clip's first frame, for the still under it; null for Moo's own (its mood's picture is the still). */
    fun poster(clip: Clip): ImageBitmap? {
        if (clip.isBuiltin) return null
        posters[clip.id]?.let { return it }
        val f = posterFile(clip.id)?.takeIf { it.isFile } ?: return null
        val b = runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull() ?: return null
        posters[clip.id] = b
        return b
    }

    // ── changes ─────────────────────────────────────────────────────────

    /** Changes the library here: saved, shown, and backed up a little later. */
    fun update(transform: (Library) -> Library) {
        val next = synchronized(this) {
            val n = transform(_library.value)
            write(n)
            _library.value = n
            n
        }
        AppLogger.info(TAG, "library: ${next.conditions.size} conditions, ${next.clips.size} clips")
        onChanged?.invoke()
    }

    /** The relay's library taken whole (the backup); not sent back. */
    fun replace(lib: Library) {
        synchronized(this) {
            write(lib)
            _library.value = lib
        }
    }

    private fun write(lib: Library) {
        val dir = root ?: return
        val tmp = File(dir, "library.json.tmp")
        tmp.writeText(MakoClipLibrary.toJson(lib).toString())
        if (!tmp.renameTo(libFile(dir))) {
            libFile(dir).writeText(tmp.readText())
            tmp.delete()
        }
        // files no clip names any more; a fresh one may be an import or a download about to be named
        val keep = lib.clips.filter { !it.isBuiltin }.map { it.id }.toSet()
        val settled = System.currentTimeMillis() - 10 * 60_000L
        dir.listFiles()?.forEach { f ->
            val id = f.name.substringBefore('.')
            if ((f.name.endsWith(".mp4") || f.name.endsWith(".png")) && id.length == 64 && id !in keep && f.lastModified() < settled) {
                f.delete()
                posters.remove(id)
            }
        }
    }

    // ── what plays ──────────────────────────────────────────────────────

    fun triggerOf(mood: AgentMood): Trigger = when (mood) {
        AgentMood.IDLE -> Trigger.REST
        AgentMood.WORKING -> Trigger.WORKING
        AgentMood.WAITING -> Trigger.WAITING
        AgentMood.HAPPY -> Trigger.DONE
        AgentMood.ERROR -> Trigger.ERROR
    }

    /**
     * The clip for [mood] this time, by share; for a finished reply, the clip of the reply
     * condition it matched first. [mooFace] says whether Moo's own clips may play (not over a
     * face of the person's own). Null: the library has nothing for it, the face plays as before.
     */
    fun choose(lib: Library, mood: AgentMood, mooFace: Boolean, roll: Double = Random.nextDouble()): Clip? {
        val usable: (Clip) -> Boolean = { (mooFace || !it.isBuiltin) && available(it) }
        if (mood == AgentMood.HAPPY) {
            reaction(lib, usable)?.let { c -> MakoClipLibrary.pick(MakoClipLibrary.poolOf(lib, c.id, usable), roll)?.let { return it } }
        }
        return MakoClipLibrary.pick(MakoClipLibrary.pool(lib, triggerOf(mood), usable), roll)
    }

    /** Whether [mood] has anything in the library to play. */
    fun has(lib: Library, mood: AgentMood, mooFace: Boolean): Boolean {
        val usable: (Clip) -> Boolean = { (mooFace || !it.isBuiltin) && available(it) }
        if (MakoClipLibrary.pool(lib, triggerOf(mood), usable).isNotEmpty()) return true
        return mood == AgentMood.HAPPY && reaction(lib, usable) != null
    }

    // ── how the last reply ended ────────────────────────────────────────

    @Volatile private var latestCall: MakoReplyTag? = null

    /** A model call starts: its text goes through the returned filter, which also remembers the tag. */
    fun beginCall(): MakoReplyTag = MakoReplyTag().also { latestCall = it }

    /** The reply condition the last reply matched, while it is fresh (a minute). */
    private fun reaction(lib: Library, usable: (Clip) -> Boolean): Condition? {
        val call = latestCall ?: return null
        if (System.currentTimeMillis() - call.lastAt > 60_000) return null
        return MakoClipLibrary.replyMatch(lib, call.text, call.tag) { c -> MakoClipLibrary.poolOf(lib, c.id, usable).isNotEmpty() }
    }

    /** The paragraph that tells the agent about the reply conditions, or null. */
    fun promptParagraph(): String? {
        val lib = _library.value
        return MakoClipLibrary.promptParagraph(lib) { c -> MakoClipLibrary.poolOf(lib, c.id) { available(it) }.isNotEmpty() }
    }

    // ── bringing clips in ───────────────────────────────────────────────

    sealed class Added {
        data class Ok(val clip: Clip) : Added()
        data class Refused(val why: OwnClip.Refusal, val probe: OwnClip.Probe, val name: String) : Added()
        data class Failed(val name: String, val message: String) : Added()
    }

    /** A video from the picker, checked as the face's own clips are (H.264, 15 s, 30 MB), copied in. */
    fun import(context: Context, uri: Uri, conditionId: String): Added {
        val name = displayName(context, uri)
        val probe = OwnClip.probe(context, uri)
        OwnClip.check(probe)?.let { return Added.Refused(it, probe, name) }
        val dir = root ?: return Added.Failed(name, "no folder")
        val tmp = File(dir, "import-${System.nanoTime()}.tmp")
        try {
            val copied = context.contentResolver.openInputStream(uri)?.use { OwnClip.copyBounded(it, tmp) }
                ?: return Added.Refused(OwnClip.Refusal.TOO_LARGE, probe.copy(bytes = null), name)
            val sha = sha256(tmp)
            val dst = File(dir, "$sha.mp4")
            if (dst.isFile) tmp.delete() else if (!tmp.renameTo(dst)) { tmp.copyTo(dst, overwrite = true); tmp.delete() }
            writePoster(sha, dst)
            return Added.Ok(Clip(sha, conditionId, 100, name, probe.durationMs ?: 0L, copied))
        } catch (e: Exception) {
            tmp.delete()
            AppLogger.warning(TAG, "import: ${e.message}")
            return Added.Failed(name, e.message ?: "cannot read")
        }
    }

    /** A clip the backup brought down: checked against its hash, then kept like an imported one. */
    fun adoptDownloaded(sha: String, tmp: File): Boolean {
        val dir = root ?: return false
        if (sha256(tmp) != sha) { tmp.delete(); return false }
        val dst = File(dir, "$sha.mp4")
        if (!dst.isFile && !tmp.renameTo(dst)) { tmp.copyTo(dst, overwrite = true) }
        tmp.delete()
        writePoster(sha, dst)
        return true
    }

    fun downloadTarget(sha: String): File? = root?.let { File(it, "download-$sha.tmp") }

    private fun writePoster(sha: String, clip: File) {
        val out = posterFile(sha) ?: return
        if (out.isFile) return
        val frame: Bitmap? = runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(clip.path)
                r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } finally {
                r.release()
            }
        }.getOrNull()
        if (frame != null) runCatching { FileOutputStream(out).use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }.getOrNull()?.take(120) ?: "Clip"

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
