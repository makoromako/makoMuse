package io.github.nanomuse.speech.gsv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GsvSamplingTest {
    private fun dir(): File = Files.createTempDirectory("gsv").toFile()

    @Test
    fun savedValuesComeBackAndDefaultsLeaveNoFile() {
        val d = dir()
        assertEquals(GsvSampling.DEFAULT, GsvSampling.read(d))
        GsvSampling.write(d, GsvSampling(5, 0.8f, 0.9f))
        assertEquals(GsvSampling(5, 0.8f, 0.9f), GsvSampling.read(d))
        GsvSampling.write(d, GsvSampling(15, 1f, 1f))
        assertFalse(File(d, GsvSampling.FILE).exists())
        assertEquals(GsvSampling.DEFAULT, GsvSampling.read(d))
    }

    @Test
    fun valuesStayInTheWebAppsRanges() {
        assertEquals(GsvSampling(1, 0.05f, 0f), GsvSampling(0, 0f, -1f).clamped())
        assertEquals(GsvSampling(100, 1f, 1f), GsvSampling(500, 3f, 2f).clamped())
        assertEquals(GsvSampling(20, 0.67f, 0.33f), GsvSampling(20, 0.666f, 0.334f).clamped())
        val d = dir()
        File(d, GsvSampling.FILE).writeText("top_k=abc\ntemperature=0.5\nnoise\n")
        assertEquals(GsvSampling(15, 0.5f, 1f), GsvSampling.read(d))
    }

    @Test
    fun onlyTheOldDecodersAreSwapped() {
        val d = dir()
        File(d, "t2s_stage_decoder_fp32.onnx").writeText("old graph")
        File(d, "t2s_first_stage_decoder_fp32.onnx").writeText("someone else's graph")
        val old = mapOf(
            "t2s_stage_decoder_fp32.onnx" to setOf("1".repeat(64), GsvGraphs.sha256(File(d, "t2s_stage_decoder_fp32.onnx"))),
            "t2s_first_stage_decoder_fp32.onnx" to setOf("0".repeat(64)),
        )
        val opened = ArrayList<String>()
        val swapped = GsvGraphs.upgrade(d, old) { name ->
            opened += name
            "new graph".byteInputStream()
        }
        assertEquals(listOf("t2s_stage_decoder_fp32.onnx"), swapped)
        assertEquals(listOf("makomuse/gsv_graphs/t2s_stage_decoder_fp32.onnx"), opened)
        assertEquals("new graph", File(d, "t2s_stage_decoder_fp32.onnx").readText())
        assertEquals("someone else's graph", File(d, "t2s_first_stage_decoder_fp32.onnx").readText())
        assertEquals(emptyList<String>(), GsvGraphs.upgrade(d, old) { error("not needed") })
    }
}
