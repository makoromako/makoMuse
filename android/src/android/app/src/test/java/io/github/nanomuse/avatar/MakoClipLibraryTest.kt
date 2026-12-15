package io.github.nanomuse.avatar

import io.github.nanomuse.avatar.MakoClipLibrary.Clip
import io.github.nanomuse.avatar.MakoClipLibrary.Condition
import io.github.nanomuse.avatar.MakoClipLibrary.Library
import io.github.nanomuse.avatar.MakoClipLibrary.Trigger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MakoClipLibraryTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    private fun lib() = Library(
        conditions = listOf(
            Condition("rest", "At rest", Trigger.REST),
            Condition("done", "Done", Trigger.DONE),
            Condition("agree", "Agree", Trigger.REPLY, "you agree", listOf("yes", "sounds good")),
            Condition("laugh", "Big laugh", Trigger.REPLY, "something is funny", listOf("haha")),
            Condition("off", "Off", Trigger.REPLY, "never", listOf("anything"), enabled = false),
        ),
        clips = listOf(
            Clip(a, "rest", 70, "a.mp4"),
            Clip(b, "rest", 30, "b.mp4"),
            Clip(c, "agree", 100, "nod.mp4"),
            Clip(MakoClipLibrary.BUILTIN_PREFIX + "happy", "done", 100, "Moo done"),
            Clip(a, "laugh", 100, "a.mp4"),
            Clip(b, "off", 100, "b.mp4"),
        ),
    )

    private val all: (Clip) -> Boolean = { true }
    private fun hasClip(l: Library): (Condition) -> Boolean = { cond -> l.clipsOf(cond.id).isNotEmpty() }

    @Test
    fun theLibraryRoundTripsThroughJsonAndDropsWhatItCannotRead() {
        val l = lib()
        assertEquals(l, MakoClipLibrary.fromJson(JSONObject(MakoClipLibrary.toJson(l).toString())))
        assertEquals(MakoClipLibrary.defaults(), MakoClipLibrary.fromJson(MakoClipLibrary.toJson(MakoClipLibrary.defaults())))

        val messy = JSONObject(
            """{"v":1,"conditions":[{"id":"x","name":"X","trigger":"reply"},{"id":"y","name":"Y","trigger":"nonsense"}],
               "clips":[{"id":"$a","condition":"x","weight":250},{"id":"not-a-hash","condition":"x"},{"id":"$b","condition":"y"}]}""",
        )
        val read = MakoClipLibrary.fromJson(messy)!!
        assertEquals(listOf("x"), read.conditions.map { it.id })
        assertEquals(listOf(a), read.clips.map { it.id })
        assertEquals(100, read.clips.single().weight)
        assertNull(MakoClipLibrary.fromJson(JSONObject("""{"v":9,"conditions":[]}""")))
    }

    @Test
    fun sharesDecideHowOftenEachClipPlays() {
        val rest = MakoClipLibrary.pool(lib(), Trigger.REST, all)
        assertEquals(a, MakoClipLibrary.pick(rest, 0.0)!!.id)
        assertEquals(a, MakoClipLibrary.pick(rest, 0.69)!!.id)
        assertEquals(b, MakoClipLibrary.pick(rest, 0.7)!!.id)
        assertEquals(b, MakoClipLibrary.pick(rest, 0.999)!!.id)
        assertEquals(listOf(70, 30), MakoClipLibrary.chances(rest))

        val skewed = listOf(Clip(a, "rest", 0, ""), Clip(b, "rest", 50, ""))
        assertEquals(b, MakoClipLibrary.pick(skewed, 0.0)!!.id)
        assertEquals(listOf(0, 100), MakoClipLibrary.chances(skewed))
        val zeros = listOf(Clip(a, "rest", 0, ""), Clip(b, "rest", 0, ""))
        assertEquals(b, MakoClipLibrary.pick(zeros, 0.9)!!.id)
        assertNull(MakoClipLibrary.pick(emptyList(), 0.5))

        assertEquals(listOf(34, 33, 33), MakoClipLibrary.evenShares(3))
        assertEquals(100, MakoClipLibrary.evenShares(7).sum())
    }

    @Test
    fun aMissingFileOrAnOffConditionDoesNotPlay() {
        val l = lib()
        assertEquals(listOf(b), MakoClipLibrary.pool(l, Trigger.REST) { it.id != a }.map { it.id })
        assertTrue(MakoClipLibrary.pool(l, Trigger.DONE) { !it.isBuiltin }.isEmpty())
        // one condition's clips only: the first reply condition that can play ("off" is switched off)
        assertEquals(listOf(c), MakoClipLibrary.pool(l, Trigger.REPLY, all).map { it.id })
    }

    @Test
    fun eachConditionSplitsItsOwnHundred() {
        // two conditions on the same moment never mix their shares: the first from the top plays
        val two = lib().let { l ->
            l.copy(
                conditions = l.conditions + Condition("rest2", "Also at rest", Trigger.REST),
                clips = l.clips + Clip(c, "rest2", 100, "c.mp4"),
            )
        }
        assertEquals(listOf(a, b), MakoClipLibrary.pool(two, Trigger.REST, all).map { it.id })
        assertEquals(listOf(c), MakoClipLibrary.pool(two, Trigger.REST) { it.conditionId == "rest2" }.map { it.id })

        assertEquals(listOf(30, 70), MakoClipLibrary.setShare(listOf(50, 50), 0, 30))
        assertEquals(listOf(20, 53, 27), MakoClipLibrary.setShare(listOf(25, 50, 25), 0, 20))
        val ten = MakoClipLibrary.setShare(List(10) { 10 }, 0, 20)
        assertEquals(20, ten[0])
        assertEquals(100, ten.sum())
        assertTrue(ten.drop(1).all { it == 8 || it == 9 })
        assertEquals(listOf(0, 50, 50), MakoClipLibrary.setShare(listOf(100, 0, 0), 0, 0))
        assertEquals(listOf(100), MakoClipLibrary.setShare(listOf(100), 0, 30))
        assertEquals(listOf(30, 70), MakoClipLibrary.rescale(listOf(15, 35)))
        assertEquals(listOf(50, 50), MakoClipLibrary.rescale(listOf(0, 0)))
    }

    @Test
    fun replyConditionsMatchByTheAgentsTagOrByWordsFromTheTop() {
        val l = lib()
        val has = hasClip(l)
        assertEquals("agree", MakoClipLibrary.replyMatch(l, "Yes, that works.", null, has)?.id)
        assertEquals("agree", MakoClipLibrary.replyMatch(l, "That sounds good to me", null, has)?.id)
        assertNull(MakoClipLibrary.replyMatch(l, "yesterday was fine", null, has))
        assertEquals("laugh", MakoClipLibrary.replyMatch(l, "Here it is.", "big-laugh", has)?.id)
        assertEquals("laugh", MakoClipLibrary.replyMatch(l, "Here it is.", "Big Laugh", has)?.id)
        // the first from the top wins when both match
        assertEquals("agree", MakoClipLibrary.replyMatch(l, "haha, yes", "big-laugh", has)?.id)
        // switched off, or without a clip, never matches
        assertNull(MakoClipLibrary.replyMatch(l, "anything at all", null, has))
        val noNod = l.copy(clips = l.clips.filter { it.conditionId != "agree" })
        assertNull(MakoClipLibrary.replyMatch(noNod, "yes", null, hasClip(noNod)))
    }

    @Test
    fun theAgentIsToldOnlyAboutConditionsThatCanPlay() {
        val l = lib()
        val p = MakoClipLibrary.promptParagraph(l, hasClip(l))!!
        assertTrue(p, p.contains("<mood:agree>: you agree"))
        assertTrue(p, p.contains("<mood:big-laugh>: something is funny"))
        assertFalse(p, p.contains("never"))
        val bare = l.copy(clips = l.clips.filter { it.conditionId == "rest" })
        assertNull(MakoClipLibrary.promptParagraph(bare, hasClip(bare)))
    }

    @Test
    fun theTagComesOutOfTheReplyWhateverTheChunks() {
        val reply = "Sure, I can do that.\n\n<mood:agree>"
        for (size in 1..reply.length) {
            val f = MakoReplyTag()
            val shown = reply.chunked(size).joinToString("") { f.feed(it) }
            assertEquals("size $size", "Sure, I can do that.\n\n", shown)
            assertEquals("agree", f.tag)
            assertEquals(shown, f.text)
        }
        val f = MakoReplyTag()
        // what could still be the tag is held back until it is clearly not
        assertEquals("a < b and <b>bold</b> <", f.feed("a < b and <b>bold</b> <<mo"))
        assertEquals("", f.feed("od"))
        assertEquals("<moodx", f.feed("x"))
        assertNull(f.tag)
        val g = MakoReplyTag()
        assertEquals("x <mood:\nnot a tag", g.feed("x <mood:\nnot a tag"))
        assertNull(g.tag)
    }
}
