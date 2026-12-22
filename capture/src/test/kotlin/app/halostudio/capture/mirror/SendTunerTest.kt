package app.halostudio.capture.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendTunerTest {
    private fun SendTuner.run(seconds: Int, late: Float, hot: Boolean = false) = (1..seconds).count { second(late, hot) }

    @Test fun stillWhenAllIsWell() {
        val t = SendTuner(SendLevel.HIGH)
        assertEquals(0, t.run(600, 0f)); assertEquals(SendLevel.HIGH, t.level); assertEquals("", t.reason)
    }

    @Test fun slowWifiLowersBitrateThenSizeAndComesBack() {
        val t = SendTuner(SendLevel.HIGH)
        t.run(2, 1f); assertEquals(SendLevel.HIGH, t.level); assertTrue(t.bitrate < SendLevel.HIGH.bitrate)
        t.run(6, 1f); assertEquals(SendLevel.NORMAL, t.level); assertEquals("the Wi-Fi is slow", t.reason)
        t.run(60, 1f); assertEquals(SendLevel.LIGHT, t.level)
        assertTrue(t.bitrate > 900_000)
        t.run(400, 0f); assertEquals(SendLevel.HIGH, t.level); assertEquals(SendLevel.HIGH.bitrate, t.bitrate); assertEquals("", t.reason)
    }

    @Test fun heatStepsDownSlowly() {
        val t = SendTuner(SendLevel.MAX)
        t.run(5, 0f, hot = true); assertEquals(SendLevel.HIGH, t.level)
        t.run(20, 0f, hot = true); assertEquals(SendLevel.NORMAL, t.level)
        t.run(100, 0f, hot = true); assertEquals(SendLevel.LIGHT, t.level); assertEquals("the phone is hot", t.reason)
        assertFalse(t.second(0f, true))
    }

    @Test fun waitsLongerAfterAFailedRaise() {
        val t = SendTuner(SendLevel.NORMAL)
        t.run(1, 0f, hot = true); assertEquals(SendLevel.LIGHT, t.level)
        t.run(60, 0f); assertEquals(SendLevel.NORMAL, t.level)
        t.run(1, 0f, hot = true); assertEquals(SendLevel.LIGHT, t.level)
        t.run(70, 0f); assertEquals(SendLevel.LIGHT, t.level)
        t.run(60, 0f); assertEquals(SendLevel.NORMAL, t.level)
    }

    @Test fun startsByPhone() {
        assertEquals(SendLevel.LIGHT, SendLevel.forPhone(2.8f, false)); assertEquals(SendLevel.LIGHT, SendLevel.forPhone(8f, true))
        assertEquals(SendLevel.NORMAL, SendLevel.forPhone(5.5f, false)); assertEquals(SendLevel.HIGH, SendLevel.forPhone(7.3f, false))
    }
}
