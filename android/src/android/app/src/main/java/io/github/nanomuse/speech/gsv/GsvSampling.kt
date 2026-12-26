package io.github.nanomuse.speech.gsv

import java.io.File

/**
 * makoMuse: how a GPT-SoVITS voice picks each sound, the three knobs of GPT-SoVITS's web app.
 * [topK] is how many of the likeliest next sounds it chooses among (1 always takes the
 * likeliest); [topP] keeps only the likeliest ones that together make up that share of the
 * chances (1 keeps all, 0 only the likeliest); [temperature] below 1 leans further towards the
 * likely ones. Lower values give steadier takes, higher ones more varied. Kept per voice in its
 * folder; the defaults are the web app's, 15, 1 and 1.
 */
data class GsvSampling(
    val topK: Int = DEFAULT_TOP_K,
    val temperature: Float = DEFAULT_TEMPERATURE,
    val topP: Float = DEFAULT_TOP_P,
) {

    /** Within the web app's ranges, top_p and temperature to two decimals. */
    fun clamped(): GsvSampling = GsvSampling(
        topK.coerceIn(1, MAX_TOP_K),
        Math.round(temperature.coerceIn(MIN_TEMPERATURE, MAX_TEMPERATURE) * 100) / 100f,
        Math.round(topP.coerceIn(0f, 1f) * 100) / 100f,
    )

    companion object {
        const val DEFAULT_TOP_K = 15
        const val DEFAULT_TEMPERATURE = 1f
        const val DEFAULT_TOP_P = 1f
        const val MAX_TOP_K = 100
        const val MIN_TEMPERATURE = 0.05f
        const val MAX_TEMPERATURE = 1f
        val DEFAULT = GsvSampling()

        /** The file in a voice's folder; absent while the defaults apply. */
        const val FILE = "sampling.txt"

        fun read(dir: File): GsvSampling {
            val f = File(dir, FILE)
            if (!f.isFile) return DEFAULT
            val values = runCatching {
                f.readLines().mapNotNull { line ->
                    val i = line.indexOf('=')
                    if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
                }.toMap()
            }.getOrDefault(emptyMap())
            return GsvSampling(
                values["top_k"]?.toIntOrNull() ?: DEFAULT_TOP_K,
                values["temperature"]?.toFloatOrNull() ?: DEFAULT_TEMPERATURE,
                values["top_p"]?.toFloatOrNull() ?: DEFAULT_TOP_P,
            ).clamped()
        }

        fun write(dir: File, sampling: GsvSampling) {
            val s = sampling.clamped()
            val f = File(dir, FILE)
            if (s == DEFAULT) {
                f.delete()
                return
            }
            f.writeText("top_k=${s.topK}\ntop_p=${s.topP}\ntemperature=${s.temperature}\n")
        }
    }
}
