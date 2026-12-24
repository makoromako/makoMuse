package io.github.nanomuse.speech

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
}
