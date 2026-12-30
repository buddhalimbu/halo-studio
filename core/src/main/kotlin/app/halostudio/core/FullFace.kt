package app.halostudio.core

import kotlin.math.max
import kotlin.math.min

/** The ways the facecam can be big for a while. */
enum class FullStyle(val label: String) { SCREEN("Full screen"), FRAMED("Big with frame"), SIDE("Side by side") }

/** The facecam's shape while it is big; null = the app picks it. */
enum class FaceFormat(val label: String, val aspect: Float?) {
    AUTO("Auto", null), W16_9("16:9", 16f / 9f), W3_2("3:2", 1.5f), W4_3("4:3", 4f / 3f), SQUARE("1:1", 1f),
    T3_4("3:4", 0.75f), T2_3("2:3", 2f / 3f), T9_16("9:16", 9f / 16f)
}

/** What the banner does while the facecam is big. */
enum class BannerMove(val label: String) {
    TOP("Stay on top"), WIPE("Light wipe"), SLIDE("Slide"), FADE("Fade"), FLIP("Flip"), SIDE("Side slide")
}

/** The banner on its way: [v] 0 = hidden, 1 = in its place. [leaving] = the facecam is getting big. */
class Bar(val move: BannerMove, val v: Float, val leaving: Boolean, val bounce: Boolean)

/** [fill] 1 = no gaps, 0 = the whole picture. [move] -1..1: which part shows when the top and bottom are cut. */
data class FullLook(val format: FaceFormat = FaceFormat.AUTO, val fill: Float = 1f, val move: Float = 0f)

/**
 * The facecam big for a while. This only works out what to draw: the user's own layout goes in,
 * is never changed or saved, and is exactly what is drawn again afterwards.
 * The iPhone app has the same in FullFace.swift: change both together.
 */
object FullFace {
    const val MOVE_MS = 700L
    /** Seconds a full facecam can last. */
    val seconds = 5..300

    /** [soft] 0..1: how blurred and dark the layers in [softIds] are. */
    class View(val scene: Scene, val soft: Float, val softIds: Set<String>)

