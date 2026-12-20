package io.github.nanomuse.avatar

import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import com.openminis.app.sandbox.offload.OffloadArgs
import com.openminis.app.sandbox.offload.OffloadOutput
import io.github.nanomuse.avatar.MakoClipLibrary.Trigger
import org.json.JSONArray
import org.json.JSONObject

/**
 * makoMuse: `mako-clips`, the agent's view of the clips its face plays in the app (the clip
 * library on Settings → Avatar): each condition, the moment or reply that starts it, its clips
 * and how often each plays, and the reply tags that pick one. Read only; the person edits the
 * library on the Avatar page.
 */
class MakoClipsOffloadHandler : NativeOffloadHandler {

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1), setOf("help", "h"))
        val sub = args.positional.firstOrNull() ?: "list"
        if (args.hasFlag("h", "help") || sub == "help") return NativeOffloadResult(0, HELP)
        val body = when (sub) {
            "list" -> list()
            "tags" -> tags()
            else -> return NativeOffloadResult(2, "mako-clips: unknown command '$sub'\n$HELP")
        }
        return NativeOffloadResult(0, OffloadOutput.formatBody(body.toString(2), args) + "\n")
    }

    private fun list(): JSONObject {
        val lib = MakoClips.library.value
        // the condition that plays for each moment: the first enabled one with a clip that is here
        val playing = Trigger.entries.filter { it != Trigger.REPLY }.associateWith { t ->
            lib.conditions.firstOrNull { c -> c.enabled && c.trigger == t && MakoClipLibrary.poolOf(lib, c.id) { MakoClips.available(it) }.isNotEmpty() }?.id
        }
        val conditions = JSONArray()
        lib.conditions.forEach { c ->
            val clips = lib.clipsOf(c.id)
            val chances = MakoClipLibrary.chances(clips)
            val list = JSONArray()
            clips.forEachIndexed { i, clip ->
                list.put(
                    JSONObject()
                        .put("label", clip.label.ifBlank { clip.builtin ?: clip.id.take(12) })
                        .put("kind", if (clip.isBuiltin) "moo" else "own")
                        .put("seconds", Math.round(clip.durationMs / 100.0) / 10.0)
                        .put("share_percent", chances.getOrElse(i) { 0 })
                        .put("on_this_phone", MakoClips.available(clip)),
                )
            }
            val o = JSONObject()
                .put("name", c.name)
                .put("starts_on", WHEN[c.trigger] ?: c.trigger.key)
                .put("enabled", c.enabled)
                .put("clips", list)
            if (c.trigger == Trigger.REPLY) {
                o.put("tag", "<mood:${MakoClipLibrary.tagName(c)}>")
                if (c.description.isNotBlank()) o.put("when_to_use", c.description.trim())
                if (c.words.isNotEmpty()) o.put("also_when_reply_has", JSONArray(c.words))
            } else {
                o.put("plays_now_for_this_moment", playing[c.trigger] == c.id)
            }
            conditions.put(o)
        }
        return JSONObject()
            .put("conditions", conditions)
            .put("note", "A condition plays one of its own clips by share. For a moment the first enabled condition with a clip plays; for a reply, end it with the condition's tag, or its words match the reply. The person edits this on Settings → Avatar.")
    }

    private fun tags(): JSONObject {
        val lib = MakoClips.library.value
        val rows = JSONArray()
        lib.conditions.filter { it.enabled && it.trigger == Trigger.REPLY }.forEach { c ->
            val hasClip = MakoClipLibrary.poolOf(lib, c.id) { MakoClips.available(it) }.isNotEmpty()
            rows.put(
                JSONObject()
                    .put("tag", "<mood:${MakoClipLibrary.tagName(c)}>")
                    .put("when_to_use", c.description.trim())
                    .put("has_a_clip", hasClip),
            )
        }
        return JSONObject()
            .put("tags", rows)
            .put("how", "End a reply with one tag, exactly as written, when it fits; the app hides it and plays that condition's clip. A tag without a clip plays nothing.")
    }

    private companion object {
        val WHEN = mapOf(
            Trigger.REST to "rest: no prompt or task running",
            Trigger.WORKING to "working: a reply or task is running",
            Trigger.WAITING to "waiting: the agent waits for the person (an approval or an answer)",
            Trigger.DONE to "done: a reply finished",
            Trigger.ERROR to "error: something went wrong",
            Trigger.REPLY to "reply: a finished reply that matches the tag or the words",
        )

        const val HELP = """mako-clips: the video clips your face in the app plays, and when (read only).

  mako-clips list    every condition, the moment or reply that starts it, its clips (label,
                     length, share) and which condition plays now for each moment
  mako-clips tags    the reply tags you can end a reply with, and whether each has a clip

The person adds clips and edits conditions on Settings → Avatar.
"""
    }
}
