package io.github.nanomuse.sync

import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ModelGroup
import com.openminis.app.data.model.ModelOverrides
import com.openminis.app.data.model.ProviderConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MakoLayoutTest {
    private fun entry(inst: String, id: String, out: List<String>? = null, hidden: Boolean = false, name: String? = null) =
        ModelEntry(
            providerInstanceId = inst,
            baseModel = LLMModel(id = id, displayName = id, provider = "openRouter", outputModalities = out),
            overrides = ModelOverrides(displayName = name),
            isHidden = hidden,
            uuid = "$inst/$id",
        )

    private fun source(): ProviderConfig {
        val cfg = ProviderConfig()
        cfg.modelEntries += entry("A", "x/chat", listOf("text"), name = "My chat")
        cfg.modelEntries += entry("A", "x/img", listOf("image"))
        cfg.modelEntries += entry("A", "x/old", listOf("text"), hidden = true)
        cfg.modelEntries += entry("L", "local-model", listOf("text")) // a provider that does not sync
        cfg.modelGroups += ModelGroup(id = "g1", name = "OpenRouter", memberEntryIds = mutableListOf("A/x/chat", "L/local-model", "sys/asr-online"))
        cfg.modelGroups += ModelGroup(id = "g2", name = "Pictures", memberEntryIds = mutableListOf("A/x/img"))
        cfg.defaultPrimaryGroupId = "g1"
        cfg.visionGroupId = "g1"
        cfg.agentLoopModelEntryIds += "A/x/chat"
        cfg.agentLoopGroupIds += "g2"
        return cfg
    }

    private val sourceKeys = mapOf("A" to "openrouter:abc")
    private val slots = MakoLayout.Slots(
        handsEntryId = "A/x/chat",
        image = "A" to "x/img-gen",
        videoOff = true,
        voiceIn = "A/x/chat",
        voiceOut = "<sentinel>/system-tts",
    )

    private fun doc(): JSONObject = JSONObject(MakoLayout.build(source(), { sourceKeys[it] }, slots).toString())

    @Test
    fun aFreshInstallGetsTheLayoutBack() {
        // what provider sync leaves after a reinstall: the provider, under a new id, with bare models
        val target = ProviderConfig()
        target.modelEntries += entry("B", "x/chat")
        target.modelGroups += ModelGroup(id = "cloud-group", name = "nanoMuse Cloud")
        target.defaultPrimaryGroupId = "cloud-group"

        val outcome = MakoLayout.applyTo(target, doc()) { if (it == "openrouter:abc") "B" else null }

        assertTrue(outcome.complete)
        val chat = target.modelEntries.single { it.baseModel.id == "x/chat" }
        assertEquals("B/x/chat", chat.id)
        assertEquals(listOf("text"), chat.baseModel.outputModalities)
        assertEquals("My chat", chat.overrides.displayName)
        val image = target.modelEntries.single { it.baseModel.id == "x/img" }
        assertEquals("B", image.providerInstanceId)
        assertEquals("B/x/img", image.id)
        assertEquals(listOf("image"), image.baseModel.outputModalities)
        assertTrue(target.modelEntries.single { it.baseModel.id == "x/old" }.isHidden)
        assertFalse(target.modelEntries.any { it.baseModel.id == "local-model" })

        assertEquals(listOf("g1", "g2"), target.modelGroups.map { it.id })
        assertEquals(listOf("B/x/chat", "sys/asr-online"), target.modelGroups[0].memberEntryIds)
        assertEquals("OpenRouter", target.modelGroups[0].name)
        assertEquals("g1", target.defaultPrimaryGroupId)
        assertEquals("g1", target.visionGroupId)
        assertNull(target.defaultSubGroupId)
        assertEquals(listOf("B/x/chat"), target.agentLoopModelEntryIds)
        assertEquals(listOf("g2"), target.agentLoopGroupIds)

        assertTrue(outcome.handsSet)
        assertEquals("B/x/chat", outcome.hands)
        assertEquals("B" to "x/img-gen", outcome.image)
        assertTrue(outcome.videoOff)
        assertTrue(outcome.videoSet)
        // the speech picks: a provider's model under its new id, the phone's own engine as it is
        assertTrue(outcome.voiceInSet)
        assertEquals("B/x/chat", outcome.voiceIn)
        assertTrue(outcome.voiceOutSet)
        assertEquals("<sentinel>/system-tts", outcome.voiceOut)
    }

    @Test
    fun aProviderNotHereYetIsReportedAndItsPicksAreLeftAlone() {
        val target = ProviderConfig()
        val outcome = MakoLayout.applyTo(target, doc()) { null }

        assertFalse(outcome.complete)
        assertEquals(setOf("openrouter:abc"), outcome.unresolved)
        assertEquals(listOf("sys/asr-online"), target.modelGroups.single { it.id == "g1" }.memberEntryIds)
        assertTrue(target.modelEntries.isEmpty())
        assertFalse(outcome.handsSet)
        assertFalse(outcome.imageSet)
        assertFalse(outcome.voiceInSet)
        assertTrue(outcome.voiceOutSet)
    }

    @Test
    fun theDocumentNamesProvidersBySyncIdOnly() {
        val text = MakoLayout.build(source(), { sourceKeys[it] }, slots).toString()
        assertFalse(text.contains("\"A/x/chat\""))
        assertFalse(text.contains("local-model"))
        assertTrue(text.contains("openrouter:abc"))
        // the same config gives the same text, so its hash says when something changed
        assertEquals(text, MakoLayout.build(source(), { sourceKeys[it] }, slots).toString())
    }

    @Test
    fun applyingTwiceChangesNothingMore() {
        val target = ProviderConfig()
        target.modelEntries += entry("B", "x/chat")
        val keys = mapOf("B" to "openrouter:abc")
        MakoLayout.applyTo(target, doc()) { if (it == "openrouter:abc") "B" else null }
        val once = MakoLayout.build(target, { keys[it] }, MakoLayout.Slots()).toString()
        MakoLayout.applyTo(target, doc()) { if (it == "openrouter:abc") "B" else null }
        val twice = MakoLayout.build(target, { keys[it] }, MakoLayout.Slots()).toString()
        assertEquals(once, twice)
        assertEquals(3, target.modelEntries.size)
    }

    @Test
    fun docsAreReadAsTheRelayAnswersAndAsTheDocsDescribe() {
        val asObject = JSONObject("""{"rev":3,"docs":{"soul":{"rev":1,"content":"hi","sha256":"s"},"mako_layout":{"rev":3,"sha256":"t"}}}""")
        val names = MakoLayout.docsOf(asObject).map { it.optString("name") }.sorted()
        assertEquals(listOf("mako_layout", "soul"), names)
        assertEquals("hi", MakoLayout.docsOf(asObject).single { it.optString("name") == "soul" }.optString("content"))

        val asList = JSONObject("""{"rev":3,"docs":[{"name":"user","rev":2,"content":"me"}]}""")
        assertEquals(listOf("user"), MakoLayout.docsOf(asList).map { it.optString("name") })
        assertTrue(MakoLayout.docsOf(JSONObject("""{"rev":0,"docs":{}}""")).isEmpty())
    }
}
