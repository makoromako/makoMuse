package io.github.nanomuse.speech.gsv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GsvVoiceTest {

    private fun f(h: Int): Float = java.lang.Float.intBitsToFloat(GsvVoice.halfBitsToFloatBits(h))

    @Test
    fun halfFloatsConvertExactly() {
        assertEquals(0f, f(0x0000), 0f)
        assertEquals(1f, f(0x3C00), 0f)
        assertEquals(-2f, f(0xC000), 0f)
        assertEquals(65504f, f(0x7BFF), 0f)
        assertEquals(Math.scalb(1f, -24), f(0x0001), 0f)
        assertEquals(Math.scalb(1023f, -24), f(0x03FF), 0f)
        assertEquals(Math.scalb(1f, -14), f(0x0400), 0f)
        assertEquals(0.333251953125f, f(0x3555), 0f)
        assertTrue(f(0x7C00) == Float.POSITIVE_INFINITY)
        assertTrue(f(0xFC00) == Float.NEGATIVE_INFINITY)
        assertTrue(f(0x7E00).isNaN())
        assertEquals(0x80000000.toInt(), GsvVoice.halfBitsToFloatBits(0x8000))
        // every finite positive half is larger than the one before
        var prev = -1f
        for (h in 0x0000..0x7BFF) {
            val v = f(h)
            assertTrue("half $h", v > prev)
            assertEquals("sign of half $h", -v, f(h or 0x8000), 0f)
            prev = v
        }
    }

    /** Hands out the bytes one to three at a time, as a slow stream might. */
    private class Trickle(private val b: ByteArray) : InputStream() {
        private var at = 0
        private var step = 0
        override fun read(): Int = if (at < b.size) b[at++].toInt() and 0xff else -1
        override fun read(buf: ByteArray, off: Int, len: Int): Int {
            if (at >= b.size) return -1
            val n = minOf(len, 1 + (step++ % 3), b.size - at)
            System.arraycopy(b, at, buf, off, n)
            at += n
            return n
        }
    }

    @Test
    fun halfStreamsSurviveOddReads() {
        val halves = intArrayOf(0x3C00, 0xC000, 0x3555, 0x0001, 0x7BFF, 0x0000, 0x4248)
        val src = ByteBuffer.allocate(halves.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        halves.forEach { src.putShort(it.toShort()) }
        val out = ByteArrayOutputStream()
        GsvVoice.halfToFloat(Trickle(src.array()), out, ByteArray(5))
        val got = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        assertEquals(halves.size, got.remaining())
        halves.forEachIndexed { i, h -> assertEquals(f(h), got.get(i), 0f) }
    }

    private fun meta(sslFrames: Int = 1, format: String = GsvVoice.FORMAT, version: Int = 1): String {
        val symbols = (0 until 120).joinToString(",") { "\"s$it\"" } + ",\"UNK\""
        return """{"format":"$format","formatVersion":$version,"name":"Test","modelVersion":"v2ProPlus","language":"en",
            "sampleRate":32000,"pauseSeconds":0.3,"maxSteps":500,"refText":"Hi.","refSeq":[1,2,3],
            "sslShape":[1,768,$sslFrames],
            "graphs":["t2s_encoder_fp32.onnx","t2s_first_stage_decoder_fp32.onnx","t2s_stage_decoder_fp32.onnx","vits_fp32.onnx"],
            "weights":{"t2s_encoder_fp32.bin":{"fp16":"t2s_encoder_fp16.bin","bytes":8},
                       "t2s_shared_fp32.bin":{"fp16":"t2s_shared_fp16.bin","bytes":16},
                       "vits_fp32.bin":{"fp16":"vits_fp16.bin","bytes":4}},
            "symbols":[$symbols]}"""
    }

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun voiceEntries(metaJson: String = meta()): LinkedHashMap<String, ByteArray> = linkedMapOf(
        "gsv.json" to metaJson.toByteArray(),
        "t2s_encoder_fp32.onnx" to ByteArray(10),
        "t2s_first_stage_decoder_fp32.onnx" to ByteArray(10),
        "t2s_stage_decoder_fp32.onnx" to ByteArray(10),
        "vits_fp32.onnx" to ByteArray(10),
        "t2s_encoder_fp16.bin" to byteArrayOf(0x00, 0x3C, 0x00, 0xC0.toByte()),
        "t2s_shared_fp16.bin" to ByteArray(8),
        "vits_fp16.bin" to ByteArray(2),
        "ssl_content.f32" to ByteArray(768 * 4),
        "ge.f32" to ByteArray(1024 * 4),
        "ge_advanced.f32" to ByteArray(512 * 4),
        "../evil.txt" to ByteArray(3),
    )

    private fun tempDir(): File = File(System.getProperty("java.io.tmpdir"), "gsv-test-${System.nanoTime()}")

    @Test
    fun unpacksAndChecksAVoiceFile() {
        val dir = tempDir()
        try {
            val meta = GsvVoice.unpack(ByteArrayInputStream(zip(voiceEntries())), dir)
            assertEquals("Test", meta.name)
            assertTrue(GsvVoice.isVoice(dir))
            assertEquals(8L, File(dir, "t2s_encoder_fp32.bin").length())
            val w = ByteBuffer.wrap(File(dir, "t2s_encoder_fp32.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1f, w.getFloat(0), 0f)
            assertEquals(-2f, w.getFloat(4), 0f)
            assertTrue(!File(dir, "t2s_encoder_fp16.bin").exists())
            assertTrue(!File(dir.parentFile, "evil.txt").exists())
            assertEquals(120L, meta.symbolIds.getValue("UNK"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun refusesDamagedOrForeignFiles() {
        fun fails(entries: Map<String, ByteArray>, wanted: String) {
            val dir = tempDir()
            try {
                GsvVoice.unpack(ByteArrayInputStream(zip(entries)), dir)
                throw AssertionError("expected a refusal mentioning $wanted")
            } catch (e: IllegalArgumentException) {
                assertTrue("${e.message}", e.message.orEmpty().contains(wanted))
                assertTrue(!GsvVoice.isVoice(dir))
            } finally {
                dir.deleteRecursively()
            }
        }
        fails(voiceEntries().apply { remove("gsv.json") }, "not a makoMuse voice file")
        fails(voiceEntries().apply { put("vits_fp16.bin", ByteArray(6)) }, "damaged or cut short")
        fails(voiceEntries().apply { remove("vits_fp32.onnx") }, "missing vits_fp32.onnx")
        fails(voiceEntries(meta(sslFrames = 2)), "reference is damaged")
        fails(voiceEntries(meta(format = "other")), "not a makoMuse voice file")
        fails(voiceEntries(meta(version = 9)), "newer makoMuse")
        fails(voiceEntries(moodsMeta().replace("\"calm\":{", "\"Calm Mood\":{")), "bad name")
    }

    private fun moodsMeta(): String {
        val symbols = (0 until 120).joinToString(",") { "\"s$it\"" } + ",\"UNK\""
        fun mood(n: String, frames: Int) = """"$n":{"refText":"Hi.","refSeq":[1,2,3],"sslShape":[1,768,$frames],
            "ssl":"ref_${n}_ssl.f32","ge":"ref_${n}_ge.f32","geAdvanced":"ref_${n}_geadv.f32","clip":"$n.wav"}"""
        return """{"format":"makomuse-gsv","formatVersion":2,"name":"Test","modelVersion":"v2ProPlus","language":"en",
            "sampleRate":32000,"pauseSeconds":0.3,"maxSteps":500,"defaultMood":"joking",
            "moods":{${mood("calm", 1)},${mood("joking", 2)}},
            "graphs":["t2s_encoder_fp32.onnx","t2s_first_stage_decoder_fp32.onnx","t2s_stage_decoder_fp32.onnx","vits_fp32.onnx"],
            "weights":{"t2s_encoder_fp32.bin":{"fp16":"t2s_encoder_fp16.bin","bytes":8},
                       "t2s_shared_fp32.bin":{"fp16":"t2s_shared_fp16.bin","bytes":16},
                       "vits_fp32.bin":{"fp16":"vits_fp16.bin","bytes":4}},
            "symbols":[$symbols]}"""
    }

    @Test
    fun aClipsWordsGetTheWebAppsFullStop() {
        val words = "\"calm\":{\"refText\":\"Hi."
        val withStop = moodsMeta().replace("\"s5\",", "\".\",").replace(words, "\"calm\":{\"refText\":\"Hi there")
        val meta = GsvVoice.parse(withStop)
        assertEquals(listOf(1L, 2L, 3L, 5L), meta.moods.getValue("calm").refSeq.toList())
        assertEquals(listOf(1L, 2L, 3L), meta.moods.getValue("joking").refSeq.toList())
    }

    @Test
    fun unpacksAVoiceWithMoods() {
        val entries = voiceEntries(moodsMeta()).apply {
            remove("ssl_content.f32")
            remove("ge.f32")
            remove("ge_advanced.f32")
            put("ref_calm_ssl.f32", ByteArray(768 * 4))
            put("ref_calm_ge.f32", ByteArray(1024 * 4))
            put("ref_calm_geadv.f32", ByteArray(512 * 4))
            put("ref_joking_ssl.f32", ByteArray(768 * 2 * 4))
            put("ref_joking_ge.f32", ByteArray(1024 * 4))
            put("ref_joking_geadv.f32", ByteArray(512 * 4))
        }
        val dir = tempDir()
        try {
            val meta = GsvVoice.unpack(ByteArrayInputStream(zip(entries)), dir)
            assertEquals(listOf("calm", "joking"), meta.moods.keys.toList())
            assertEquals("joking", meta.defaultMood)
            assertEquals("calm", meta.mood("calm").name)
            assertEquals("joking", meta.mood("angry").name)
            assertEquals("calm", meta.mood("angry", fallback = "calm").name)
            assertEquals(2L, meta.mood("joking").sslShape[2])
            assertTrue(File(dir, "ref_joking_ssl.f32").isFile)
        } finally {
            dir.deleteRecursively()
        }
        val broken = LinkedHashMap(entries).apply { put("ref_joking_ssl.f32", ByteArray(768 * 4)) }
        val dir2 = tempDir()
        try {
            GsvVoice.unpack(ByteArrayInputStream(zip(broken)), dir2)
            throw AssertionError("a short mood reference should be refused")
        } catch (e: IllegalArgumentException) {
            assertTrue("${e.message}", e.message.orEmpty().contains("joking reference is damaged"))
        } finally {
            dir2.deleteRecursively()
        }
    }

    @Test
    fun oneClipVoicesHaveOneMood() {
        val meta = GsvVoice.parse(meta())
        assertEquals(listOf(GsvVoice.ONLY_MOOD), meta.moods.keys.toList())
        assertEquals("ssl_content.f32", meta.mood(null).ssl)
        assertEquals(GsvVoice.ONLY_MOOD, meta.mood("joking").name)
    }

    @Test
    fun spokenTokensLeaveOutPromptAndStop() {
        val y = longArrayOf(7, 8, 9, 100, 200, 300, 1024)
        assertEquals(listOf(100L, 200L, 300L), GsvEngine.cleanTokens(y, 3, stopped = true).toList())
        assertEquals(listOf(100L, 200L, 300L), GsvEngine.cleanTokens(y.copyOf(6), 3, stopped = false).toList())
        assertEquals(listOf(100L), GsvEngine.cleanTokens(longArrayOf(1, 100, 1024, 5, 6), 1, stopped = false).toList())
        assertEquals(0, GsvEngine.cleanTokens(longArrayOf(1, 2, 3), 3, stopped = true).size)
    }

    @Test
    fun sentencesAreCutLikeGptSovits() {
        assertEquals(
            listOf("Hi. This is a longer sentence! And a third? ok"),
            GsvSentences.split("Hi. This is a longer sentence! And a third? ok"),
        )
        assertEquals(
            listOf("Wait, you paid forty bucks for that? Fine.", "Let's go, we're already late."),
            GsvSentences.split("Wait, you paid forty bucks for that? Fine. Let's go, we're already late."),
        )
        assertEquals(listOf("Well.", "I guess so… maybe."), GsvSentences.split("Well... I guess so… maybe."))
        assertEquals(listOf("Line one", "line two."), GsvSentences.split("Line one\nline two."))
        assertEquals(listOf("Tab separated words."), GsvSentences.split("Tab\tseparated words."))
        assertEquals(emptyList<String>(), GsvSentences.split("... ?! "))
        assertEquals(listOf("It takes 3.5 seconds.", "Then 2."), GsvSentences.split("It takes 3.5 seconds. Then 2."))
        assertEquals("Hello.", GsvSentences.closed("Hello"))
        assertEquals("Hello?", GsvSentences.closed("Hello?"))
        val long = (1..120).joinToString(" ") { "word$it," }
        val pieces = GsvSentences.split(long)
        assertTrue(pieces.size > 1)
        assertTrue(pieces.all { it.length <= 300 })
        assertEquals(long, pieces.joinToString(" "))
    }
}
