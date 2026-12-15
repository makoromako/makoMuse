package io.github.nanomuse.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MakoSniffTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun ascii(s: String, pad: Int = 0) = s.toByteArray(Charsets.US_ASCII) + ByteArray(pad)
    private val png = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A)
    private val jpg = bytes(0xFF, 0xD8, 0xFF, 0xE0)
    private val mp4 = bytes(0, 0, 0, 0x18) + ascii("ftypisom")
    private val mov = bytes(0, 0, 0, 0x14) + ascii("ftypqt  ")

    @Test
    fun recognisesTheCommonFormats() {
        assertEquals("png", MakoSniff.extensionOf(png))
        assertEquals("jpg", MakoSniff.extensionOf(jpg))
        assertEquals("gif", MakoSniff.extensionOf(ascii("GIF89a")))
        assertEquals("webp", MakoSniff.extensionOf(ascii("RIFF") + bytes(0, 0, 0, 0) + ascii("WEBPVP8 ")))
        assertEquals("mp4", MakoSniff.extensionOf(mp4))
        assertEquals("mov", MakoSniff.extensionOf(mov))
        assertEquals("mp3", MakoSniff.extensionOf(ascii("ID3", 4)))
        assertNull(MakoSniff.extensionOf(ascii("{\"a\":1}")))
        assertNull(MakoSniff.extensionOf(ByteArray(0)))
    }

    @Test
    fun aMediaNameFollowsTheBytes() {
        assertEquals("/tmp/out.jpg", MakoSniff.fitExtension("/tmp/out.png", jpg))
        assertEquals("/tmp/clip.mp4", MakoSniff.fitExtension("/tmp/clip.webm", mp4))
        assertEquals("/tmp/out.png", MakoSniff.fitExtension("/tmp/out", png))
    }

    @Test
    fun anAgreeingOrChosenNameStays() {
        assertEquals("/tmp/out.jpeg", MakoSniff.fitExtension("/tmp/out.jpeg", jpg))
        assertEquals("/tmp/out.png", MakoSniff.fitExtension("/tmp/out.png", png))
        assertEquals("/tmp/raw.bin", MakoSniff.fitExtension("/tmp/raw.bin", png))
        assertEquals("/tmp/a.json", MakoSniff.fitExtension("/tmp/a.json", ascii("{}")))
        assertEquals("/tmp/dir.v2/out.png", MakoSniff.fitExtension("/tmp/dir.v2/out", png))
    }
}
