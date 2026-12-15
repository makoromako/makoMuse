package io.github.nanomuse.avatar

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * makoMuse: the avatar's clip library, as data. Conditions say when clips play; clips belong to
 * one condition each and carry a share (a percent) of how often they are picked when their
 * condition comes up. All of it is the person's to change: names, what starts a condition,
 * the words and descriptions of the reply conditions, the clips and their shares.
 *
 * A condition starts on one of the app's moments ([Trigger]): nothing running (rest), working,
 * waiting for you, a reply finished, something went wrong; or on a reply that matches it, by
 * its description (the agent tags its reply, see [MakoReplyTag]) or by its words, either one
 * being enough. Reply conditions are tried from the top of the list; the first that matches and
 * has a clip plays instead of the finished-reply clip.
 *
 * Pure: [MakoClips] keeps it on disk and plays it, [io.github.nanomuse.sync.MakoClipsSync] backs it up.
 */
object MakoClipLibrary {
    const val VERSION = 1
    const val BUILTIN_PREFIX = "builtin:"

    enum class Trigger(val key: String) {
        REST("rest"), WORKING("working"), WAITING("waiting"), DONE("done"), ERROR("error"), REPLY("reply");

        companion object {
            fun of(key: String?): Trigger? = entries.firstOrNull { it.key == key }
        }
    }

    data class Condition(
        val id: String,
        val name: String,
        val trigger: Trigger,
        val description: String = "",
        val words: List<String> = emptyList(),
        val enabled: Boolean = true,
    )

    /** A clip: [id] is its file's SHA-256, or `builtin:<mood>` for one of Moo's own. */
    data class Clip(
        val id: String,
        val conditionId: String,
        val weight: Int,
        val label: String,
        val durationMs: Long = 0,
        val bytes: Long = 0,
    ) {
        val isBuiltin: Boolean get() = id.startsWith(BUILTIN_PREFIX)
        val builtin: String? get() = if (isBuiltin) id.removePrefix(BUILTIN_PREFIX) else null
    }

    data class Library(val conditions: List<Condition>, val clips: List<Clip>) {
        fun clipsOf(conditionId: String): List<Clip> = clips.filter { it.conditionId == conditionId }
        fun condition(id: String): Condition? = conditions.firstOrNull { it.id == id }
    }

    /** Moo's five clips, one condition each, and an example reply condition waiting for a clip. */
    fun defaults(): Library = Library(
        conditions = listOf(
            Condition("rest", "At rest", Trigger.REST),
            Condition("working", "Working", Trigger.WORKING),
            Condition("waiting", "Waiting for you", Trigger.WAITING),
            Condition("done", "Done", Trigger.DONE),
            Condition("wrong", "Something went wrong", Trigger.ERROR),
            Condition(
                "agree", "Agree", Trigger.REPLY,
                description = "you agree with the person or say yes",
                words = listOf("yes", "sure", "agreed", "absolutely", "sounds good"),
            ),
        ),
        clips = listOf(
            Clip(BUILTIN_PREFIX + "idle", "rest", 100, "Moo at rest"),
            Clip(BUILTIN_PREFIX + "working", "working", 100, "Moo working"),
            Clip(BUILTIN_PREFIX + "waiting", "waiting", 100, "Moo waiting"),
            Clip(BUILTIN_PREFIX + "happy", "done", 100, "Moo done"),
            Clip(BUILTIN_PREFIX + "error", "wrong", 100, "Moo, something went wrong"),
        ),
    )

    // ── JSON ────────────────────────────────────────────────────────────

    fun toJson(lib: Library): JSONObject {
        val conditions = JSONArray()
        lib.conditions.forEach { c ->
            conditions.put(
                JSONObject()
                    .put("id", c.id)
                    .put("name", c.name)
                    .put("trigger", c.trigger.key)
                    .put("description", c.description)
                    .put("words", JSONArray(c.words))
                    .put("enabled", c.enabled),
            )
        }
        val clips = JSONArray()
        lib.clips.forEach { c ->
            clips.put(
                JSONObject()
                    .put("id", c.id)
                    .put("condition", c.conditionId)
                    .put("weight", c.weight)
                    .put("label", c.label)
                    .put("duration_ms", c.durationMs)
                    .put("bytes", c.bytes),
            )
        }
        return JSONObject().put("v", VERSION).put("conditions", conditions).put("clips", clips)
    }