    /**
     * [m] 0 = the user's layout, 1 = full. [banner] = the banner stays on top.
     * [camAspect] and [canvas] = width / height of the upright facecam picture and of the stream.
     * [fades] = a banner that goes fades with the facecam; else [bar] moves it.
     * [wide] = the camera gives 4:3; [s] has been through [normal] then.
     */
    fun view(s: Scene, style: FullStyle, m: Float, banner: Boolean, camAspect: Float, canvas: Float,
             look: FullLook = FullLook(), wide: Boolean = false, fades: Boolean = true): View {
        val cam = s.layers.firstOrNull { it.sourceId == SourceIds.FACECAM }
        if (cam == null || m <= 0f) return View(s, 0f, emptySet())
        val t = min(1f, m)
        val bar = s.layers.firstOrNull { it.sourceId == SourceIds.BANNER && it.visible && it.opacity > 0f }
        val game = s.layers.firstOrNull { it.sourceId == SourceIds.GAME && it.visible && it.opacity > 0f }
        val a = if (camAspect > 0f) camAspect else 16f / 9f
        val room = free(if (banner) bar?.box else null)

        val natural = if (wide) (if (a >= 1f) 16f / 9f else 9f / 16f) else a
        val target = when (style) {
            FullStyle.SCREEN -> NRect.FULL
            FullStyle.FRAMED -> centred(room, look.format.aspect ?: natural.coerceIn(0.8f, 1.7f), canvas, 0.86f, 0.9f)
            FullStyle.SIDE -> centred(half(room, canvas, true), look.format.aspect ?: natural.coerceIn(0.8f, 1.45f), canvas, 0.93f, 0.9f)
        }
        // The picture's own shape goes over into the box's as "fill" goes up; at 1 nothing of the box stays empty.
        val box = target.width * canvas / target.height
        val from0 = look.format.aspect ?: a
        val g = look.fill.coerceIn(0f, 1f)
        val shown = if (from0 < box) from0 + (box - from0) * g else 1f / (1f / from0 + (1f / box - 1f / from0) * g)
        val fill = if (kotlin.math.abs(shown / box - 1f) < 0.01f) 1f else 0f
        val side = min(cam.box.width * canvas, cam.box.height) / min(1f, canvas) * 1080f   // the box's short side, as corner radii are measured
        val round = when (cam.shape) { Shape.RECTANGLE -> 0f; Shape.ROUNDED -> min(cam.cornerRadius, side / 2f); Shape.CIRCLE -> side / 2f }
        val wantRound = if (style == FullStyle.SCREEN) 0f else 40f
        val big = cam.copy(
            box = mix(cam.box, target, t), opacity = mix(cam.opacity, 1f, t),
            crop = mix(cam.crop, part(shown, a, look.move), t), zoom = mix(cam.zoom, 1f, t),
            fit = FitMode.FIT, blurBars = true, fillAmount = mix(if (cam.fit == FitMode.FIT) cam.fillAmount else 1f, fill, t),
            shape = if (round == 0f && wantRound == 0f) Shape.RECTANGLE else Shape.ROUNDED, cornerRadius = mix(round, wantRound, t),
            borderWidth = if (style == FullStyle.SCREEN) cam.borderWidth * (1f - t) else cam.borderWidth,
            // A frame grows with the facecam; around a big one it would be very thick.
            frame = cam.frame.copy(size = mix(cam.frame.size, max(FacecamFrame.MIN, cam.frame.size * 0.6f), t)),
        )

        val l = s.layers.toMutableList()
        val gone = if (banner) null else bar
        if (gone != null && fades) l[l.indexOf(gone)] = gone.copy(opacity = gone.opacity * (1f - t))
        // The facecam comes above the game, and above the banner's place when that one goes.
        val from = l.indexOf(cam)
        l.removeAt(from)
        l.add(max(from, l.indexOfFirst { it.id == game?.id } + 1).coerceIn(0, l.size), big)
        if (style == FullStyle.SCREEN && banner && bar != null && l.indexOf(bar) < l.indexOf(big)) { l.remove(bar); l.add(l.indexOf(big) + 1, bar) }

        if (style == FullStyle.SCREEN || game == null) return View(s.copy(layers = l), 0f, emptySet())
        if (style == FullStyle.FRAMED) return View(s.copy(layers = l), t, setOf(game.id))
        // The game shrinks into its half as it is; a blurred copy fills the rest.
        val shape = game.box.width * canvas / game.box.height
        val spot = centred(half(room, canvas, false), shape, canvas, 0.93f, 0.9f)
        val small = game.copy(id = game.id + "-small", box = mix(game.box, spot, t),
            shape = if (game.shape == Shape.RECTANGLE) Shape.ROUNDED else game.shape,
            cornerRadius = mix(if (game.shape == Shape.ROUNDED) game.cornerRadius else 0f, 30f, t))
        l.add(l.indexOfFirst { it.id == game.id } + 1, small)
        return View(s.copy(layers = l), t, setOf(game.id))
    }

    /**
     * The banner of [s] on its way out or back. Its place and size in the user's layout stay; only what is drawn moves.
     * Light wipe and flip are drawn by the compositor, which gets the banner's layer as it is.
     */
    fun bar(s: Scene, b: Bar): Scene {
        if (b.move == BannerMove.TOP || (b.v >= 1f && !b.leaving)) return s
        val i = s.layers.indexOfFirst { it.sourceId == SourceIds.BANNER && it.visible && it.opacity > 0f }
        if (i < 0) return s
        val bar = s.layers[i]
        val l = s.layers.toMutableList()
        l.removeAt(i)
        if (b.v <= 0f) return s.copy(layers = l)
        val e = if (b.bounce) back(b.v) else ease(b.v)
        val low = (bar.box.top + bar.box.bottom) / 2f > 0.5f
        val moved = when (b.move) {
            BannerMove.SLIDE -> { val d = (1f - e) * (if (low) 1f - bar.box.top else -bar.box.bottom); bar.copy(box = NRect(bar.box.left, bar.box.top + d, bar.box.right, bar.box.bottom + d)) }
            BannerMove.SIDE -> { val d = -(1f - e) * bar.box.right; bar.copy(box = NRect(bar.box.left + d, bar.box.top, bar.box.right + d, bar.box.bottom)) }
            BannerMove.FADE -> bar.copy(opacity = bar.opacity * ease(b.v))
            else -> bar
        }
        // Going out it is above the facecam, or the growing facecam would cover it before anyone sees it go.
        val cam = l.indexOfFirst { it.sourceId == SourceIds.FACECAM }
        val at = if (b.leaving) max(i, cam + 1) else i
        l.add(at, moved)
        // A bounce goes a little past the place; the banner itself fills the gap behind it.
        if (e > 1f && moved.box != bar.box) l.add(at, bar.copy(id = bar.id + "-behind"))
        return s.copy(layers = l)
    }

