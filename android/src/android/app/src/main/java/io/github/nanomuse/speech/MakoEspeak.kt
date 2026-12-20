package io.github.nanomuse.speech

import android.content.Context
import android.content.res.AssetManager
import java.io.File

/**
 * makoMuse: eSpeak NG, which turns text into the phonemes a Piper voice reads. sherpa-onnx 2.x
 * no longer carries it, so the app does: `libmako_espeak.so` (cpp/mako_espeak, eSpeak NG at a
 * pinned commit, GPL-3.0-or-later) and eSpeak NG's English data, which comes in the APK
 * (`assets/mako/espeak-ng-data`) and is copied to the app's files on first use and after an
 * update. Only English is carried; a voice for another language is refused when it is added.
 *
 * eSpeak NG keeps one global state, so every call goes through one lock.
 */
object MakoEspeak {

    private const val ASSETS = "mako/espeak-ng-data"
    private const val VERSION_ASSET = "mako/espeak-ng-data.version"

    private val lock = Any()
    private var loaded = false
    private var dir: String? = null
    private var voice: String? = null

    @JvmStatic private external fun nativeInit(dataDir: String): Int
    @JvmStatic private external fun nativeVoice(voice: String): Int
    @JvmStatic private external fun nativePhonemes(utf8: ByteArray): String?

    /** eSpeak NG's clauses for [text] in eSpeak voice [voiceName] ("en-us", "en-gb-x-rp", ...). */
    fun clauses(context: Context, voiceName: String, text: String): List<MakoPiper.Clause> = synchronized(lock) {
        start(context)
        if (voice != voiceName) {
            check(nativeVoice(voiceName) == 0) { "eSpeak NG has no voice \"$voiceName\"; this build carries English only" }
            voice = voiceName
        }
        val raw = nativePhonemes(text.toByteArray(Charsets.UTF_8)) ?: error("eSpeak NG ran out of memory")
        MakoPiper.parseClauses(raw)
    }

    /** Whether eSpeak NG here has voice [voiceName]. */
    fun hasVoice(context: Context, voiceName: String): Boolean = synchronized(lock) {
        runCatching {
            start(context)
            val ok = nativeVoice(voiceName) == 0
            voice = if (ok) voiceName else null
            ok
        }.getOrDefault(false)
    }

    private fun start(context: Context) {
        if (!loaded) {
            System.loadLibrary("mako_espeak")
            loaded = true
        }
        val d = dataDir(context).absolutePath
        if (dir != d) {
            check(nativeInit(d) == 0) { "eSpeak NG could not start" }
            dir = d
            voice = null
        }
    }

    /** The English data, copied out of the APK when it is not there yet or came with another build. */
    private fun dataDir(context: Context): File {
        val app = context.applicationContext ?: context
        val base = File(app.filesDir, "mako_espeak")
        val dst = File(base, "espeak-ng-data")
        val stamp = File(base, "version")
        val want = app.assets.open(VERSION_ASSET).bufferedReader().use { it.readText().trim() }
        if (stamp.isFile && stamp.readText().trim() == want && File(dst, "en_dict").isFile) return dst
        val tmp = File(base, ".copy").apply { deleteRecursively(); mkdirs() }
        copyAssets(app.assets, ASSETS, tmp)
        dst.deleteRecursively()
        check(tmp.renameTo(dst)) { "could not put eSpeak NG's data in place" }
        stamp.writeText(want)
        return dst
    }

    private fun copyAssets(am: AssetManager, path: String, to: File) {
        val children = am.list(path).orEmpty()
        if (children.isEmpty()) {
            to.parentFile?.mkdirs()
            am.open(path).use { input -> to.outputStream().use { input.copyTo(it) } }
        } else {
            to.mkdirs()
            for (child in children) copyAssets(am, "$path/$child", File(to, child))
        }
    }
}
