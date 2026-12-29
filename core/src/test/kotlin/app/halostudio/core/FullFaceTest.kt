package app.halostudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FullFaceTest {
    private val wide = 16f / 9f
    /** The user's own kind of layout: locked game, round-cornered cam with a frame above a banner. */
    private val own = Scene("saved-1", "Mine", Orientation.LANDSCAPE, listOf(
        Layer("game", "Game", LayerKind.VIDEO, SourceIds.GAME, NRect(0f, 0f, 1f, .81f), FitMode.FIT, locked = true, fillAmount = .3f, autoTrim = true),
        Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(0f, .8148f, 1f, 1f), FitMode.FIT, locked = true, blurBars = false),
        Layer("text", "Text", LayerKind.TEXT, "text", NRect(0f, 0f, .2f, .1f)),
        Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(.02f, .53f, .2f, .84f), shape = Shape.ROUNDED, locked = true, zoom = 1.4f,
            crop = NRect(.1f, 0f, .9f, 1f), frame = FacecamFrame(style = FrameStyle.F1, size = 1.2f))))
    private fun near(a: NRect, b: NRect) = listOf(a.left - b.left, a.top - b.top, a.right - b.right, a.bottom - b.bottom).all { abs(it) < .002f }

    @Test fun ownLayoutIsNeverTouched() {
        val before = own.copy(layers = own.layers.map { it.copy() })
        for (style in FullStyle.entries) for (banner in listOf(true, false)) for (i in 0..20) FullFace.view(own, style, i / 20f, banner, wide, wide)
        assertEquals(before, own)
        for (style in FullStyle.entries) assertSame(own, FullFace.view(own, style, 0f, true, wide, wide).scene)
    }

    @Test fun startsAndEndsAtTheCorner() {
        for (style in FullStyle.entries) for (s in listOf(own) + Presets.all) {
            val canvas = if (s.orientation == Orientation.LANDSCAPE) wide else 1 / wide
            val v = FullFace.view(s, style, .0005f, true, .5625f, canvas).scene
            val cam = v.layers.first { it.sourceId == SourceIds.FACECAM }; val mine = s.layers.first { it.sourceId == SourceIds.FACECAM }
            assertTrue(near(cam.box, mine.box)); assertEquals(mine.zoom, cam.zoom, .001f); assertEquals(mine.frame.size, cam.frame.size, .001f)
            v.layers.firstOrNull { it.id == "game-small" }?.let { assertTrue(near(it.box, s.layer("game")!!.box)) }
        }
    }

    @Test fun bigBoxesFit() {
        val a = FullFace.view(own, FullStyle.SCREEN, 1f, true, wide, wide).scene
        assertEquals(listOf("game", "text", "facecam", "banner"), a.layers.map { it.id })
        assertEquals(NRect.FULL, a.layer("facecam")!!.box); assertEquals(0f, a.layer("facecam")!!.cornerRadius, 0f); assertEquals(1f, a.layer("facecam")!!.fillAmount, 0f)
        val gone = FullFace.view(own, FullStyle.SCREEN, 1f, false, wide, wide).scene
        assertEquals(0f, gone.layer("banner")!!.opacity, 0f)
        // an upright camera isn't blown up to the whole width
        assertTrue(FullFace.view(own, FullStyle.SCREEN, 1f, true, 1 / wide, wide).scene.layer("facecam")!!.fillAmount < .6f)
        for (s in Presets.all + own) for (cam in listOf(wide, 1 / wide, 0f)) {
            val canvas = if (s.orientation == Orientation.LANDSCAPE) wide else 1 / wide
            for (style in listOf(FullStyle.FRAMED, FullStyle.SIDE)) {
                val v = FullFace.view(s, style, 1f, true, cam, canvas); val f = v.scene.layers.first { it.sourceId == SourceIds.FACECAM }.box
                assertTrue("${s.id} $style $f", f.left >= 0f && f.top >= 0f && f.right <= 1f && f.bottom <= 1f && f.width > .25f)
                s.layers.firstOrNull { it.sourceId == SourceIds.BANNER && it.visible && it.box.width > .9f }?.let { b -> assertTrue(f.bottom <= b.box.top || f.top >= b.box.bottom) }
                if (style == FullStyle.SIDE) { val g = v.scene.layer("game-small")!!.box; assertTrue("$f $g", g.left >= f.right || g.top >= f.bottom); assertTrue(g.right <= 1f && g.bottom <= 1f) }
            }
        }
    }

    @Test fun opensAndClosesSmoothly() {
        val s = FullShow(FullStyle.SCREEN, true, 1000)
        assertEquals(0f, s.amount(1000), 0f); assertEquals(1f, s.amount(1700), 0f); assertEquals(1f, s.amount(99_000), 0f)
        s.close(99_000); s.close(99_300)
        assertEquals(1f, s.amount(99_000), 0f); assertTrue(!s.closed(99_600)); assertTrue(s.closed(99_700))
        val half = FullShow(FullStyle.SIDE, true, 0); half.close(350)
        assertEquals(.5f, half.amount(350), .01f); assertTrue(half.closed(701))
    }
}
