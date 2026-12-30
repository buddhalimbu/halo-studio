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

    /** Shape of what the crop shows, from a picture of shape [a]. */
    private fun shape(l: Layer, a: Float) = l.crop.width * a / l.crop.height

    @Test fun noGapsAndNothingStretched() {
        for (a in listOf(.75f, 4 / 3f, 1 / wide, wide)) for (format in FaceFormat.entries) for (move in listOf(-1f, 0f, 1f)) for (style in FullStyle.entries) {
            val l = FullFace.view(own, style, 1f, true, a, wide, FullLook(format, 1f, move), true).scene.layer("facecam")!!
            assertEquals("$a $format $style", l.box.width * wide / l.box.height, shape(l, a), .02f); assertEquals(1f, l.fillAmount, 0f)
            if (format.aspect != null && style != FullStyle.SCREEN) assertEquals(format.aspect!!, shape(l, a), .02f)
            assertTrue(l.crop.left >= 0f && l.crop.top >= -.0001f && l.crop.right <= 1.0001f && l.crop.bottom <= 1.0001f)
        }
        // fill 0 shows the chosen shape whole; Auto shows the whole camera picture
        assertEquals(1f, shape(FullFace.view(own, FullStyle.SCREEN, 1f, true, .75f, wide, FullLook(FaceFormat.SQUARE, 0f), true).scene.layer("facecam")!!, .75f), .01f)
        assertTrue(near(FullFace.view(own, FullStyle.SCREEN, 1f, true, .75f, wide, FullLook(fill = 0f), true).scene.layer("facecam")!!.crop, NRect.FULL))
        val up = FullFace.view(own, FullStyle.SCREEN, 1f, true, .75f, wide, FullLook(move = -1f), true).scene.layer("facecam")!!
        assertEquals(0f, up.crop.top, 0f)
    }

    /** A 4:3 camera must show the same in the corner as the 16:9 picture of 0.7.4. */
    @Test fun cornerShowsTheSameWith43() {
        for ((a, old) in listOf(.75f to 1 / wide, 4 / 3f to wide)) {
            val l = FullFace.normal(own, a).layer("facecam")!!; val mine = own.layer("facecam")!!
            assertEquals(shape(mine, old), shape(l, a), .001f)
            assertEquals(l.copy(crop = mine.crop), mine); assertEquals(own.layer("game"), FullFace.normal(own, a).layer("game"))
            val v = FullFace.view(FullFace.normal(own, a), FullStyle.SIDE, .0005f, true, a, wide, FullLook(), true).scene.layer("facecam")!!
            assertTrue(near(v.crop, l.crop)); assertTrue(near(v.box, mine.box))
        }
    }

    @Test fun bannerGoesAndComesBackToItsPlace() {
        val mine = own.layer("banner")!!
        for (move in BannerMove.entries) for (style in FullStyle.entries) {
            val before = own.copy(layers = own.layers.map { it.copy() })
            val s = FullShow(style, move, 0)
            fun at(t: Long) = FullFace.bar(FullFace.view(own, style, s.amount(t), move == BannerMove.TOP, wide, wide, fades = false).scene, s.bar(t)).layers
            assertEquals(1, at(0).count { it.sourceId == SourceIds.BANNER }); assertTrue(near(at(0).first { it.id == "banner" }.box, mine.box))
            if (move == BannerMove.TOP) assertEquals(mine, at(5000).first { it.id == "banner" }) else assertTrue(at(500).none { it.sourceId == SourceIds.BANNER })
            // going out it is above the facecam
            if (move != BannerMove.TOP) at(200).let { l -> assertTrue(l.indexOfFirst { it.id == "banner" } > l.indexOfFirst { it.id == "facecam" }) }
            s.close(5000)
            if (move != BannerMove.TOP) { assertTrue(at(5300).none { it.sourceId == SourceIds.BANNER }); assertTrue(!s.closed(5800)); assertTrue(at(5900).any { it.id == "banner" }) }
            for (t in 5330L..6130L step 20) for (l in at(t)) if (l.id == "banner" && move != BannerMove.SIDE) assertTrue("$move $t ${l.box}", l.box.top > .75f)
            assertTrue(s.closed(6140)); assertEquals(mine, at(6140).single { it.sourceId == SourceIds.BANNER })
            assertEquals(own.layers.map { it.id }, at(6140).map { it.id }); assertEquals(before, own)
        }
        // turned round halfway: no jump
        val s = FullShow(FullStyle.SCREEN, BannerMove.SLIDE, 0); val v = s.bar(200).v; s.close(200)
        assertEquals(v, s.bar(201).v, .01f); assertEquals(1f, s.bar(1400).v, 0f); assertTrue(!s.bar(1000).bounce)
        // no banner in the layout
        val none = own.copy(layers = own.layers.filter { it.id != "banner" }); assertSame(none, FullFace.bar(none, Bar(BannerMove.SLIDE, .5f, true, false)))
    }

    @Test fun opensAndClosesSmoothly() {
        val s = FullShow(FullStyle.SCREEN, BannerMove.TOP, 1000)
        assertEquals(0f, s.amount(1000), 0f); assertEquals(1f, s.amount(1700), 0f); assertEquals(1f, s.amount(99_000), 0f)
        s.close(99_000); s.close(99_300)
        assertEquals(1f, s.amount(99_000), 0f); assertTrue(!s.closed(99_600)); assertTrue(s.closed(99_700))
        val half = FullShow(FullStyle.SIDE, BannerMove.TOP, 0); half.close(350)
        assertEquals(.5f, half.amount(350), .01f); assertTrue(half.closed(701))
    }
}
