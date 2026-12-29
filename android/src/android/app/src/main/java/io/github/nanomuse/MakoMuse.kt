package io.github.nanomuse

/**
 * makoMuse: this fork's switches. Upstream's code stays in place so new nanoMuse versions keep
 * merging; each spot it turns off reads one of these and carries a `// makoMuse:` comment.
 *
 * makoMuse talks to no nanoMuse service. There is no default relay (the person enters the
 * address of their own one under Settings → Relay), and nothing below is fetched or sent.
 *
 * Keeping the fork: after merging a nanoMuse version, run `python3 scripts/makomuse-icons.py`
 * (upstream's icon script brings nanoMuse's icons back), keep README.md deleted (git rm it when
 * the merge brings it back), and turn off in the Actions tab any workflow the merge adds; only
 * Android and Relay tests run here. What the agent knows about the app is
 * `assets/default_mount/usr/local/share/makomuse/AGENT.md`; keep it current with each change.
 */
object MakoMuse {
    const val NAME = "makoMuse"

    /** The agent's name until the person gives it another (the app itself stays [NAME]). */
    const val AGENT_NAME = "Moo"

    /** Names the agent wore by default before it was [AGENT_NAME]; a synced or saved one of these is not a choice. */
    fun isOldDefaultAgentName(name: String?): Boolean = name?.trim() in setOf("makoMuse", "nanoMuse")

    /** Where this fork lives, for the few links that point at the project. */
    const val REPO_URL = "https://github.com/makoromako/makoMuse"

    /** Where nanoMuse Desktop (upstream's desktop app, which can use the same relay) is downloaded. */
    const val DESKTOP_DOWNLOAD_URL = "https://github.com/nano-muse/nanoMuse/releases"

    /** Announcements, star prompts and their nudge policy, the release check. Off: nothing is fetched or shown. */
    const val COMMUNITY = false

    /**
     * Turn events, the thumbs under replies, the question after a Stop, uploads of own-key
     * turns to the relay's record, and the "help improve the models" switch. Off: nothing is
     * queued or sent, and the screens that offered them are gone.
     */
    const val TELEMETRY = false

    /** The allowance, invitations, usage in money and the community notice of nanoMuse Cloud's account page. */
    const val CLOUD_EXTRAS = false

    /**
     * Your relay hosts no models (no `UPSTREAM_KEY`, docs/relay-on-android.md). Off: signing in
     * adds the relay as a provider that is switched off as a model source, with no model group,
     * so chat stays on your own providers. Settings → Models can still switch it on.
     */
    const val RELAY_MODELS = false

    /** The avatar studio's "Describe a new face" and "Pick one" sections. Off: a face comes from a clip of your own. */
    const val FACE_STUDIO = false

    /** Upstream's *Delete From Here* (this message and everything after it). Off: holding a message offers only *Delete message*. */
    const val DELETE_FROM_HERE = false

    /**
     * Upstream's one own clip for every mood and its five "Choose a clip" rows. Off: the avatar
     * page has the clip library instead (conditions, as many clips as wanted, shares), which
     * is backed up to the relay ([io.github.nanomuse.avatar.MakoClips]).
     */
    const val OWN_CLIP_SHEET = false

    /** The "Older N image(s) elided from request" popup. Off: the budget is a slider on Settings → Models. */
    const val IMAGE_BUDGET_NOTICE = false

    /**
     * The phone's own speech engines: Android's text to speech and speech recognition (online
     * and offline), their rows in the model pickers, and the agent's android-speak and
     * android-speech commands. Off: speech runs on provider models or on the models that run
     * on the phone (Moonshine, Piper voices), which the agent reaches as `moonshine` and
     * `piper`.
     */
    const val SYSTEM_SPEECH = false

    /**
     * Upstream's HTTP proxy for own providers and the ChatGPT plan ([io.github.nanomuse.net.OwnProviderProxy])
     * and its half of the Network page. Off: model requests go out directly; the page is Settings
     * → Proxy, the agent's own proxy for its web traffic.
     */
    const val PROVIDER_PROXY = false

    /** Settings → Manage providers. Off: providers are reached from the Models page. */
    const val PROVIDERS_ROW = false

    /** *Token Usage* in a chat's menu, with the line above it. Off: the menu ends at *Read replies*. */
    const val CHAT_TOKEN_USAGE = false

    /**
     * The *Defaults* card of Model groups (primary, sub, voice and vision groups). Off: the picks on
     * Settings → Models are the defaults, and the agent can call each of them with
     * `minis-model-use` without adding it there (see models/MakoAgentModels).
     */
    const val MODEL_GROUP_DEFAULTS = false

    /**
     * The soft, neumorphic look in the light theme: one grey, parts lifted or pressed in by their
     * shadows (see ui/MakoNeu). Off: upstream's white cards and black pills.
     */
    const val NEUMORPHIC = true

    /**
     * The tab bar's current tab fills its slot, as close to the pill's ends as to its top and
     * bottom. Off: upstream's 60dp disc, centred, with 14dp more at each end.
     */
    const val TIGHT_TAB_BAR = true
}