    fun ease(v: Float): Float { val u = v.coerceIn(0f, 1f); return u * u * u * (u * (6f * u - 15f) + 10f) }
    private fun back(v: Float): Float { val u = v.coerceIn(0f, 1f) - 1f; return 1f + 2.25f * u * u * u + 1.25f * u * u }

    /** The largest part of shape [e] of a picture of shape [a]. */
    private fun part(e: Float, a: Float, move: Float): NRect {
        if (e <= a) { val w = e / a; return NRect((1f - w) / 2f, 0f, (1f + w) / 2f, 1f) }
        val h = a / e; val y = (1f - h) * (0.5f + 0.5f * move.coerceIn(-1f, 1f))
        return NRect(0f, y, 1f, y + h)
    }

    /**
     * The camera gives 4:3, which shows more at the sides of an upright phone. The user's layout keeps using the 16:9
     * middle of it, so it looks as it always did. [camAspect] = the upright picture's width / height.
     */
    fun normal(s: Scene, camAspect: Float): Scene {
        val b = if (camAspect < 1f) NRect(0.125f, 0f, 0.875f, 1f) else NRect(0f, 0.125f, 1f, 0.875f)
        return s.copy(layers = s.layers.map { l ->
            if (l.sourceId != SourceIds.FACECAM) l else l.copy(crop = NRect(b.left + l.crop.left * b.width, b.top + l.crop.top * b.height,
                b.left + l.crop.right * b.width, b.top + l.crop.bottom * b.height))
        })
    }

    /** The part of the canvas above or below a wide banner. */
    private fun free(bar: NRect?): NRect {
        if (bar == null || bar.width < 0.6f || bar.height > 0.4f) return NRect.FULL
        return if ((bar.top + bar.bottom) / 2f > 0.5f) NRect(0f, 0f, 1f, min(1f, bar.top)) else NRect(0f, max(0f, bar.bottom), 1f, 1f)
    }

    /** Left and right on a wide canvas, top and bottom on a tall one. */
    private fun half(r: NRect, canvas: Float, first: Boolean): NRect {
        val x = (r.left + r.right) / 2f; val y = (r.top + r.bottom) / 2f
        return if (canvas >= 1f) (if (first) r.copy(right = x) else r.copy(left = x)) else (if (first) r.copy(bottom = y) else r.copy(top = y))
    }

    /** The largest box of shape [a] in the middle of [r], leaving some space around it. */
    private fun centred(r: NRect, a: Float, canvas: Float, w: Float, h: Float): NRect {
        val bw = min(r.width * w, r.height * h * a / canvas)
        val bh = bw * canvas / a
        val x = (r.left + r.right) / 2f; val y = (r.top + r.bottom) / 2f
        return NRect(x - bw / 2f, y - bh / 2f, x + bw / 2f, y + bh / 2f)
    }

    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun mix(a: NRect, b: NRect, t: Float) = NRect(mix(a.left, b.left, t), mix(a.top, b.top, t), mix(a.right, b.right, t), mix(a.bottom, b.bottom, t))
}

/** Where a full facecam is on its way: opens and closes smoothly, also when it's turned round halfway. Times in ms. */
class FullShow(val style: FullStyle, val move: BannerMove, private val since: Long) {
    private var closing = -1L
    private var from = 1f
    private var barFrom = 0f

    private fun linear(now: Long): Float =
        if (closing < 0) ((now - since).toFloat() / FullFace.MOVE_MS).coerceIn(0f, 1f)
        else (from - (now - closing).toFloat() / FullFace.MOVE_MS).coerceIn(0f, 1f)

    /** The banner is gone before the facecam is full, and comes back while the facecam reaches its corner. */
    private fun barLinear(now: Long): Float =
        if (closing < 0) 1f - ((now - since) / BAR_OUT_MS).coerceIn(0f, 1f)
        else max(barFrom, ((now - closing - BAR_WAIT_MS) / BAR_IN_MS).coerceIn(0f, 1f))

    @Synchronized fun close(now: Long) { if (closing < 0) { from = linear(now); barFrom = barLinear(now); closing = now } }
    @Synchronized fun closed(now: Long) = closing >= 0 && linear(now) <= 0f && (move == BannerMove.TOP || barLinear(now) >= 1f)
    /** 0..1, eased at both ends. */
    @Synchronized fun amount(now: Long): Float = FullFace.ease(linear(now))
    @Synchronized fun bar(now: Long) = Bar(move, barLinear(now), closing < 0, closing >= 0 && barFrom <= 0f)

    private companion object { const val BAR_OUT_MS = 450f; const val BAR_WAIT_MS = 330f; const val BAR_IN_MS = 800f }
}
