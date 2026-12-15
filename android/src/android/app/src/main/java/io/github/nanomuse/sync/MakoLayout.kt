package io.github.nanomuse.sync

import com.openminis.app.data.db.compositeEntryKey
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ModelGroup
import com.openminis.app.data.model.ProviderConfig
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

/**
 * makoMuse: the model layout an account keeps on its relay, as the `mako_layout` document.
 *
 * Provider sync carries each provider's key and the ids of its models, nothing more, so a fresh
 * install got the providers back with bare models: no groups, no defaults, no picks for the
 * Models page, no hidden models, and no capabilities (an image model looked like a chat model).
 * This is the rest of it. A provider is named by its sync id ([ProviderSync]), never by the
 * install's own instance id, and a model by its id under that provider, because the app keys
 * an entry as `{instanceId}/{modelId}` and the instance id is new on every install.
 *
 * Pure: [build] reads a config, [applyTo] writes one; [MakoLayoutSync] does the I/O.
 */
object MakoLayout {
    const val DOC = "mako_layout"
    const val VERSION = 1

    /** The relay instance, which has no sync id: its models are matched by id and never written. */
    const val CLOUD_KEY = "cloud"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        coerceInputValues = true
    }

    /** A model of a provider: [key] is the provider's sync id (or [CLOUD_KEY]). */
    data class Ref(val key: String, val model: String)

    /** The Models page's picks that live outside the config. Instance ids are this install's. */
    data class Slots(
        val handsEntryId: String? = null,
        val image: Pair<String, String>? = null,
        val video: Pair<String, String>? = null,
        val videoOff: Boolean = false,
        /** The speech pickers' choices (ProviderRepository.voiceInput/OutputOverrideEntryId): an entry id, a system id, or null. */
        val voiceIn: String? = null,
        val voiceOut: String? = null,
    )

    /** What [applyTo] decided for the picks outside the config; null fields mean "leave alone". */
    data class Outcome(
        val unresolved: Set<String>,
        val hands: String?,
        val handsSet: Boolean,
        val image: Pair<String, String>?,
        val imageSet: Boolean,
        val video: Pair<String, String>?,
        val videoOff: Boolean,
        val videoSet: Boolean,
        val voiceIn: String? = null,
        val voiceInSet: Boolean = false,
        val voiceOut: String? = null,
        val voiceOutSet: Boolean = false,
    ) {
        val complete: Boolean get() = unresolved.isEmpty()
    }

    /**
     * The documents of a `GET /v1/me/docs` reply, each with its `name`. The relay answers an
     * object keyed by name (`{"soul": {...}}`) while docs/cloud.md and the apps expected a list,
     * so the apps never read a pulled document; both shapes are read here.
     */
    fun docsOf(reply: JSONObject): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        reply.optJSONArray("docs")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.takeIf { it.optString("name", "").isNotBlank() }?.let { out.add(it) }
            return out
        }
        val obj = reply.optJSONObject("docs") ?: return out
        val names = obj.keys()
        while (names.hasNext()) {
            val name = names.next()
            val item = obj.optJSONObject(name) ?: continue
            out.add(JSONObject(item.toString()).put("name", name))
        }
        return out
    }

    // ── this install → the document ─────────────────────────────────────

    /**
     * The layout of [cfg] as the document's JSON. [keyOf] gives an instance's sync id, or null
     * for a provider that does not sync (its models and picks are left out). Deterministic for
     * the same input, so its hash says whether anything changed.
     */
    fun build(cfg: ProviderConfig, keyOf: (String) -> String?, slots: Slots): JSONObject {
        val keys = HashMap<String, String?>()
        fun key(instanceId: String): String? = keys.getOrPut(instanceId) { keyOf(instanceId) }
        val byId = cfg.modelEntries.associateBy { it.id }
        fun ref(entryId: String): Ref? {
            val e = byId[entryId] ?: return null
            val k = key(e.providerInstanceId) ?: return null
            return Ref(k, e.baseModel.id)
        }
        fun refJson(r: Ref) = JSONObject().put("p", r.key).put("m", r.model)

        val entries = JSONArray()
        for (e in cfg.modelEntries) {
            val k = key(e.providerInstanceId) ?: continue
            if (k == CLOUD_KEY) continue
            val bare = e.copy(providerInstanceId = "", uuid = "", userModifiedAt = null)
            entries.put(JSONObject().put("p", k).put("e", JSONObject(json.encodeToString(ModelEntry.serializer(), bare))))
        }
        val groups = JSONArray()
        for (g in cfg.modelGroups) {
            val members = JSONArray()
            for (id in g.memberEntryIds) {
                when {
                    id in byId -> ref(id)?.let { members.put(refJson(it)) }
                    else -> members.put(JSONObject().put("raw", id)) // the voice groups' system members
                }
            }
            val bare = g.copy(memberEntryIds = mutableListOf())
            val obj = JSONObject(json.encodeToString(ModelGroup.serializer(), bare))
            obj.remove("memberEntryIds")
            obj.put("members", members)
            groups.put(obj)
        }
        fun idOrNull(id: String?): Any = id?.takeIf { g -> cfg.modelGroups.any { it.id == g } } ?: JSONObject.NULL
        val loopEntries = JSONArray().also { arr -> cfg.agentLoopModelEntryIds.forEach { id -> ref(id)?.let { arr.put(refJson(it)) } } }
        val loopGroups = JSONArray().also { arr -> cfg.agentLoopGroupIds.filter { g -> cfg.modelGroups.any { it.id == g } }.forEach { arr.put(it) } }
        // a model of a provider by its ref; the phone's own engine by its system id, which is the same everywhere
        fun voice(id: String?): Any = when {
            id == null -> JSONObject.NULL
            id in byId -> ref(id)?.let { refJson(it) } ?: JSONObject.NULL
            else -> JSONObject().put("raw", id)
        }
        fun pick(p: Pair<String, String>?): Any {
            val (inst, model) = p ?: return JSONObject.NULL
            val k = key(inst) ?: return JSONObject.NULL
            return refJson(Ref(k, model))
        }
        return JSONObject()
            .put("v", VERSION)
            .put("entries", entries)
            .put("groups", groups)
            .put("primary", idOrNull(cfg.defaultPrimaryGroupId))
            .put("sub", idOrNull(cfg.defaultSubGroupId))
            .put("voice_in", idOrNull(cfg.voiceInputGroupId))
            .put("voice_out", idOrNull(cfg.voiceOutputGroupId))
            .put("vision", idOrNull(cfg.visionGroupId))
            .put("loop_entries", loopEntries)
            .put("loop_groups", loopGroups)
            .put("hands", slots.handsEntryId?.let { ref(it) }?.let { refJson(it) } ?: JSONObject.NULL)
            .put("image", pick(slots.image))
            .put("video", if (slots.videoOff) JSONObject.NULL else pick(slots.video))
            .put("video_off", slots.videoOff)
            .put("voice_in", voice(slots.voiceIn))
            .put("voice_out", voice(slots.voiceOut))
    }

    // ── the document → this install ─────────────────────────────────────

    /**
     * Writes [doc] into [cfg] (a working copy, saved by the caller). [instOf] gives this install's
     * instance id for a sync id (or [CLOUD_KEY]), null when the provider is not here (yet).
     *
     * Models are upserted by (provider, model id) with what the other device knows of them
     * (capabilities, overrides, hidden); models this install has and the document does not are
     * left alone. Groups, the defaults and the agent loop are replaced by the document's, so the
     * install ends up with the same layout. Members and picks whose provider is not here are
     * dropped and reported in [Outcome.unresolved], so the caller can apply again later.
     */
    fun applyTo(cfg: ProviderConfig, doc: JSONObject, instOf: (String) -> String?): Outcome {
        val unresolved = LinkedHashSet<String>()
        val insts = HashMap<String, String?>()
        // the relay's own models come and go with its menu: a missing one is not worth waiting for
        fun inst(key: String): String? = insts.getOrPut(key) { instOf(key) }.also { if (it == null && key != CLOUD_KEY) unresolved.add(key) }

        fun localId(r: Ref): String? {
            val i = inst(r.key) ?: return null
            return cfg.modelEntries.firstOrNull { it.providerInstanceId == i && it.baseModel.id == r.model }?.id
        }
        fun refOf(o: JSONObject?): Ref? {
            o ?: return null
            val k = o.optString("p", "").trim()
            val m = o.optString("m", "").trim()
            return if (k.isEmpty() || m.isEmpty()) null else Ref(k, m)
        }

        val entries = doc.optJSONArray("entries") ?: JSONArray()
        for (i in 0 until entries.length()) {
            val item = entries.optJSONObject(i) ?: continue
            val key = item.optString("p", "").trim()
            if (key.isEmpty() || key == CLOUD_KEY) continue
            val remote = runCatching { json.decodeFromString(ModelEntry.serializer(), item.optJSONObject("e")?.toString() ?: return@runCatching null) }.getOrNull() ?: continue
            if (remote.baseModel.id.isBlank()) continue
            val instanceId = inst(key) ?: continue
            val idx = cfg.modelEntries.indexOfFirst { it.providerInstanceId == instanceId && it.baseModel.id == remote.baseModel.id }
            if (idx >= 0) {
                val local = cfg.modelEntries[idx]
                cfg.modelEntries[idx] = remote.copy(providerInstanceId = instanceId, uuid = local.uuid, userModifiedAt = local.userModifiedAt)
            } else {
                cfg.modelEntries.add(remote.copy(providerInstanceId = instanceId, uuid = compositeEntryKey(instanceId, remote.baseModel.id), userModifiedAt = null))
            }
        }

        val groups = ArrayList<ModelGroup>()
        val remoteGroups = doc.optJSONArray("groups") ?: JSONArray()
        for (i in 0 until remoteGroups.length()) {
            val obj = remoteGroups.optJSONObject(i) ?: continue
            val members = obj.optJSONArray("members") ?: JSONArray()
            val plain = JSONObject(obj.toString()).apply { remove("members"); put("memberEntryIds", JSONArray()) }
            val g = runCatching { json.decodeFromString(ModelGroup.serializer(), plain.toString()) }.getOrNull() ?: continue
            if (g.id.isBlank() || groups.any { it.id == g.id }) continue
            val ids = ArrayList<String>()
            for (j in 0 until members.length()) {
                val m = members.optJSONObject(j) ?: continue
                val raw = m.optString("raw", "")
                val id = if (raw.isNotEmpty()) raw else refOf(m)?.let { localId(it) }
                if (id != null && id !in ids) ids.add(id)
            }
            groups.add(g.copy(memberEntryIds = ids.toMutableList()))
        }
        cfg.modelGroups.clear()
        cfg.modelGroups.addAll(groups)

        fun groupId(name: String): String? =
            if (doc.isNull(name)) null else doc.optString(name, "").takeIf { g -> g.isNotBlank() && groups.any { it.id == g } }
        cfg.defaultPrimaryGroupId = groupId("primary")
        cfg.defaultSubGroupId = groupId("sub")
        cfg.voiceInputGroupId = groupId("voice_in")
        cfg.voiceOutputGroupId = groupId("voice_out")
        cfg.visionGroupId = groupId("vision")

        val loopEntries = doc.optJSONArray("loop_entries") ?: JSONArray()
        cfg.agentLoopModelEntryIds.clear()
        for (i in 0 until loopEntries.length()) {
            refOf(loopEntries.optJSONObject(i))?.let { localId(it) }?.let { if (it !in cfg.agentLoopModelEntryIds) cfg.agentLoopModelEntryIds.add(it) }
        }
        val loopGroups = doc.optJSONArray("loop_groups") ?: JSONArray()
        cfg.agentLoopGroupIds.clear()
        for (i in 0 until loopGroups.length()) {
            val g = loopGroups.optString(i, "")
            if (groups.any { it.id == g } && g !in cfg.agentLoopGroupIds) cfg.agentLoopGroupIds.add(g)
        }

        val handsRef = refOf(doc.optJSONObject("hands"))
        val hands = handsRef?.let { localId(it) }
        fun pickOf(name: String): Pair<String, String>? =
            refOf(doc.optJSONObject(name))?.let { r -> inst(r.key)?.let { it to r.model } }
        val imageRef = refOf(doc.optJSONObject("image"))
        val image = pickOf("image")
        val videoOff = doc.optBoolean("video_off", false)
        val videoRef = refOf(doc.optJSONObject("video"))
        val video = if (videoOff) null else pickOf("video")
        // a speech pick: set when the document has one (an older document has none) and it resolves here
        fun voiceOf(name: String): Pair<String?, Boolean> {
            if (!doc.has(name)) return null to false
            if (doc.isNull(name)) return null to true
            val o = doc.optJSONObject(name) ?: return null to false
            o.optString("raw", "").takeIf { it.isNotEmpty() }?.let { return it to true }
            val id = refOf(o)?.let { localId(it) } ?: return null to false
            return id to true
        }
        val (voiceIn, voiceInSet) = voiceOf("voice_in")
        val (voiceOut, voiceOutSet) = voiceOf("voice_out")
        return Outcome(
            voiceIn = voiceIn,
            voiceInSet = voiceInSet,
            voiceOut = voiceOut,
            voiceOutSet = voiceOutSet,
            unresolved = unresolved,
            hands = hands,
            handsSet = handsRef == null || hands != null,
            image = image,
            imageSet = imageRef == null || image != null,
            video = video,
            videoOff = videoOff,
            videoSet = videoOff || videoRef == null || video != null,
        )
    }
}
