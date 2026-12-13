package io.github.nanomuse.chat

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** makoMuse: replying to a picture, a video or a message that is only an attachment. */
class MakoReplyMediaTest {

    @After fun clear() = MakoReply.cancel()

    @Test
    fun kinds_from_names() {
        assertEquals("Video", MakoReply.kindOf("clip.MP4"))
        assertEquals("Image", MakoReply.kindOf("https://x.test/a/b.webp?sig=1"))
        assertEquals("File", MakoReply.kindOf("notes.pdf"))
    }

    @Test
    fun a_picture_only_message_quotes_its_name() {
        assertEquals("Image: cat.jpg", MakoReply.userQuote("", listOf("cat.jpg"), emptyList()))
        assertEquals(
            "look at this\nImage: cat.jpg\nVideo: run.mov",
            MakoReply.userQuote("look at this", listOf("cat.jpg"), listOf("run.mov")),
        )
    }

    @Test
    fun media_quote_names_the_file_and_where_it_lives() {
        MakoReply.startMedia("Image", "sunset.png", "file:///sdcard/sunset.png", fromAgent = true)
        assertEquals("Image: sunset.png\nfile:///sdcard/sunset.png", MakoReply.quote.value?.text)
        MakoReply.startMedia("Video", "clip.mp4", "clip.mp4", fromAgent = true)
        assertEquals("Video: clip.mp4", MakoReply.quote.value?.text)
    }
}
