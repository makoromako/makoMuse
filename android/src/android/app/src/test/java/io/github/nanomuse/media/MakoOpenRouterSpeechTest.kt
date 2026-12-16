package io.github.nanomuse.media

import com.openminis.app.data.model.LLMModel
import com.openminis.app.provider.voice.VoiceOutputFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MakoOpenRouterSpeechTest {
    @Test
    fun aModelsListGivesIdsNamesAndVoicesHoweverTheVoicesAreWritten() {
        val body = """{"data":[
            {"id":"openai/gpt-4o-mini-tts","name":"OpenAI: GPT-4o mini TTS","supported_voices":["alloy","nova"]},
            {"id":"mistralai/voxtral-mini-tts","name":"Voxtral Mini TTS","supported_voices":[{"id":"paul"},{"name":"amy"}]},
            {"id":"openai/whisper-1"},
            {"id":"openai/whisper-1","name":"again"},
            {"name":"no id"}
        ]}"""
        val models = MakoOpenRouterSpeech.parse(body)
        assertEquals(listOf("openai/gpt-4o-mini-tts", "mistralai/voxtral-mini-tts", "openai/whisper-1"), models.map { it.id })
        assertEquals(listOf("alloy", "nova"), models[0].voices)
        assertEquals(listOf("paul", "amy"), models[1].voices)
        assertEquals("openai/whisper-1", models[2].name)
        assertTrue(models[2].voices.isEmpty())
        assertTrue(MakoOpenRouterSpeech.parse("not json").isEmpty())
    }

    @Test
    fun theModelIdIsNeverSentAsTheVoice() {
        // read-aloud passes the model id as the voice; a model with no listed voices gets the default
        assertEquals("alloy", MakoOpenRouterSpeech.voiceFor("some/unknown-tts", "some/unknown-tts", "alloy"))
        assertEquals("nova", MakoOpenRouterSpeech.voiceFor("some/unknown-tts", "nova", "alloy"))
        assertEquals("alloy", MakoOpenRouterSpeech.voiceFor("some/unknown-tts", null, "alloy"))
    }

    @Test
    fun aRefusedFormatIsAskedAgainInOneTheModelMakes() {
        val gemini = "Request failed (HTTP 400): response_format \"mp3\" is not supported by this provider. Supported: pcm, wav."
        assertEquals(VoiceOutputFormat.WAV, MakoOpenRouterSpeech.formatFromRefusal(gemini))
        assertEquals(VoiceOutputFormat.OPUS, MakoOpenRouterSpeech.formatFromRefusal("response_format not supported. Supported: pcm, opus"))
        assertEquals(VoiceOutputFormat.WAV, MakoOpenRouterSpeech.formatFromRefusal("bad response_format"))
        assertNull(MakoOpenRouterSpeech.formatFromRefusal("Request failed (HTTP 400): unknown voice"))
        assertNull(MakoOpenRouterSpeech.formatFromRefusal(null))
    }

    @Test
    fun speechOnlyModelsAreNotChatModels() {
        fun m(id: String, ins: List<String>?, outs: List<String>?) = LLMModel(id, id, "openRouter", inputModalities = ins, outputModalities = outs)
        assertTrue(MakoOpenRouterSpeech.isSpeechOnly(m("openai/whisper-large-v3-turbo", listOf("audio"), listOf("text"))))
        assertTrue(MakoOpenRouterSpeech.isSpeechOnly(m("google/gemini-3.8-flash-tts", listOf("text"), listOf("audio"))))
        assertFalse(MakoOpenRouterSpeech.isSpeechOnly(m("openai/gpt-audio", listOf("text", "audio"), listOf("text", "audio"))))
        assertFalse(MakoOpenRouterSpeech.isSpeechOnly(m("google/gemini-flash", listOf("text", "image", "audio"), listOf("text"))))
        assertFalse(MakoOpenRouterSpeech.isSpeechOnly(m("plain", null, null)))
    }
}
