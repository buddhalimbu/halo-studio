package app.halostudio.core

import kotlin.math.max
import kotlin.math.min

/** The ways the facecam can be big for a while. */
enum class FullStyle(val label: String) { SCREEN("Full screen"), FRAMED("Big with frame"), SIDE("Side by side") }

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
     */
    fun view(s: Scene, style: FullStyle, m: Float, banner: Boolean, camAspect: Float, canvas: Float): View {
        val cam = s.layers.firstOrNull { it.sourceId == SourceIds.FACECAM }
        if (cam == null || m <= 0f) return View(s, 0f, emptySet())
        val t = min(1f, m)
        val bar = s.layers.firstOrNull { it.sourceId == SourceIds.BANNER && it.visible && it.opacity > 0f }
        val game = s.layers.firstOrNull { it.sourceId == SourceIds.GAME && it.visible && it.opacity > 0f }
        val a = if (camAspect > 0f) camAspect else 16f / 9f
        val room = free(if (banner) bar?.box else null)

        val target = when (style) {
            FullStyle.SCREEN -> NRect.FULL
            FullStyle.FRAMED -> centred(room, a.coerceIn(0.8f, 1.7f), canvas, 0.86f, 0.9f)
            FullStyle.SIDE -> centred(half(room, canvas, true), a.coerceIn(0.8f, 1.45f), canvas, 0.93f, 0.9f)
        }
        // A picture of another shape than the box is shown partly whole, with blurred sides, so the face isn't cut to pieces.
        val box = target.width * canvas / target.height
        val fill = if (min(a, box) / max(a, box) < 0.6f) 0.45f else 1f
        val side = min(cam.box.width * canvas, cam.box.height) / min(1f, canvas) * 1080f   // the box's short side, as corner radii are measured
        val round = when (cam.shape) { Shape.RECTANGLE -> 0f; Shape.ROUNDED -> min(cam.cornerRadius, side / 2f); Shape.CIRCLE -> side / 2f }
        val wantRound = if (style == FullStyle.SCREEN) 0f else 40f
        val big = cam.copy(
            box = mix(cam.box, target, t), opacity = mix(cam.opacity, 1f, t),
            crop = mix(cam.crop, NRect.FULL, t), zoom = mix(cam.zoom, 1f, t),
            fit = FitMode.FIT, blurBars = true, fillAmount = mix(if (cam.fit == FitMode.FIT) cam.fillAmount else 1f, fill, t),
            shape = if (round == 0f && wantRound == 0f) Shape.RECTANGLE else Shape.ROUNDED, cornerRadius = mix(round, wantRound, t),
            borderWidth = if (style == FullStyle.SCREEN) cam.borderWidth * (1f - t) else cam.borderWidth,
            // A frame grows with the facecam; around a big one it would be very thick.
            frame = cam.frame.copy(size = mix(cam.frame.size, max(FacecamFrame.MIN, cam.frame.size * 0.6f), t)),
        )

        val l = s.layers.toMutableList()
        val gone = if (banner) null else bar
        if (gone != null) l[l.indexOf(gone)] = gone.copy(opacity = gone.opacity * (1f - t))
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
class FullShow(val style: FullStyle, val banner: Boolean, private val since: Long) {
    private var closing = -1L
    private var from = 1f

    private fun linear(now: Long): Float =
        if (closing < 0) ((now - since).toFloat() / FullFace.MOVE_MS).coerceIn(0f, 1f)
        else (from - (now - closing).toFloat() / FullFace.MOVE_MS).coerceIn(0f, 1f)

    @Synchronized fun close(now: Long) { if (closing < 0) { from = linear(now); closing = now } }
    @Synchronized fun closed(now: Long) = closing >= 0 && linear(now) <= 0f
    /** 0..1, eased at both ends. */
    @Synchronized fun amount(now: Long): Float { val v = linear(now); return v * v * v * (v * (6f * v - 15f) + 10f) }
}
