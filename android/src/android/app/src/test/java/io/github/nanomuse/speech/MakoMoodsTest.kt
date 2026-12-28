package io.github.nanomuse.speech

import com.openminis.app.data.repository.ChatRepository
import io.github.nanomuse.chat.MakoReply
import org.junit.Assert.assertEquals
import org.junit.Test

class MakoMoodsTest {

    private fun seg(mood: String?, text: String) = MakoMoods.Segment(mood, text)

    @Test
    fun cutsTextAtItsTags() {
        assertEquals(
            listOf(seg(null, "Sure."), seg("sarcastic", "That will totally work."), seg("calm", "Try the other way.")),
            MakoMoods.segments("Sure. [mood: sarcastic] That will totally work. [Mood:Calm] Try the other way."),
        )
        assertEquals(listOf(seg("joking", "Ha.")), MakoMoods.segments("[mood: joking] Ha."))
        assertEquals(listOf(seg("serious", "Still serious.")), MakoMoods.segments("Still serious.", start = "serious"))
        assertEquals(emptyList<MakoMoods.Segment>(), MakoMoods.segments("[mood: soft]"))
    }

    @Test
    fun moodCarriesToTheNextPiece() {
        assertEquals("joking", MakoMoods.after("[mood: joking] Ha.", null))
        assertEquals("joking", MakoMoods.after("No tag here.", "joking"))
        assertEquals("angry", MakoMoods.after("[mood: calm] a [mood: ANGRY] b", "soft"))
        assertEquals(null, MakoMoods.after("Plain.", null))
    }

    @Test
    fun otherVoicesNeverSeeTags() {
        assertEquals("Sure. That will totally work.", MakoMoods.strip("Sure. [mood: sarcastic] That will totally work."))
        assertEquals("Ha.", MakoMoods.strip("[mood: joking]   Ha."))
        assertEquals("A [link](https://x.y) and [1] stay.", MakoMoods.strip("A [link](https://x.y) and [1] stay."))
        assertEquals("", MakoMoods.strip("[mood: calm]"))
    }

    @Test
    fun chatHidesTagsAndKeepsLayout() {
        assertEquals("Line one\n    code stays indented\nHa.", MakoMoods.hide("Line one\n    code stays indented\n[mood: joking] Ha."))
        assertEquals("Okay. ", MakoMoods.hide("Okay. [mood: jok", streaming = true))
        assertEquals("Okay. ", MakoMoods.hide("Okay. [m", streaming = true))
        assertEquals("Okay. [m", MakoMoods.hide("Okay. [m", streaming = false))
        assertEquals("See [the docs", MakoMoods.hide("See [the docs", streaming = true))
    }

    @Test
    fun tagsInCodeOrBoldMarksLookLikeTheRest() {
        // shown: every tag plain, so none takes the code or link colour
        assertEquals(
            "[mood: joking] Ha. [mood: calm] Fine. [mood: soft] Ok.",
            MakoMoods.plain("`[mood: joking]` Ha. **[mood: calm]** Fine. [mood: soft] Ok."),
        )
        assertEquals("Use `ls` here.", MakoMoods.plain("Use `ls` here."))
        // hidden: the marks go with the tag
        assertEquals("Ha. Fine.", MakoMoods.hide("`[mood: joking]` Ha. *[mood: calm]* Fine."))
        assertEquals("Okay. ", MakoMoods.hide("Okay. `[mood: jo", streaming = true))
        // read: the marks never reach the voice
        assertEquals(listOf(seg("joking", "Ha.")), MakoMoods.segments("`[mood: joking]` Ha."))
        assertEquals("Ha.", MakoMoods.strip("**[mood: joking]** Ha."))
    }

    @Test
    fun conversationListNeverShowsTags() {
        fun preview(text: String) = ChatRepository.extractTextPreview(
            org.json.JSONArray().put(org.json.JSONObject().put("type", "text").put("value", text)).toString(),
        )
        assertEquals("Sure, that works. Fine.", preview("[mood: joking] Sure, that works. [mood: calm] Fine."))
        assertEquals("Okay, so", preview("Okay, so [mood: sarc"))
    }

    @Test
    fun replyQuotesDropTheAgentsTags() {
        MakoReply.start("[mood: calm] Here is the plan.", fromAgent = true)
        assertEquals("Here is the plan.", MakoReply.quote.value?.text)
        MakoReply.start("I typed [mood: calm] on purpose", fromAgent = false)
        assertEquals("I typed [mood: calm] on purpose", MakoReply.quote.value?.text)
        MakoReply.cancel()
    }

    @Test
    fun aGsvVoiceIsMadeSentenceBySentenceInItsMoods() {
        assertEquals(
            listOf("Sure." to null, "That will totally work?" to "sarcastic", "Try 3.5 instead." to "joking"),
            MakoSpeakAhead.pieces("Sure. [mood: sarcastic] That will totally work? [mood: joking] Try 3.5 instead.", null),
        )
        assertEquals(listOf("Still calm here." to "calm"), MakoSpeakAhead.pieces("Still calm here.", "calm"))
        assertEquals(emptyList<Pair<String, String?>>(), MakoSpeakAhead.pieces("[mood: joking] ...", null))
    }

    @Test
    fun aQuestionOrAClauseWaitsForTheRestOfItsPiece() {
        assertEquals(false, MakoSpeakAhead.ends("Wait, you paid forty bucks for that?"))
        assertEquals(false, MakoSpeakAhead.ends("When the reply runs long and has commas,"))
        assertEquals(false, MakoSpeakAhead.ends("Really! [mood: joking]"))
        assertEquals(true, MakoSpeakAhead.ends("Fine."))
        assertEquals(true, MakoSpeakAhead.ends("Install the APK"))
    }
}
