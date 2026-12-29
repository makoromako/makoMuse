package io.github.nanomuse.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class MakoSpokenTest {
    @Test
    fun stageDirectionsAreNotRead() {
        assertEquals("Listen, choom.", MakoSpoken.withoutActions("*lights cig* Listen, choom."))
        assertEquals("Sure. Let's go.", MakoSpoken.withoutActions("Sure. *exhales* Let's go."))
        assertEquals("Yeah, that works.", MakoSpoken.withoutActions("Yeah, *takes a drag* that works."))
        assertEquals("Fine.", MakoSpoken.withoutActions("Fine. *grins*"))
        assertEquals("[mood: joking] Ha.", MakoSpoken.withoutActions("[mood: joking] *smirks* Ha."))
        assertEquals("Line one.\nLine two.", MakoSpoken.withoutActions("Line one.\n*shrugs*\nLine two."))
        assertEquals("", MakoSpoken.withoutActions("*sighs*"))
    }

    @Test
    fun emphasisBoldAndSumsStay() {
        assertEquals("I *really* mean it.", MakoSpoken.withoutActions("I *really* mean it."))
        assertEquals("Some **bold** words.", MakoSpoken.withoutActions("Some **bold** words."))
        assertEquals("5 * 3 * 2 = 30", MakoSpoken.withoutActions("5 * 3 * 2 = 30"))
    }

    @Test
    fun tagsWithLongerNamesAreTagsToo() {
        assertEquals("Ha.", MakoMoods.strip("[mood: very angry] Ha."))
        assertEquals(listOf(MakoMoods.Segment("very angry", "Ha.")), MakoMoods.segments("[mood: very angry] Ha."))
        assertEquals("Ha.", MakoMoods.strip("[Mood: Sarcastic-Calm] Ha."))
        assertEquals("Ha.", MakoMoods.hide("`[mood: deadpan_dry]` Ha."))
    }
}
