package io.github.nanomuse.speech

import com.openminis.app.data.model.SystemVoiceIds
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class MakoLocalModelsTest {

    @Test fun `picks are built-in voice ids, so the repository treats them as the phone's own engine`() {
        assertEquals(SystemVoiceIds.BUILTIN_PROVIDER_ID, MakoLocalModels.BUILTIN)
        MakoLocalModels.ALL.forEach { m ->
            val id = MakoLocalModels.pickId(m)
            assertTrue(id.startsWith(SystemVoiceIds.BUILTIN_PROVIDER_ID))
            assertEquals(m, MakoLocalModels.modelOfPick(id))
        }
        assertNull(MakoLocalModels.modelOfPick(null))
        assertNull(MakoLocalModels.modelOfPick("${SystemVoiceIds.BUILTIN_PROVIDER_ID}/${SystemVoiceIds.SYSTEM_TTS}"))
        assertNull(MakoLocalModels.modelOfPick("openrouter::openai/whisper-1"))
    }

    @Test fun `each model is pinned by https, size and a full checksum`() {
        MakoLocalModels.ALL.forEach { m ->
            assertTrue(m.url.startsWith("https://github.com/k2-fsa/sherpa-onnx/releases/download/"))
            assertTrue(m.url.endsWith("/${m.dir}.tar.bz2"))
            assertTrue(m.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(m.archiveBytes > 1_000_000)
            assertTrue(m.files.isNotEmpty())
        }
        assertEquals(MakoLocalModels.Kind.ASR, MakoLocalModels.MOONSHINE.kind)
        assertEquals(listOf(MakoLocalModels.MOONSHINE), MakoLocalModels.ALL)
    }

    @Test fun `archive paths cannot leave the folder`() {
        assertEquals("dir/a.onnx", MakoLocalModels.safeEntry("dir/a.onnx"))
        assertEquals("dir/a.onnx", MakoLocalModels.safeEntry("./dir//a.onnx"))
        assertEquals("dir/test_wavs", MakoLocalModels.safeEntry("dir/test_wavs/"))
        assertNull(MakoLocalModels.safeEntry("../evil"))
        assertNull(MakoLocalModels.safeEntry("dir/../../evil"))
        assertNull(MakoLocalModels.safeEntry("/etc/passwd"))
        assertNull(MakoLocalModels.safeEntry("./"))
        assertNull(MakoLocalModels.safeEntry(""))
    }

    @Test fun `a short take stays whole`() {
        val rate = 16_000
        val samples = FloatArray(rate * 10) { 0.1f }
        assertTrue(MakoLocalModels.splitPoints(samples, rate).isEmpty())
        assertEquals(1, MakoLocalModels.pieces(samples, rate).size)
    }

    @Test fun `a long take is cut at its quiet moments, never longer than the limit`() {
        val rate = 16_000
        // loud everywhere except a quiet half second at 21 s and at 45 s
        val samples = FloatArray(rate * 60) { i -> (0.5 * sin(i * 0.05)).toFloat() }
        for (q in listOf(21, 45)) for (i in q * rate until q * rate + rate / 2) samples[i] = 0f
        val cuts = MakoLocalModels.splitPoints(samples, rate)
        assertTrue(cuts.isNotEmpty())
        val first = cuts.first() / rate.toFloat()
        assertTrue("first cut at $first s", first in 21f..21.5f)
        val pieces = MakoLocalModels.pieces(samples, rate)
        assertEquals(samples.size, pieces.sumOf { it.size })
        pieces.forEach { assertTrue(it.size <= rate * 28) }
    }

    @Test fun `wav round trip keeps the samples and the rate`() {
        val samples = floatArrayOf(0f, 0.5f, -0.5f, 0.25f, -1f, 1f)
        val wav = MakoLocalModels.wav16(samples, 24_000)
        assertEquals(44 + samples.size * 2, wav.size)
        val (back, rate) = MakoLocalModels.pcm16Of(wav)!!
        assertEquals(24_000, rate)
        assertArrayEquals(samples, back, 1f / 16_000)
    }

    @Test fun `stereo wav with extra chunks is mixed down`() {
        val pcm = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(16384).putShort(0).putShort(-16384).putShort(-16384).array()
        val b = java.io.ByteArrayOutputStream()
        fun le32(v: Int) = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(v).array()
        fun le16(v: Int) = java.nio.ByteBuffer.allocate(2).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()
        b.write("RIFF".toByteArray()); b.write(le32(0)); b.write("WAVE".toByteArray())
        b.write("fmt ".toByteArray()); b.write(le32(16)); b.write(le16(1)); b.write(le16(2))
        b.write(le32(8000)); b.write(le32(32000)); b.write(le16(4)); b.write(le16(16))
        b.write("LIST".toByteArray()); b.write(le32(3)); b.write(byteArrayOf(1, 2, 3, 0))
        b.write("data".toByteArray()); b.write(le32(pcm.size)); b.write(pcm)
        val (mono, rate) = MakoLocalModels.pcm16Of(b.toByteArray())!!
        assertEquals(8000, rate)
        assertArrayEquals(floatArrayOf(0.25f, -0.5f), mono, 1e-4f)
    }

    @Test fun `not a pcm wav is refused`() {
        assertNull(MakoLocalModels.pcm16Of(ByteArray(10)))
        assertNull(MakoLocalModels.pcm16Of("RIFF\u0000\u0000\u0000\u0000WAVEjunk".toByteArray()))
    }
}
