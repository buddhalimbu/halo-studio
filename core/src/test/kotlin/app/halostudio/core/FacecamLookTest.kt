package app.halostudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class FacecamLookTest {
    private fun ring(cx: Float, cy: Float, rx: Float, ry: Float, tilt: Float = 0f, ox: Float = 100f, oy: Float = 120f) = FloatArray(72) { i ->
        val t = (i / 2) * 2 * PI / 36
        val x = cx + rx * cos(t).toFloat() - ox; val y = cy + ry * sin(t).toFloat() - oy
        if (i % 2 == 0) ox + x * cos(tilt) - y * sin(tilt) else oy + x * sin(tilt) + y * cos(tilt)
    }
    private fun face(tilt: Float = 0f, swap: Boolean = false): FaceMap {
        val a = ring(80f, 100f, 10f, 4f, tilt); val b = ring(120f, 100f, 10f, 4f, tilt)
        return FaceMap.from(200, 240, ring(100f, 120f, 50f, 70f, tilt), if (swap) b else a, if (swap) a else b,
            ring(100f, 160f, 18f, 8f, tilt), ring(100f, 160f, 14f, 3f, tilt)) { _, _ -> 0xFFCC9966.toInt() }!!
    }

    @Test fun findsThePartsOfAFace() {
        val f = face()
        assertEquals(80f, f.eye0X, 0.5f); assertEquals(120f, f.eye1X, 0.5f); assertEquals(10f, f.eyeR, 0.2f)
        assertEquals(100f, f.faceX, 0.5f); assertEquals(120f, f.faceY, 0.5f); assertEquals(50f, f.faceW, 0.5f); assertEquals(70f, f.faceH, 0.5f)
        assertEquals(18f, f.mouthW, 0.3f); assertEquals(3f, f.mouthOpen, 0.2f); assertEquals(0.8f, f.r, 0.01f)
    }

    @Test fun eyeOrderDoesNotMatter() {
        assertEquals(face().eye0X, face(swap = true).eye0X, 0.01f)
    }

    @Test fun tiltedHeadKeepsItsSize() {
        val f = face(tilt = 0.4f)
        assertEquals(50f, f.faceW, 1f); assertEquals(70f, f.faceH, 1f); assertEquals(10f, f.eyeR, 0.3f)
        assertEquals(100f, f.faceX, 1f); assertEquals(120f, f.faceY, 1f)
    }

    /** The same turning as the layer shader: upright (dx, dy) to stored (sx, sy). */
    @Test fun turnedFacecam() {
        val f = face()
        val dx = f.eye0X / f.w; val dy = f.eye0Y / f.h
        for ((turn, want) in listOf(0 to (dx to dy), 90 to (dy to 1 - dx), 180 to (1 - dx to 1 - dy), 270 to (1 - dy to dx))) {
            val sw = if (turn % 180 == 0) 400f else 480f; val sh = if (turn % 180 == 0) 480f else 400f
            val s = f.stored(turn, sw, sh)
            assertEquals("turn $turn x", want.first * sw, s.eye0X, 0.5f); assertEquals("turn $turn y", want.second * sh, s.eye0Y, 0.5f)
            assertEquals(20f, s.eyeR, 0.5f)
            // the mouth stays on the "down" side of the eye line
            val ex = s.eye1X - s.eye0X; val ey = s.eye1Y - s.eye0Y
            assertTrue("turn $turn", ex * (s.mouthY - s.eye0Y) - ey * (s.mouthX - s.eye0X) > 0)
        }
    }

    @Test fun noFaceWithoutEnoughPoints() =
        assertNull(FaceMap.from(200, 240, FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0), FloatArray(0)) { _, _ -> 0 })

    @Test fun lookIsOffByDefault() {
        assertTrue(FacecamFrame().isNone); assertFalse(FacecamFrame().tagOn); assertTrue(Beauty().isNone)
        assertTrue(FacecamFrame(tagOn = true, tag = "  ").isNone)
        assertNotNull(Beauty.presets.firstOrNull { it.first == "Off" && it.second.isNone })
    }

    @Test fun movedInFrameIsNeverCutOff() {
        for (style in FrameStyle.entries) for (box in listOf(NRect(0f, 0f, 0.25f, 0.25f), NRect(0.75f, 0.75f, 1f, 1f), NRect(0.7f, 0f, 1f, 0.4f), NRect(0.4f, 0.4f, 0.6f, 0.6f))) {
            val f = FacecamFrame(style); val b = f.movedIn(box, 1920, 1080)
            assertEquals(box.width, b.width, 1e-4f); assertEquals(box.height, b.height, 1e-4f)
            assertTrue("$style $b", b.left > 0f && b.top > 0f && b.right < 1f && b.bottom < 1f)
            assertEquals(b.left, f.movedIn(b, 1920, 1080).left, 1e-4f)
        }
        val middle = NRect(0.4f, 0.4f, 0.6f, 0.6f)
        assertEquals(middle.left, FacecamFrame(FrameStyle.LIGHTS).movedIn(middle, 1920, 1080).left, 1e-5f)
        // too large for any room: it goes to the middle instead of off the screen
        val whole = FacecamFrame(FrameStyle.NEPAL).movedIn(NRect.FULL, 1920, 1080)
        assertEquals(0f, whole.left, 1e-4f)
    }

    @Test fun onlyRacingFramesCutCorners() {
        assertEquals(2, FacecamFrame(FrameStyle.LIGHTS, corners = FrameCorners.GAMING).cut(Shape.RECTANGLE))
        assertEquals(0, FacecamFrame(FrameStyle.LIGHTS, corners = FrameCorners.GAMING).cut(Shape.CIRCLE))
        for (s in FrameStyle.entries.filter { !it.raced }) assertEquals(0, FacecamFrame(s, corners = FrameCorners.CUT).cut(Shape.RECTANGLE))
    }

    @Test fun readyLooks() {
        assertEquals(9, FrameLook.all.count { it.style == FrameStyle.LIGHTS }); assertEquals(9, FrameLook.all.count { it.style == FrameStyle.ENERGY })
        for (l in FrameLook.all) {
            val f = l.on(FacecamFrame(tagOn = true, tag = "Me", size = 2f, animated = false))
            assertTrue(l.isOn(f)); assertTrue(f.tagOn && f.tag == "Me" && f.size == 2f && !f.animated)
            assertEquals(1, FrameLook.all.count { it.isOn(f) })
            assertEquals(Shape.CIRCLE, FrameLook.shape(l, Shape.CIRCLE))
        }
    }

    @Test fun tunerStepsDownAndComesBack() {
        val t = BeautyTuner(weakPhone = false)
        assertFalse(t.light)
        repeat(2) { assertFalse(t.second(10, 30, false)) }
        assertTrue(t.second(10, 30, false)); assertTrue(t.light)
        repeat(59) { assertFalse(t.second(0, 30, false)) }
        assertTrue(t.second(0, 30, false)); assertFalse(t.light)
        assertTrue(t.second(0, 30, true)); assertTrue(t.light)
        repeat(119) { assertFalse(t.second(0, 30, false)) }   // waits longer the second time
        assertTrue(t.second(0, 30, false))
    }

    @Test fun weakPhoneStaysLight() {
        val t = BeautyTuner(weakPhone = true)
        repeat(2000) { t.second(0, 30, false) }
        assertTrue(t.light)
    }
}
