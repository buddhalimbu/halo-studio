package app.halostudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GreenClothTest {
    private fun GreenCloth.stays(rgb: Int): Float { val t = ((GreenCloth.strength(rgb, channel) - from) / (to - from)).coerceIn(0f, 1f); return 1f - t * t * (3f - 2f * t) }

    @Test fun clothGoesAndPersonStays() {
        for (more in listOf(0.3f, 0.5f, 0.8f)) for (soft in listOf(0f, 0.35f, 0.7f)) {
            val c = GreenCloth(true, more = more, soft = soft)
            for (cloth in listOf(0x2A9E46, 0x1C6B30, 0x4FC36C, 0x145023)) assertEquals("%06x".format(cloth), 0f, c.stays(cloth), 0.1f)
            for (me in listOf(0xE7B28B, 0x8A5A3C, 0x3A2418, 0xFFFFFF, 0x808080, 0x0B0C0A, 0x1B1E29, 0xD02030, 0x2040C0)) assertEquals("%06x".format(me), 1f, c.stays(me), 0.02f)
        }
    }

    @Test fun findsTheCloth() {
        val room = IntArray(1000) { if (it % 3 == 0) 0xE7B28B else if (it % 3 == 1) 0x2A9E46 else 0x808080 }
        assertEquals(0x2A9E46, GreenCloth.find(room)!! and 0xFFFFFF)
        val blue = IntArray(1000) { if (it % 2 == 0) 0x2050C0 else 0xE7B28B }
        val c = GreenCloth(true, color = GreenCloth.find(blue)!!)
        assertEquals(2, c.channel); assertEquals(0f, c.stays(0x2050C0), 0.01f); assertEquals(1f, c.stays(0xE7B28B), 0.01f)
        assertNull(GreenCloth.find(IntArray(1000) { if (it < 40) 0x2A9E46 else 0x808080 }))
        assertTrue(GreenCloth().from < GreenCloth().to)
    }
}
