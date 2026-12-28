package app.halostudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FacecamLookTest {
    private val drawn = FrameStyle.entries.filter { it.drawn }

    @Test fun everyFrameIsInAList() {
        assertEquals(36, drawn.size)
        assertEquals(18, drawn.count { it.group == FrameGroup.LINES })
        assertEquals(9, drawn.count { it.group == FrameGroup.WHITE })
        assertEquals(9, drawn.count { it.group == FrameGroup.SOFT })
        // no name twice in one list
        FrameGroup.entries.forEach { g -> val l = drawn.filter { it.group == g }.map { it.label }; assertEquals(l.size, l.toSet().size) }
        assertTrue(drawn.all { it.room > 0f })
    }

    @Test fun plansAreSoundAtEveryMomentAndSize() {
        for (s in drawn) for ((hx, hy, r) in listOf(Triple(226.0, 142.0, 18.0), Triple(146.0, 146.0, 146.0), Triple(82.0, 146.0, 0.0), Triple(400.0, 81.0, 40.0)))
            for (i in 0..60) {
                val p = LinePlan(s, hx, hy, r, i / 60.0 % 1.0, null)
                for (v in listOf(p.a1, p.b1, p.a2, p.b2, p.corner, p.r1, p.r2, p.k, p.q)) assertTrue("$s", v.all { it.isFinite() })
                assertTrue("$s step", p.a1[2] > 0f && p.a2[2] > 0f)
                assertTrue("$s length ${p.a1[1]}", p.a1[1] <= p.a1[2] + 0.01f)
                if (s == FrameStyle.F12 || s == FrameStyle.G6 || s == FrameStyle.H6) assertTrue("$s corners", p.corner.all { it > 0f })
            }
    }

    /** The pictures of the last and the first moment must join up, or the frame jumps every six seconds. */
    @Test fun roundsJoinUp() {
        for (s in drawn) {
            val a = LinePlan(s, 226.0, 142.0, 18.0, 0.0, null); val b = LinePlan(s, 226.0, 142.0, 18.0, 0.9999999, null)
            fun apart(x: Float, y: Float, step: Float): Float { val d = abs(x - y) % step; return minOf(d, step - d) }
            val colours = a.k[1]
            if (a.b1[3] > 0f && b.b1[3] > 0f) assertTrue("$s ${a.a1[0]} ${b.a1[0]} ${a.a1[2]}", apart(a.a1[0], b.a1[0], a.a1[2] * colours) < 0.1f)
            if (a.b2[3] > 0f) assertTrue("$s second", apart(a.a2[0], b.a2[0], a.a2[2]) < 0.1f)
        }
    }

    @Test fun ownColourOnlyWhereItFits() {
        assertEquals(0x123456, LinePlan(FrameStyle.F2, 226.0, 142.0, 18.0, 0.0, 0x123456).c[0])
        assertEquals(0x123456, LinePlan(FrameStyle.G1, 226.0, 142.0, 18.0, 0.0, 0x123456).gc)
        assertEquals(0xe3173e, LinePlan(FrameStyle.F3, 226.0, 142.0, 18.0, 0.0, 0x123456).c[0])
    }

    @Test fun frameMovesInFromTheEdge() {
        val f = FacecamFrame(FrameStyle.G1)
        val b = f.movedIn(NRect(0.8f, 0f, 1f, 0.25f), 1920, 1080)
        val room = f.style.room * f.unit(384f, 270f)
        assertEquals(1920 - room, b.right * 1920, 0.5f); assertEquals(room, b.top * 1080, 0.5f)
        assertEquals(0.2f, b.width, 0.0001f); assertEquals(0.25f, b.height, 0.0001f)
        val inside = NRect(0.4f, 0.4f, 0.6f, 0.6f)
        assertEquals(inside, f.movedIn(inside, 1920, 1080))
    }

    @Test fun facecamFollowsThePhone() {
        val t = AutoTurn()
        assertFalse(t.position(2, 0)); assertEquals(0, t.turn)
        // passing through a slant changes nothing, and neither does a quick swing
        assertFalse(t.position(50, 100)); assertFalse(t.position(85, 200)); assertFalse(t.position(10, 300)); assertEquals(0, t.turn)
        // settled on its side
        assertFalse(t.position(80, 1000)); assertFalse(t.position(92, 1200)); assertTrue(t.position(91, 1360)); assertEquals(90, t.turn)
        // flat on the table: stays as it was
        assertFalse(t.position(-1, 2000)); assertFalse(t.position(-1, 9000)); assertEquals(90, t.turn)
        assertFalse(t.position(271, 9100)); assertTrue(t.position(268, 9500)); assertEquals(270, t.turn)
        assertFalse(t.position(359, 9600)); assertTrue(t.position(1, 9990)); assertEquals(0, t.turn)
    }

    @Test fun facecamOpensTheWayThePhoneIsHeld() {
        val t = AutoTurn(0)
        assertTrue(t.position(268, 0)); assertEquals(270, t.turn)
    }

    @Test fun closingTheAppIsNotACrash() {
        val run = "22:01:54.982 [main] Studio started\n05:05:06.724 [main] shutdown\n05:05:06.900 [main] Studio stopped\n"
        assertTrue(Trail.wasClosed(run))
        assertFalse(Trail.wasClosed(run + "05:06:00.000 [main] Studio started\n"))
        assertFalse(Trail.wasClosed("22:01:54.982 [main] Studio started\n"))
        assertFalse(Trail.wasClosed(""))
    }

    @Test fun motionSensor() {
        assertEquals(0, AutoTurn.degrees(0f, 9.8f, 0f)); assertEquals(90, AutoTurn.degrees(-9.8f, 0f, 0f))
        assertEquals(180, AutoTurn.degrees(0f, -9.8f, 0f)); assertEquals(270, AutoTurn.degrees(9.8f, 0f, 0f))
        assertEquals(-1, AutoTurn.degrees(0.4f, 0.3f, 9.7f))
        // held perfectly still, the way a phone on a stand is
        val a = AutoTurn(); var t = 0L
        repeat(5) { assertFalse(a.position(AutoTurn.degrees(0f, 9.8f, 0f), t)); t += 200 }
        repeat(5) { a.position(AutoTurn.degrees(9.8f, 0f, 0f), t); t += 200 }
        assertEquals(270, a.turn)
    }
}
