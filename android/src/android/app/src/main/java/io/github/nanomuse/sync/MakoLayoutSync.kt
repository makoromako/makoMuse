package io.github.nanomuse.sync

import android.content.Context
import android.content.SharedPreferences
import com.openminis.app.MinisApp
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.logging.AppLogger
import io.github.nanomuse.avatar.ImageGen
import io.github.nanomuse.cloud.NanoMuseCloud
import io.github.nanomuse.hands.Hands
import io.github.nanomuse.hub.Hub
import io.github.nanomuse.media.MediaModels
import io.github.nanomuse.models.MainChatFollow
import io.github.nanomuse.models.ModelSlots
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * makoMuse: keeps the model layout ([MakoLayout]) on the relay as the `mako_layout` document,
 * so a reinstall gets back its groups, defaults, Models page picks and model details along with
 * the providers.
 *
 * - An install that has not taken the relay's layout yet never pushes: it waits for provider
 *   sync to finish a pull ([afterProviders]), then takes the relay's layout whatever it has made
 *   by itself in the meantime, or, when the relay has none, starts pushing its own.
 * - After that, a change here is pushed a few seconds later, and a change from another device
 *   (a hub `docs` frame, or the next start) is taken when this install has not changed its
 *   layout since; when both changed, this install's wins.
 * - A relay older than this document answers 400 to the push; the sync stops until the next
 *   start and says so in the log. Updating the relay is the fix.
 */
object MakoLayoutSync {
    private const val TAG = "MakoLayoutSync"
    private const val PREFS = "mako_layout_sync"
    private const val KEY_ADOPTED = "adopted"
    private const val KEY_LOCAL = "local_hash"
    private const val KEY_REMOTE = "remote_sha"
    private const val KEY_REV = "rev"
    private const val PUSH_DELAY_MS = 3_000L

