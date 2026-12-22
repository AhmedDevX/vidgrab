package com.vidgrab.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The hand exchange is the only way two phones pair without a server, so the string has to survive a chat app, a QR code
 * and a person pasting the wrong thing. These are the rules: it round-trips, it is short, and a damaged or newer code says
 * what is wrong instead of failing later in the connection.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SignalTest {

    private val sdp = (1..40).joinToString("\r\n") { "a=some-line-of-session-description-$it" }
    private val blob = Signal.Blob("offer", sdp, listOf("candidate:1 1 udp 1 10.0.0.1 5000 typ host", "candidate:2 1 udp 1 10.0.0.2 5001 typ host"))

    @Test
    fun roundTrips() {
        val back = Signal.decode(Signal.encode(blob))
        assertEquals("offer", back.type)
        assertEquals(sdp, back.sdp)
        assertEquals(blob.candidates, back.candidates)
    }

    @Test
    fun fitsInOneLine() {
        val text = Signal.encode(blob)
        assertTrue("no newlines: a code that wraps is a code that gets cut", !text.contains("\n"))
        assertTrue("short enough to paste: " + text.length, text.length < 700)
        assertTrue("it says what it is", text.startsWith("WAGHA1:"))
    }

    @Test
    fun survivesSpacesAndNewlinesAroundIt() {
        val back = Signal.decode("  \n" + Signal.encode(blob) + "\n  ")
        assertEquals(sdp, back.sdp)
    }

    @Test
    fun aDamagedCodeSaysSo() {
        val good = Signal.encode(blob)
        val cases = mapOf(
            "" to "Nothing was pasted.",
            "hello" to "not a WAGHA code",
            good.substring(0, good.length - 20) to "damaged",
            "WAGHA1:!!!!" to "damaged",
        )
        for ((bad, expected) in cases) {
            try {
                Signal.decode(bad)
                fail("should have been refused: " + bad)
            } catch (e: Signal.Bad) {
                assertTrue("for " + bad + ": " + e.message, e.message!!.contains(expected))
            }
        }
    }

    @Test
    fun aNewerCodeIsRefusedWithItsOwnMessage() {
        // The same packing at version 2: an older app has to say so, not fail somewhere in the connection setup.
        val root = org.json.JSONObject().put("v", 2).put("t", "offer").put("s", sdp)
        val packed = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { it.write(root.toString().toByteArray()) }
        }.toByteArray()
        val newer = "WAGHA1:" + android.util.Base64.encodeToString(
            packed, android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE)
        try {
            Signal.decode(newer)
            fail("a newer code should be refused")
        } catch (e: Signal.Bad) {
            assertTrue("names the app: " + e.message, e.message!!.contains("newer WAGHA"))
        }
    }

    @Test
    fun anAnswerIsAnAnswer() {
        val answer = Signal.Blob("answer", sdp, emptyList())
        val back = Signal.decode(Signal.encode(answer))
        assertEquals("answer", back.type)
        assertTrue(Signal.describe(back).contains("an answer"))
        assertTrue(Signal.describe(back).contains("0 network"))
    }
}
