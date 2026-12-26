package io.github.nanomuse.speech.gsv

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * makoMuse: voices exported before the decoders took top_k and temperature as inputs carry
 * graphs with 15 and 1.0 traced in. The graphs are the same for every voice (the weights are in
 * separate files, at the same places), so the app swaps those two files for its own copies
 * under [ASSET_DIR] the first time such a voice loads, and the person need not export again.
 */
object GsvGraphs {
    const val ASSET_DIR = "makomuse/gsv_graphs"

    // SHA-256 of the decoders scripts/gsv/graphs held before the change
    private val OLD = mapOf(
        "t2s_first_stage_decoder_fp32.onnx" to "868f395999508905128c5325c5db4f4b37b2e70e04d6e2719fec64cbb60ee7f9",
        "t2s_stage_decoder_fp32.onnx" to "3f02881c517423deb610f86d5441bd9825937c5069f3887cacefa1e9dc403b0d",
    )

    /** Swaps [dir]'s old decoders for the app's; returns the names swapped. */
    fun upgrade(dir: File, old: Map<String, String> = OLD, open: (String) -> InputStream): List<String> {
        val swapped = ArrayList<String>()
        for ((name, oldSha) in old) {
            val f = File(dir, name)
            if (!f.isFile || sha256(f) != oldSha) continue
            val tmp = File(dir, "$name.new")
            open("$ASSET_DIR/$name").use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(f)) {
                tmp.delete()
                error("could not update $name")
            }
            swapped += name
        }
        return swapped
    }

    internal fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
