package io.github.nanomuse.speech.gsv

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * makoMuse: voices exported with an older export script carry older decoder graphs: with top_k,
 * top_p and temperature traced in as 15, 1 and 1 (or, for a few hours, without top_p), and with
 * Genie's random draw, which picked unlikely tokens far too often (with a top_k of 1, a token of
 * probability 0 half the time). The graphs are the same for every voice (the weights are in
 * separate files, at the same places), so the app swaps those two files for its own copies
 * under [ASSET_DIR] the first time such a voice loads, and the person need not export again.
 */
object GsvGraphs {
    const val ASSET_DIR = "makomuse/gsv_graphs"

    // SHA-256 of the decoders scripts/gsv/graphs held before: as traced, with top_k and
    // temperature, then with top_p too (all three with Genie's draw)
    private val OLD = mapOf(
        "t2s_first_stage_decoder_fp32.onnx" to setOf(
            "868f395999508905128c5325c5db4f4b37b2e70e04d6e2719fec64cbb60ee7f9",
            "85b484b01fad18f4a750075ac08fe672d061578ce513c8f6c6b1768e2640b587",
            "948afcfb76bf89ea86280ceb87587e4c747d2b166f0769bb185bd600df03a7c7",
        ),
        "t2s_stage_decoder_fp32.onnx" to setOf(
            "3f02881c517423deb610f86d5441bd9825937c5069f3887cacefa1e9dc403b0d",
            "202e7cb458c9e7a07009d28630aede10434232c5a7b0be7f5c7d5e28c6ada186",
            "f31da53ce099c8af19bad2f355b13f05d94af47eae99b720e3c59fce01c84752",
        ),
    )

    /** Swaps [dir]'s old decoders for the app's; returns the names swapped. */
    fun upgrade(dir: File, old: Map<String, Set<String>> = OLD, open: (String) -> InputStream): List<String> {
        val swapped = ArrayList<String>()
        for ((name, oldShas) in old) {
            val f = File(dir, name)
            if (!f.isFile || sha256(f) !in oldShas) continue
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