    /** The `nanomuse` preferences that hold the Models page's picks for the screen, pictures and clips. */
    private const val SLOT_PREFS = "nanomuse"
    private val SLOT_KEYS = setOf("hands.model_entry", "avatar.provider_id", "avatar.model", "media.video.provider_id", "media.video.model")

    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "mako-layout-sync").apply { isDaemon = true }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile private var app: Context? = null
    @Volatile private var unsupported = false
    @Volatile private var applying = false
    @Volatile private var pending: ScheduledFuture<*>? = null

    // held here: SharedPreferences keeps its listeners weakly
    private var slotListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun repo(context: Context): ProviderRepository? =
        (context.applicationContext as? MinisApp)?.providerRepositoryOrNull

    fun init(context: Context) {
        val ctx = context.applicationContext
        app = ctx
        val repo = repo(ctx) ?: return
        scope.launch { repo.config.collect { changed() } }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key in SLOT_KEYS) changed() }
        slotListener = listener
        ctx.getSharedPreferences(SLOT_PREFS, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(listener)
    }

    /** Signed out, or another account: this install takes the next account's layout afresh. */
    fun forget(context: Context) {
        pending?.cancel(false)
        pending = null
        unsupported = false
        prefs(context).edit().clear().apply()
    }

    /** Provider sync finished a pull: the providers the layout names are here now, as far as they will be. */
    fun afterProviders(context: Context) {
        val ctx = context.applicationContext
        app = ctx
        worker.execute { guarded(ctx) { pullBlocking(ctx, afterProviders = true) } }
    }

    /** A hub `docs` frame: another device saved documents. */
    fun onDocsFrame(context: Context, frame: JSONObject) {
        val ctx = context.applicationContext
        val device = frame.optString("device", "")
        if (device.isNotBlank() && device == Hub.deviceId(ctx)) return
        val names = frame.optJSONArray("names")
        if (names != null && (0 until names.length()).none { names.optString(it) == MakoLayout.DOC }) return
        worker.execute { guarded(ctx) { pullBlocking(ctx, afterProviders = false) } }
    }

    /** Something in the layout may have changed here: push it in a moment. */
    fun changed() {
        if (applying || unsupported) return
        val ctx = app ?: return
        pending?.cancel(false)
        pending = worker.schedule({ pending = null; guarded(ctx) { pushBlocking(ctx) } }, PUSH_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private inline fun guarded(ctx: Context, block: () -> Unit) {
        if (unsupported || !NanoMuseCloud.isSignedIn(ctx)) return
        try {
            block()
        } catch (e: Exception) {
            AppLogger.warning(TAG, "layout sync failed: ${e.message}")
        }
    }

    // ── the layout here ─────────────────────────────────────────────────

    private fun keyOf(ctx: Context, instanceId: String): String? =
        if (instanceId == NanoMuseCloud.instance(ctx)?.id) MakoLayout.CLOUD_KEY else ProviderSync.mkSyncIdOf(ctx, instanceId)

    private fun instOf(ctx: Context, key: String): String? =
        if (key == MakoLayout.CLOUD_KEY) NanoMuseCloud.instance(ctx)?.id else ProviderSync.mkInstanceOf(ctx, key)

    private fun localText(ctx: Context): String? {
        val repo = repo(ctx) ?: return null
        runBlocking { repo.awaitConfigLoaded() }
        val video = MediaModels.mkSavedVideo(ctx)
        val slots = MakoLayout.Slots(
            handsEntryId = Hands.modelEntryId(ctx),
            image = ImageGen.mkSaved(ctx),
            video = video?.let { (inst, model) -> inst?.let { it to model } },
            videoOff = video != null && video.first == null,
            voiceIn = repo.voiceInputOverrideEntryId,
            voiceOut = repo.voiceOutputOverrideEntryId,
        )
        return MakoLayout.build(repo.config.value, { keyOf(ctx, it) }, slots).toString()
    }

    // ── push ────────────────────────────────────────────────────────────

    private fun pushBlocking(ctx: Context) {
        val p = prefs(ctx)
        if (!p.getBoolean(KEY_ADOPTED, false)) return // the relay's layout comes first ([afterProviders])
        val text = localText(ctx) ?: return
        val hash = DocsSync.sha256Hex(text)
        if (hash == p.getString(KEY_LOCAL, "")) return
        val body = JSONObject().put("content", text).put("device", Hub.deviceId(ctx).take(80))
        val saved = try {
            NanoMuseCloud.putDoc(ctx, MakoLayout.DOC, body)
        } catch (e: NanoMuseCloud.CloudException) {
            if (e.status == 400 && e.code != "no_secrets_in_docs") {
                unsupported = true
                AppLogger.info(TAG, "the relay does not keep ${MakoLayout.DOC} yet (${e.code}); update the relay to sync the model layout")
                return
            }
            throw e
        }
        p.edit()
            .putString(KEY_LOCAL, hash)
            .putString(KEY_REMOTE, saved.optString("sha256", "").ifBlank { hash })
            .putInt(KEY_REV, saved.optInt("rev", 0))
            .apply()
    }

    // ── pull ────────────────────────────────────────────────────────────

    private fun pullBlocking(ctx: Context, afterProviders: Boolean) {
        val p = prefs(ctx)
        val adopted = p.getBoolean(KEY_ADOPTED, false)
        if (!adopted && !afterProviders) return
        // the hashes first, so a start with nothing new does not download every document
        val meta = MakoLayout.docsOf(NanoMuseCloud.docs(ctx, sinceRev = 0, meta = true))
            .firstOrNull { it.optString("name") == MakoLayout.DOC }
        if (meta == null) {
            if (!adopted) p.edit().putBoolean(KEY_ADOPTED, true).apply()
            pushBlocking(ctx)
            return
        }
        val remoteSha = meta.optString("sha256", "")
        if (adopted && remoteSha.isNotEmpty() && remoteSha == p.getString(KEY_REMOTE, "")) {
            pushBlocking(ctx)
            return
        }
        val item = MakoLayout.docsOf(NanoMuseCloud.docs(ctx, sinceRev = 0, meta = false))
            .firstOrNull { it.optString("name") == MakoLayout.DOC && it.has("content") } ?: return
        val content = item.optString("content", "")
        val sha = item.optString("sha256", "").ifBlank { DocsSync.sha256Hex(content) }
        val localNow = localText(ctx)?.let { DocsSync.sha256Hex(it) }
        if (adopted && localNow != null && localNow != p.getString(KEY_LOCAL, "")) {
            pushBlocking(ctx) // both changed: this install's layout wins
            return
        }
        val doc = runCatching { JSONObject(content) }.getOrNull()
        if (doc == null || doc.optInt("v", 0) > MakoLayout.VERSION) {
            AppLogger.warning(TAG, "the relay's ${MakoLayout.DOC} is not one this version reads; leaving it")
            return
        }
        val outcome = apply(ctx, doc) ?: return
        val after = localText(ctx)?.let { DocsSync.sha256Hex(it) } ?: ""
        p.edit()
            .putBoolean(KEY_ADOPTED, true)
            .putString(KEY_LOCAL, after)
            .putString(KEY_REMOTE, sha)
            .putInt(KEY_REV, item.optInt("rev", 0))
            .apply()
        AppLogger.info(
            TAG,
            "took the relay's model layout" + if (outcome.complete) "" else "; providers not on this device: ${outcome.unresolved.size}",
        )
    }

    private fun apply(ctx: Context, doc: JSONObject): MakoLayout.Outcome? {
        val repo = repo(ctx) ?: return null
        runBlocking { repo.awaitConfigLoaded() }
        applying = true
        try {
            var outcome: MakoLayout.Outcome? = null
            repo.mkEdit { cfg -> outcome = MakoLayout.applyTo(cfg, doc) { instOf(ctx, it) } }
            val o = outcome ?: return null
            if (o.handsSet) Hands.setModelEntryId(ctx, o.hands)
            if (o.imageSet) {
                val image = o.image
                if (image != null) ImageGen.save(ctx, image.first, image.second) else ImageGen.clear(ctx)
            }
            if (o.videoSet) {
                val video = o.video
                when {
                    o.videoOff -> MediaModels.saveVideo(ctx, null, "")
                    video != null -> MediaModels.saveVideo(ctx, video.first, video.second)
                    else -> MediaModels.clearVideo(ctx)
                }
            }
            if (o.voiceInSet) repo.voiceInputOverrideEntryId = o.voiceIn
            if (o.voiceOutSet) repo.voiceOutputOverrideEntryId = o.voiceOut
            // the main chat follows the default group, as a pick on the Models page would make it
            val cfg = repo.config.value
            val primary = cfg.defaultPrimaryGroupId
            val entry = ModelSlots.chatEntry(ctx)
            if (primary != null && entry != null) ModelSlots.mainChatFollows(ctx, MainChatFollow.Pick(primary, entry.id))
            return o
        } finally {
            applying = false
        }
    }
}