    /** The library in [o], or null when it is not one this version reads. Bad entries are dropped. */
    fun fromJson(o: JSONObject): Library? {
        if (o.optInt("v", 0) !in 1..VERSION) return null
        val conditions = ArrayList<Condition>()
        val cs = o.optJSONArray("conditions") ?: return null
        for (i in 0 until cs.length()) {
            val c = cs.optJSONObject(i) ?: continue
            val id = c.optString("id", "").trim()
            val trigger = Trigger.of(c.optString("trigger")) ?: continue
            if (id.isEmpty() || conditions.any { it.id == id }) continue
            val words = c.optJSONArray("words")?.let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() } }.orEmpty()
            conditions.add(
                Condition(
                    id = id,
                    name = c.optString("name", "").trim().ifEmpty { "Untitled" }.take(60),
                    trigger = trigger,
                    description = c.optString("description", "").trim().take(300),
                    words = words.take(50),
                    enabled = c.optBoolean("enabled", true),
                ),
            )
        }
        val ids = conditions.map { it.id }.toSet()
        val clips = ArrayList<Clip>()
        val ks = o.optJSONArray("clips") ?: JSONArray()
        for (i in 0 until ks.length()) {
            val k = ks.optJSONObject(i) ?: continue
            val id = k.optString("id", "").trim()
            val cond = k.optString("condition", "")
            if (id.isEmpty() || cond !in ids || clips.any { it.id == id && it.conditionId == cond }) continue
            if (!id.startsWith(BUILTIN_PREFIX) && !SHA256.matches(id)) continue
            clips.add(
                Clip(
                    id = id,
                    conditionId = cond,
                    weight = k.optInt("weight", 100).coerceIn(0, 100),
                    label = k.optString("label", "").take(120),
                    durationMs = k.optLong("duration_ms", 0),
                    bytes = k.optLong("bytes", 0),
                ),
            )
        }
        return Library(conditions, clips)
    }

    private val SHA256 = Regex("^[0-9a-f]{64}$")

    // ── which clip plays ────────────────────────────────────────────────

    /**
     * The clips that can play for [trigger]: those of the first enabled condition, from the top,
     * that it starts and that has a clip [usable] here (a file that is here; Moo's own only while
     * the face is Moo's). One condition's clips only, so its shares are its own: two conditions
     * on the same moment never mix their percentages.
     */
    fun pool(lib: Library, trigger: Trigger, usable: (Clip) -> Boolean): List<Clip> {
        for (c in lib.conditions) {
            if (!c.enabled || c.trigger != trigger) continue
            val clips = poolOf(lib, c.id, usable)
            if (clips.isNotEmpty()) return clips
        }
        return emptyList()
    }

    fun poolOf(lib: Library, conditionId: String, usable: (Clip) -> Boolean): List<Clip> =
        lib.clips.filter { it.conditionId == conditionId && usable(it) }

    /** One of [clips] by share; [roll] is uniform in [0, 1). Shares of 0 never play unless all are 0. */
    fun pick(clips: List<Clip>, roll: Double): Clip? {
        if (clips.isEmpty()) return null
        val total = clips.sumOf { it.weight.coerceAtLeast(0) }
        if (total <= 0) return clips[(roll * clips.size).toInt().coerceIn(0, clips.size - 1)]
        var at = roll * total
        for (c in clips) {
            val w = c.weight.coerceAtLeast(0)
            if (w == 0) continue
            if (at < w) return c
            at -= w
        }
        return clips.last { it.weight > 0 }
    }

    /** Each clip's chance in percent, as [pick] gives it. */
    fun chances(clips: List<Clip>): List<Int> {
        val total = clips.sumOf { it.weight.coerceAtLeast(0) }
        if (total <= 0) return clips.map { if (clips.isEmpty()) 0 else 100 / clips.size }
        return clips.map { Math.round(it.weight.coerceAtLeast(0) * 100.0 / total).toInt() }
    }

    /**
     * One condition's shares after the clip at [index] is set to [value]: the others take the
     * rest of 100 in the proportions they had (evenly when they had none), so a condition's
     * shares always add up to 100. A lone clip always has 100.
     */
    fun setShare(weights: List<Int>, index: Int, value: Int): List<Int> {
        if (weights.size <= 1) return weights.map { 100 }
        val v = value.coerceIn(0, 100)
        val others = weights.indices.filter { it != index }
        val parts = fill(others.map { weights[it].coerceAtLeast(0).toDouble() }, 100 - v)
        val out = weights.toMutableList()
        out[index] = v
        others.forEachIndexed { k, i -> out[i] = parts[k] }
        return out
    }

    /** [weights] scaled to add up to 100 (after a clip was taken out), evenly when all were 0. */
    fun rescale(weights: List<Int>): List<Int> = fill(weights.map { it.coerceAtLeast(0).toDouble() }, 100)

    /** Whole numbers in the proportions of [parts] that add up to [total] (largest remainders first). */
    private fun fill(parts: List<Double>, total: Int): List<Int> {
        if (parts.isEmpty()) return emptyList()
        val sum = parts.sum()
        val exact = if (sum > 0) parts.map { it * total / sum } else parts.map { total.toDouble() / parts.size }
        val out = exact.map { kotlin.math.floor(it).toInt() }.toMutableList()
        var left = total - out.sum()
        exact.indices.sortedByDescending { exact[it] - out[it] }.forEach { if (left > 0) { out[it]++; left-- } }
        return out
    }

    /** [n] shares that add up to 100, the first ones taking the remainder. */
    fun evenShares(n: Int): List<Int> {
        if (n <= 0) return emptyList()
        val base = 100 / n
        val extra = 100 - base * n
        return List(n) { base + if (it < extra) 1 else 0 }
    }

    /** The tag the agent writes for [c]: its name, lower case, spaces as hyphens. */
    fun tagName(c: Condition): String = normalize(c.name)

    fun normalize(s: String): String =
        s.trim().lowercase(Locale.ROOT).replace(Regex("[\\s_]+"), "-").replace(Regex("[^\\p{L}\\p{N}-]"), "")

    /** Whether [text] has one of [words] as a whole word or phrase, any case. */
    fun wordsMatch(text: String, words: List<String>): Boolean = words.any { w ->
        val t = w.trim()
        t.isNotEmpty() && Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(t) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).containsMatchIn(text)
    }

    /**
     * The reply condition that [text] (with the agent's [tag], if it wrote one) starts: the
     * first, from the top, that is on, has a clip ([hasClip]) and matches by tag or by words.
     */
    fun replyMatch(lib: Library, text: String, tag: String?, hasClip: (Condition) -> Boolean): Condition? {
        val t = tag?.let { normalize(it) }?.takeIf { it.isNotEmpty() }
        return lib.conditions.firstOrNull { c ->
            c.enabled && c.trigger == Trigger.REPLY && hasClip(c) &&
                ((t != null && c.description.isNotBlank() && tagName(c) == t) || wordsMatch(text, c.words))
        }
    }

    /** What the agent is told, when some reply condition has a description and a clip; else null. */
    fun promptParagraph(lib: Library, hasClip: (Condition) -> Boolean): String? {
        val rows = lib.conditions.filter { it.enabled && it.trigger == Trigger.REPLY && it.description.isNotBlank() && hasClip(it) }
        if (rows.isEmpty()) return null
        return buildString {
            append("Your face in the app reacts to replies. When one of these fits the reply you are writing, ")
            append("end the reply with its tag exactly as shown; the app hides the tag. Leave it out when none fits.\n")
            rows.forEach { append("- <mood:").append(tagName(it)).append(">: ").append(it.description.trim()).append('\n') }
        }.trimEnd()
    }
}

