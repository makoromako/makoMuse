package io.github.nanomuse.sync

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MakoVoicesSyncTest {
    private val sha1 = "a".repeat(64)
    private val sha2 = "b".repeat(64)

    @Test
    fun `the voices document round trips, sorted by name`() {
        val state = MakoVoicesSync.State(
            listOf(MakoVoicesSync.Voice("my-voice", sha2), MakoVoicesSync.Voice("dad", sha1)),
            pick = "bria",
        )
        val back = MakoVoicesSync.fromJson(JSONObject(MakoVoicesSync.toJson(state).toString()))!!
        assertEquals(listOf("dad", "my-voice"), back.voices.map { it.key })
        assertEquals(listOf(sha1, sha2), back.voices.map { it.sha256 })
        assertEquals("bria", back.pick)
    }

    @Test
    fun `unsafe names, bad hashes and bundled names are dropped`() {
        val doc = JSONObject(
            """{"v":1,"voices":[
              {"key":"../evil","sha256":"$sha1"},
              {"key":"ok","sha256":"not-a-hash"},
              {"key":"bria","sha256":"$sha1"},
              {"key":"fine","sha256":"${sha2.uppercase()}"},
              {"key":"fine","sha256":"$sha1"}
            ]}""",
        )
        val state = MakoVoicesSync.fromJson(doc)!!
        assertEquals(listOf(MakoVoicesSync.Voice("fine", sha2)), state.voices)
        assertNull(state.pick)
    }

    @Test
    fun `another version of the document is left alone`() {
        assertNull(MakoVoicesSync.fromJson(JSONObject("""{"v":2,"voices":[]}""")))
        assertNull(MakoVoicesSync.fromJson(JSONObject("""{"v":1}""")))
    }
}
