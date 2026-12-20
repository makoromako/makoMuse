package io.github.nanomuse.sync

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MakoVoicesSyncTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    @Test
    fun `the voices document round trips, sorted by name`() {
        val voices = listOf(
            MakoVoicesSync.Voice("johnny-silverhand", "Johnny Silverhand", a, b),
            MakoVoicesSync.Voice("alan", "Alan", b, a),
        )
        val back = MakoVoicesSync.fromJson(JSONObject(MakoVoicesSync.toJson(voices).toString()))!!
        assertEquals(listOf("alan", "johnny-silverhand"), back.map { it.key })
        assertEquals("Johnny Silverhand", back[1].title)
        assertEquals(a, back[1].model)
        assertEquals(b, back[1].config)
    }

    @Test
    fun `unsafe names and bad hashes are dropped, a missing title comes from the name`() {
        val doc = JSONObject(
            """{"v":2,"voices":[
              {"key":"../evil","model":"$a","config":"$b"},
              {"key":"ok","model":"not-a-hash","config":"$b"},
              {"key":"fine","model":"${a.uppercase()}","config":"$b"},
              {"key":"fine","model":"$b","config":"$b"}
            ]}""",
        )
        assertEquals(listOf(MakoVoicesSync.Voice("fine", "Fine", a, b)), MakoVoicesSync.fromJson(doc))
    }

    @Test
    fun `Pocket's old document and other versions are not read`() {
        assertNull(MakoVoicesSync.fromJson(JSONObject("""{"v":1,"voices":[{"key":"x","sha256":"$a"}],"pick":"bria"}""")))
        assertNull(MakoVoicesSync.fromJson(JSONObject("""{"v":2}""")))
    }
}