/**
 * makoMuse: takes the agent's `<mood:name>` tag out of a reply as it streams, whatever the
 * chunks, and keeps the rest of the text and the tag for [MakoClipLibrary.replyMatch]. One per
 * model call; [feed] returns the text to show.
 */
class MakoReplyTag {
    private val held = StringBuilder()
    private val seen = StringBuilder()

    @Volatile var tag: String? = null
        private set

    @Volatile var lastAt: Long = System.currentTimeMillis()
        private set

    /** The reply's text so far, without the tag. */
    val text: String get() = synchronized(this) { seen.toString() }

    fun feed(delta: String): String = synchronized(this) {
        lastAt = System.currentTimeMillis()
        val out = StringBuilder()
        for (ch in delta) {
            if (held.isEmpty()) {
                if (ch == '<') held.append(ch) else out.append(ch)
                continue
            }
            held.append(ch)
            val h = held.toString()
            if (h.length <= PREFIX.length) {
                if (!PREFIX.startsWith(h.lowercase(Locale.ROOT))) release(out)
                continue
            }
            when {
                ch == '>' -> {
                    tag = h.substring(PREFIX.length, h.length - 1).trim()
                    held.clear()
                }
                ch == '\n' || ch == '<' || h.length > PREFIX.length + 48 -> release(out)
            }
        }
        seen.append(out)
        return out.toString()
    }

    /** A false start: what was held goes out, except a last `<` that may begin the real tag. */
    private fun release(out: StringBuilder) {
        val h = held.toString()
        held.clear()
        if (h.length > 1 && h.endsWith('<')) {
            out.append(h, 0, h.length - 1)
            held.append('<')
        } else {
            out.append(h)
        }
    }

    private companion object {
        const val PREFIX = "<mood:"
    }
}
