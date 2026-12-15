package io.github.nanomuse.sandbox

import android.content.Context
import android.media.MediaScannerConnection
import android.util.Log
import android.webkit.MimeTypeMap
import com.openminis.app.sandbox.PRootKernel
import com.openminis.app.sandbox.PersistentShell
import com.openminis.app.sandbox.RootfsManager
import java.io.File
import java.util.concurrent.Executors

/**
 * makoMuse: mounted folders that the shell really writes into.
 *
 * A chat's shell is started once with its `-b` binds, so a folder mounted after the chat began
 * was not bound in it: `/var/minis/mounts/<name>` was the empty stand-in directory inside the
 * rootfs, and `cp` there never reached the folder on the phone, while the file tools (which read
 * [PRootKernel.bindMounts]) did. Here:
 * - [desired] is the set of binds a shell should have, taken from the same map the file tools
 *   use, so the two never disagree;
 * - [isCurrent] tells a shell started with another set, which is then started again;
 * - [rescueStranded] moves what was written into a stand-in while unbound to the real folder;
 * - [indexNewMedia] tells Android's media index about pictures, clips and sounds a command just
 *   wrote into a mounted folder, so they show in the Gallery and not only in a file manager.
 */
object MakoMounts {
    private const val TAG = "MakoMounts"
    const val PREFIX = "/var/minis/mounts/"

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "mako-mounts").apply { isDaemon = true } }

    /**
     * The placeholder for an in-app command (`nanomuse-media`, `minis-model-use`, ...). The sandbox
     * hands the command to the app before this runs, so when it does run that hand-over failed:
     * it says which command and fails with 127, so a caller can never mistake it for success.
     */
    fun loudStub(name: String): String =
        "#!/bin/sh\n" +
            "echo \"$name: this command runs inside the app, and the sandbox did not hand it over. " +
            "Start a new chat or reopen the app, then try again.\" >&2\n" +
            "exit 127\n"

    /** Linux path to host path for every mounted folder that resolves to a path on the phone. */
    fun desired(): Map<String, String> {
        val store = PRootKernel.mountedFoldersStore ?: return emptyMap()
        return store.entries.value.mapNotNull { e ->
            val linux = PREFIX + e.name
            val host = PRootKernel.bindMounts[linux] ?: e.resolvedHostPath ?: return@mapNotNull null
            linux to host
        }.toMap()
    }

    /** Whether [shell] was started with the mounted folders as they are now. */
    fun isCurrent(shell: PersistentShell): Boolean = shell.mkExternalMounts() == desired()

    /**
     * Moves what sits in a stand-in directory (written while its folder was not bound) into the
     * folder on the phone. A name the folder already has is left where it is, never overwritten;
     * a folder the person made read-only gets nothing.
     */
    fun rescueStranded(context: Context) {
        val store = PRootKernel.mountedFoldersStore ?: return
        val rootfs = runCatching { RootfsManager.getInstance(context).rootfsDir }.getOrNull() ?: return
        val writable = store.entries.value.filter { it.effectiveWritable }.map { it.name }.toSet()
        for ((linux, host) in desired()) {
            val name = linux.removePrefix(PREFIX)
            if (name !in writable) continue
            val standIn = File(rootfs, "var/minis/mounts/$name")
            val target = File(host)
            val stranded = standIn.listFiles().orEmpty()
            if (stranded.isEmpty() || !target.isDirectory) continue
            var moved = 0
            for (f in stranded) {
                val dest = File(target, f.name)
                if (dest.exists()) {
                    Log.w(TAG, "$name: ${f.name} is already in the folder; the stranded copy stays in the sandbox")
                    continue
                }
                runCatching {
                    f.copyRecursively(dest, overwrite = false)
                    f.deleteRecursively()
                    moved++
                }.onFailure { Log.w(TAG, "$name: could not move ${f.name}: ${it.message}") }
            }
            if (moved > 0) {
                Log.i(TAG, "$name: $moved stranded item(s) moved to $host")
                index(context, target, 0L)
            }
        }
    }

    /** After a command: the media files changed since [sinceMs] in [mounts] go into Android's media index. */
    fun indexNewMedia(context: Context, mounts: Map<String, String>, sinceMs: Long) {
        if (mounts.isEmpty()) return
        val app = context.applicationContext
        worker.execute {
            for (host in mounts.values) runCatching { index(app, File(host), sinceMs - 2_000L) }
        }
    }

    private const val MAX_VISITED = 5_000
    private const val MAX_DEPTH = 4

    private fun index(context: Context, dir: File, sinceMs: Long) {
        if (!dir.isDirectory) return
        val found = ArrayList<String>()
        val mimes = ArrayList<String?>()
        var visited = 0
        dir.walkTopDown().maxDepth(MAX_DEPTH).forEach { f ->
            if (++visited > MAX_VISITED) return@forEach
            if (!f.isFile || f.lastModified() < sinceMs) return@forEach
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase())
            if (mime != null && (mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/"))) {
                found += f.absolutePath
                mimes += mime
            }
        }
        if (found.isEmpty()) return
        MediaScannerConnection.scanFile(context, found.toTypedArray(), mimes.toTypedArray(), null)
        Log.i(TAG, "indexed ${found.size} media file(s) in ${dir.path}")
    }
}
