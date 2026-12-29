package io.github.nanomuse.models

import android.content.Context
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.repository.ProviderRepository
import io.github.nanomuse.hands.Hands
import io.github.nanomuse.models.ModelSlots.Slot

/**
 * makoMuse: the models the agent can call with `minis-model-use`. First the four picks of
 * Settings → Models (chat, the screen, pictures, clips), so the agent can use them without the
 * person adding anything; then whatever Settings → Models → Models the agent can call adds
 * (upstream's agent-loop list). Each model once, by provider and model id.
 */
object MakoAgentModels {
    /** A pick of Settings → Models as an entry the command can run. */
    data class Pick(val slot: Slot, val entry: ModelEntry)

    fun picks(context: Context, repo: ProviderRepository): List<Pick> {
        val cfg = repo.config.value
        val enabled = cfg.instances.filter { it.isEnabled }.map { it.id }.toSet()
        val out = ArrayList<Pick>()
        for (slot in Slot.values()) {
            val entry = runCatching {
                when (slot) {
                    Slot.CHAT -> ModelSlots.chatEntry(context)
                    Slot.HANDS -> Hands.screenModel(context)?.entry
                    else -> ModelSlots.current(context, slot)?.let { v ->
                        cfg.modelEntries.firstOrNull { it.providerInstanceId == v.instance.id && it.model.id == v.modelId && !it.isHidden }
                            ?: cfg.modelEntries.firstOrNull { it.providerInstanceId == v.instance.id && it.model.id == v.modelId }
                            ?: picked(slot, v.instance.id, v.instance.providerType.name.lowercase(), v.modelId)
                    }
                }
            }.getOrNull() ?: continue
            if (entry.providerInstanceId in enabled) out += Pick(slot, entry)
        }
        return out
    }

    /** Every model the agent can call: [picks] first, then the agent-loop list, each once. */
    fun entries(context: Context, repo: ProviderRepository): List<ModelEntry> {
        val seen = HashSet<String>()
        val out = ArrayList<ModelEntry>()
        for (entry in picks(context, repo).map { it.entry } + repo.resolvedAgentLoopEntries()) {
            if (seen.add(key(entry))) out += entry
        }
        return out
    }

    /** What each pick is for (`chat`, `hands`, `image`, `video`), by [key]. */
    fun usedFor(context: Context, repo: ProviderRepository): Map<String, String> =
        picks(context, repo).groupBy({ key(it.entry) }, { it.slot.defaultsKey }).mapValues { it.value.joinToString(",") }

    fun key(entry: ModelEntry): String = entry.providerInstanceId + "/" + entry.model.id

    /**
     * A picture or clip model the provider's list holds no entry for (the pickers read the
     * provider's media list): an entry made for the command, with the output it was picked for.
     */
    private fun picked(slot: Slot, instanceId: String, provider: String, modelId: String) = ModelEntry(
        providerInstanceId = instanceId,
        baseModel = LLMModel(
            id = modelId,
            displayName = modelId,
            provider = provider,
            inputModalities = listOf("text"),
            outputModalities = listOf(if (slot == Slot.VIDEO) "video" else "image"),
        ),
        uuid = "mk-slot-" + slot.defaultsKey,
    )
}
