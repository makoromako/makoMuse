package io.github.nanomuse.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** makoMuse: reading OpenRouter's media lists and fitting a clip to what a model takes. */
class MakoOpenRouterMediaTest {

    @Test
    fun picture_list_leaves_out_edit_and_upscale() {
        val body = """{"data":[{"id":"bytedance-seed/seedream-4.5"},{"id":"black-forest-labs/flux-2-edit"},
            {"id":"recraft/upscale"},{"id":"google/gemini-2.5-flash-image"}]}"""
        assertEquals(listOf("bytedance-seed/seedream-4.5", "google/gemini-2.5-flash-image"), MakoOpenRouterMedia.parseImageModels(body))
    }

    @Test
    fun video_list_reads_limits() {
        val body = """{"data":[
            {"id":"google/veo-3.1-lite","supported_durations":[4,6,8],"supported_resolutions":["720p","1080p"],
             "supported_aspect_ratios":["16:9","9:16"],"supported_frame_images":["first_frame","last_frame"]},
            {"id":"bytedance/seedance-2.5-flash","supported_durations":[-1,4,5,6],"supported_resolutions":["480p","720p"],"supported_aspect_ratios":null},
            {"id":"black-forest-labs/flux-video-edit","required_input_modalities":["video"]}]}"""
        val models = MakoOpenRouterMedia.parseVideoModels(body)
        assertEquals(3, models.size)
        assertEquals(listOf(4, 6, 8), models[0].durations)
        assertEquals(listOf(4, 5, 6), models[1].durations)
        assertNull(models[1].aspectRatios)
        assertTrue(models[0].usable)
        assertFalse(models[2].usable)
    }

    @Test
    fun fitting_a_clip() {
        assertEquals(4, MakoOpenRouterMedia.pickDuration(4, listOf(4, 6, 8)))
        assertEquals(6, MakoOpenRouterMedia.pickDuration(6, listOf(4, 6, 8)))
        assertEquals(4, MakoOpenRouterMedia.pickDuration(5, listOf(4, 6, 8))) // a tie goes to the shorter
        assertEquals(5, MakoOpenRouterMedia.pickDuration(2, listOf(5, 10)))
        assertEquals(7, MakoOpenRouterMedia.pickDuration(7, null))
        assertEquals("480p", MakoOpenRouterMedia.pickResolution(listOf("1080p", "720p", "480p")))
        assertNull(MakoOpenRouterMedia.pickResolution(null))
        assertEquals("1:1", MakoOpenRouterMedia.pickAspect("1:1", null))
        assertEquals("16:9", MakoOpenRouterMedia.pickAspect("1:1", listOf("9:16", "16:9")))
        assertEquals("9:16", MakoOpenRouterMedia.pickAspect("1:1", listOf("9:16")))
    }

    @Test
    fun json_keeps_slashes_plain() {
        val body = org.json.JSONObject().put("url", "data:image/png;base64,ab/cd+ef==").put("path", "a\\/b")
        val out = MakoOpenRouterMedia.plainJson(body)
        assertTrue(out.contains("data:image/png;base64,ab/cd+ef=="))
        assertFalse(out.contains("image\\/png"))
        // a real backslash before a slash survives the swap
        assertEquals("a\\/b", org.json.JSONObject(out).getString("path"))
    }

    @Test
    fun aspect_from_size() {
        assertEquals("1:1", MakoOpenRouterMedia.aspectOf("1024x1024"))
        assertEquals("2:3", MakoOpenRouterMedia.aspectOf("1024x1536"))
        assertNull(MakoOpenRouterMedia.aspectOf("2K"))
    }
}
