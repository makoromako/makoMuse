package io.github.nanomuse.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MakoPiperTest {

    /** A Piper voice config cut down to what the app reads. */
    private val config = """
        {
          "dataset": "johnny",
          "audio": {"sample_rate": 22050, "quality": "medium"},
          "espeak": {"voice": "en-us"},
          "language": {"code": "en_US", "name_english": "English"},
          "inference": {"noise_scale": 0.6, "length_scale": 1.1, "noise_w": 0.7},
          "phoneme_type": "espeak",
          "num_speakers": 1,
          "phoneme_id_map": {"_": [0], "^": [1], "$": [2], " ": [3], ",": [8], "a": [14], "ˈ": [120, 121]}
        }
    """.trimIndent()

    @Test fun `a voice config is read for what the app needs`() {
        val c = MakoPiper.parseConfig(config)
        assertEquals(22050, c.sampleRate)
        assertEquals("en-us", c.espeakVoice)
        assertEquals("English", c.language)
        assertEquals(1, c.speakers)
        assertEquals("johnny", c.dataset)
        assertEquals(1.1f, c.lengthScale, 1e-6f)
        assertEquals(0.6f, c.noiseScale, 1e-6f)
        assertEquals(0.7f, c.noiseW, 1e-6f)
        assertEquals(120, c.phonemeIds["ˈ"])
        assertEquals(3, c.phonemeIds[" "])
    }

    @Test fun `voices that are not eSpeak voices, or not configs, are refused with a reason`() {
        val text = runCatching { MakoPiper.parseConfig(config.replace("\"phoneme_type\": \"espeak\"", "\"phoneme_type\": \"text\"")) }
        assertTrue(text.exceptionOrNull()?.message.orEmpty().contains("\"text\" phonemes"))
        assertTrue(runCatching { MakoPiper.parseConfig("not json") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { MakoPiper.parseConfig("""{"audio":{"sample_rate":22050}}""") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `tokens come from the phoneme map, one id per phoneme`() {
        val lines = MakoPiper.tokensTxt(MakoPiper.parseConfig(config)).lines().filter { it.isNotEmpty() }.toSet()
        assertEquals(setOf("_ 0", "^ 1", "$ 2", "  3", ", 8", "a 14", "ˈ 120"), lines)
    }

    @Test fun `metadata is ONNX metadata_props in protobuf, as Python's encoder writes it`() {
        val one = MakoPiper.metadataBytes(mapOf("model_type" to "vits"))
        assertEquals("72120a0a6d6f64656c5f74797065120476697473", one.joinToString("") { "%02x".format(it) })
        val long = MakoPiper.metadataBytes(mapOf("k" to "v".repeat(200)))
        assertEquals(209, long.size)
        assertEquals("72ce010a016b12c80176", long.take(10).joinToString("") { "%02x".format(it) })
        val meta = MakoPiper.metadataFor(MakoPiper.parseConfig(config))
        assertEquals("piper", meta["comment"])
        assertEquals("22050", meta["sample_rate"])
        assertEquals("en-us", meta["voice"])
        assertTrue(MakoPiper.hasMetadata(byteArrayOf(1, 2, 3) + MakoPiper.metadataBytes(meta)))
        assertFalse(MakoPiper.hasMetadata(ByteArray(4096) { 7 }))
    }

    @Test fun `phonemes are Piper's, sentence by sentence`() {
        // what eSpeak NG answers for "Wake up, samurai. We have a city to burn!"
        val clauses = MakoPiper.parseClauses(
            "wˈeɪk ˈʌp\u001F,\u001F0\u001E" + "sˈæmjʊɹɹˌaɪ\u001F.\u001F1\u001E" + "wiː hæv ɐ sˈɪɾi tə bˈɜːn\u001F!\u001F1\u001E",
        )
        assertEquals(3, clauses.size)
        assertEquals(MakoPiper.Clause("wˈeɪk ˈʌp", ",", false), clauses[0])
        val sentences = MakoPiper.codepoints(clauses).map { cps -> String(cps, 0, cps.size) }
        // Piper's own phonemizer (piper-tts 1.9.2) gives these two for the same text
        assertEquals(listOf("wˈeɪk ˈʌp, sˈæmjʊɹɹˌaɪ.", "wiː hæv ɐ sˈɪɾi tə bˈɜːn!"), sentences)
    }

    @Test fun `language switches are dropped, accents split off, unknown symbols left out`() {
        val c = MakoPiper.codepoints(listOf(MakoPiper.Clause("(fr)ç(en)a", "", true)))
        assertArrayEquals(intArrayOf('c'.code, 0x0327, 'a'.code), c.single())
        val known = setOf('a'.code)
        assertArrayEquals(intArrayOf('a'.code), MakoPiper.codepoints(listOf(MakoPiper.Clause("ça", "", true)), known).single())
        assertTrue(MakoPiper.codepoints(listOf(MakoPiper.Clause("", "", true))).isEmpty())
        val knownFromConfig = MakoPiper.knownCodepoints(MakoPiper.parseConfig(config))
        assertTrue('ˈ'.code in knownFromConfig && ' '.code in knownFromConfig)
    }

    @Test fun `picks name a voice and nothing else`() {
        val id = MakoPiper.pickId("johnny-silverhand")
        assertEquals("__builtin_system_speech__/mako-local-piper/johnny-silverhand", id)
        assertEquals("johnny-silverhand", MakoPiper.keyOfPick(id))
        assertNull(MakoPiper.keyOfPick(MakoLocalModels.pickId(MakoLocalModels.MOONSHINE)))
        assertNull(MakoPiper.keyOfPick(MakoPiper.PICK_PREFIX + "../x"))
        assertNull(MakoPiper.keyOfPick(null))
        assertNull(MakoLocalModels.modelOfPick(id))
    }

    @Test fun `a name is suggested from the file`() {
        assertEquals("Johnny", MakoPiper.suggestedName("en_US-johnny-medium.onnx", null))
        assertEquals("Johnny silverhand", MakoPiper.suggestedName("johnny-silverhand.onnx", null))
        assertEquals("Alan", MakoPiper.suggestedName("en_GB-alan-low.onnx.json", null))
        assertEquals("Lessac", MakoPiper.suggestedName("en_US-medium.onnx", MakoPiper.parseConfig(config).copy(dataset = "lessac")))
    }
}
