package app.halostudio.core

/** Ready-made facecam frames. The numbers are what the frame shader reads. */
enum class FrameStyle(val label: String, val code: Int, val moves: Boolean = false, val tinted: Boolean = false) {
    NONE("None", 0),
    NEON("Neon glow", 1, moves = true, tinted = true),
    GRADIENT("Gradient", 2, moves = true),
    GAMING("Gaming corners", 3, moves = true, tinted = true),
    GOLD("Gold", 4, moves = true),
    MINIMAL("Minimal", 5, tinted = true),
    NEPALI("Nepali style", 6),
    /** The user's own PNG, stretched over the facecam. */
    CUSTOM("My PNG", 7),
    /** Two lights that race round the outline, with a net of moving dots. */
    LIGHTS("Neon lights", 8, moves = true),
    ENERGY("Energy", 9, moves = true),
    NEPAL("Nepal Pride", 10, moves = true),
    DRAGON("Jade Dragon", 11, moves = true);

    /** The user picks two colours and the corners. */
    val raced get() = this == LIGHTS || this == ENERGY
    /** Shines well outside the facecam's box. */
    val wide get() = code >= 8
}

/** How a racing frame, and the facecam's picture with it, is cut at the corners. The numbers are what the shaders read. */
enum class FrameCorners(val label: String, val code: Int) { OWN("Facecam's shape", 0), CUT("Cut corners", 1), GAMING("Gaming", 2), SLANT("Two cut corners", 3) }

/** A frame drawn as part of the facecam: it always has the facecam's place, size and shape. */
data class FacecamFrame(
    val style: FrameStyle = FrameStyle.NONE,
    val color: Int = 0xFF25D9FF.toInt(),
    /** 1 = normal thickness. The thickness also follows the facecam's size. */
    val size: Float = 1f,
    val animated: Boolean = true,
    val tagOn: Boolean = false,
    val tag: String = "",
    /** The second light of the racing frames. */
    val color2: Int = 0xFF1450FF.toInt(),
    val rainbow: Boolean = false,
    val corners: FrameCorners = FrameCorners.OWN,
    /** The moving dots, or the sparks that fly off. */
    val dots: Boolean = true,
) {
    val showsTag get() = tagOn && tag.isNotBlank()
    val isNone get() = style == FrameStyle.NONE && !showsTag

    /** Which corners are cut off a facecam of this shape; a round one stays round. */
    fun cut(shape: Shape) = if (style.raced && shape != Shape.CIRCLE) corners.code else 0

    /** One drawing unit in pixels: the frames were drawn around a facecam 292 units high. */
    fun unit(w: Float, h: Float) = when (style) {
        FrameStyle.NEPAL -> minOf(minOf(w, h) / 292f, w / 430f) * size.coerceIn(0.6f, 1.5f)
        FrameStyle.DRAGON -> minOf(w, h) / 292f * size.coerceIn(0.6f, 1.5f)
        else -> minOf(w, h) / 292f * size.coerceIn(0.4f, 2.5f)
    }

    /** Room the frame needs outside the box, in units: sides, top, bottom. */
    private val room get() = when (style) {
        FrameStyle.NEPAL -> Triple(96f, 72f, 62f)
        FrameStyle.DRAGON -> Triple(58f, 58f, 58f)
        FrameStyle.LIGHTS, FrameStyle.ENERGY -> Triple(46f, 46f, 46f)
        else -> Triple(6f, 6f, 6f)
    }

    /** [box] moved in from the edges of a [canvasW] x [canvasH] canvas, so nothing of the frame is cut off. */
    fun movedIn(box: NRect, canvasW: Int, canvasH: Int): NRect {
        val u = unit(box.width * canvasW, box.height * canvasH)
        val (side, top, bottom) = room
        fun shift(lo: Float, hi: Float, a: Float, b: Float) = when {
            hi - lo + a + b >= 1f -> (a + 1f - b) / 2 - (lo + hi) / 2
            lo < a -> a - lo
            hi > 1f - b -> 1f - b - hi
            else -> 0f
        }
        val dx = shift(box.left, box.right, side * u / canvasW, side * u / canvasW)
        val dy = shift(box.top, box.bottom, top * u / canvasH, bottom * u / canvasH)
        return NRect(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy)
    }
}

/** A ready-made mix of colours and corners for the racing frames. */
class FrameLook(val label: String, val style: FrameStyle, private val one: Long, private val two: Long,
                private val corners: FrameCorners = FrameCorners.OWN, private val rainbow: Boolean = false, val shape: Shape? = null) {
    fun on(f: FacecamFrame) = f.copy(style = style, color = one.toInt(), color2 = two.toInt(), corners = corners, rainbow = rainbow)
    fun isOn(f: FacecamFrame) = on(f) == f

    companion object {
        private val L = FrameStyle.LIGHTS
        private val E = FrameStyle.ENERGY
        val all = listOf(
            FrameLook("Blue", L, 0xFF1450FF, 0xFF1450FF),
            FrameLook("Red", L, 0xFFFF1420, 0xFFFF1420),
            FrameLook("Nepal", L, 0xFFFF1432, 0xFF1E4BFF, FrameCorners.CUT),
            FrameLook("Purple", L, 0xFF8C28FF, 0xFF8C28FF, shape = Shape.ROUNDED),
            FrameLook("Green Gamer", L, 0xFF1EFF3C, 0xFF1EFF3C, FrameCorners.GAMING),
            FrameLook("Gold", L, 0xFFFF9614, 0xFFFF9614, FrameCorners.CUT),
            FrameLook("Rainbow", L, 0xFFFF1432, 0xFF1E4BFF, rainbow = true, shape = Shape.ROUNDED),
            FrameLook("Pink x Aqua", L, 0xFFFF1E96, 0xFF14D2FF, FrameCorners.GAMING),
            FrameLook("Circle", L, 0xFF1450FF, 0xFFA01EFF, shape = Shape.CIRCLE),
            FrameLook("Pink x Aqua", E, 0xFFFF1464, 0xFF14E6DC),
            FrameLook("Fire x Ice", E, 0xFFFF5A0A, 0xFF1E8CFF, shape = Shape.ROUNDED),
            FrameLook("Nepal", E, 0xFFFF1432, 0xFF2350FF, FrameCorners.CUT),
            FrameLook("Violet Storm", E, 0xFFA032FF, 0xFF28D2FF, FrameCorners.GAMING),
            FrameLook("Toxic x Purple", E, 0xFF5AFF14, 0xFFB428FF, FrameCorners.SLANT),
            FrameLook("RGB Flow", E, 0xFFFF1464, 0xFF14E6DC, rainbow = true, shape = Shape.ROUNDED),
            FrameLook("Gold", E, 0xFFFFAA1E, 0xFFFF4614, FrameCorners.CUT),
            FrameLook("Blood Moon", E, 0xFFFF0F28, 0xFFFF5A78, FrameCorners.GAMING),
            FrameLook("Circle", E, 0xFFFF28B4, 0xFF28B4FF, shape = Shape.CIRCLE),
        )

        /** The facecam's shape after picking a look: only the circle looks make it round, and a shape the user chose is kept otherwise. */
        fun shape(look: FrameLook, now: Shape) = when {
            look.shape == Shape.CIRCLE -> Shape.CIRCLE
            look.shape == Shape.ROUNDED && now == Shape.RECTANGLE -> Shape.ROUNDED
            else -> now
        }
    }
}

/** Face effects for the facecam, 0..1 each. They follow the face. All 0 = off, and then nothing extra runs. */
data class Beauty(
    val smooth: Float = 0f,
    /** Softer lines, dark circles and spots, and an even skin tone. */
    val young: Float = 0f,
    val glow: Float = 0f,
    val eyes: Float = 0f,
    val teeth: Float = 0f,
    val slim: Float = 0f,
    val jaw: Float = 0f,
    val bigEyes: Float = 0f,
) {
    val isNone get() = this == NONE

    companion object {
        val NONE = Beauty()
        val presets = listOf(
            "Off" to NONE,
            "Natural" to Beauty(smooth = 0.35f, young = 0.15f, eyes = 0.1f),
            "Smooth" to Beauty(smooth = 0.8f, young = 0.3f, glow = 0.1f, eyes = 0.2f, teeth = 0.2f),
            "Young" to Beauty(smooth = 0.8f, young = 1f, glow = 0.2f, eyes = 0.6f, teeth = 0.6f, slim = 0.15f, jaw = 0.1f, bigEyes = 0.1f),
            "Glow" to Beauty(smooth = 0.8f, young = 0.8f, glow = 1f, eyes = 0.6f, teeth = 0.6f, slim = 0.15f, jaw = 0.1f, bigEyes = 0.1f),
        )
    }
}

/**
 * Where the face is, in pixels of the picture it was found in ([w] x [h], upright, top-left origin).
 * Eye 0 is the one on the left of the picture.
 */
data class FaceMap(
    val w: Float, val h: Float,
    val eye0X: Float, val eye0Y: Float, val eye1X: Float, val eye1Y: Float,
    /** Half the width of one eye. */
    val eyeR: Float,
    val mouthX: Float, val mouthY: Float,
    /** Half the mouth's width, and half the opening between the lips. */
    val mouthW: Float, val mouthOpen: Float,
    val faceX: Float, val faceY: Float,
    /** Half the face's width and height. */
    val faceW: Float, val faceH: Float,
    /** Average skin colour on the cheeks, 0..1. */
    val r: Float, val g: Float, val b: Float,
) {
    private fun mixed(o: FaceMap, k: Float): FaceMap {
        fun m(a: Float, b: Float) = a + (b - a) * k
        return FaceMap(w, h, m(o.eye0X, eye0X), m(o.eye0Y, eye0Y), m(o.eye1X, eye1X), m(o.eye1Y, eye1Y), m(o.eyeR, eyeR),
            m(o.mouthX, mouthX), m(o.mouthY, mouthY), m(o.mouthW, mouthW), m(o.mouthOpen, mouthOpen),
            m(o.faceX, faceX), m(o.faceY, faceY), m(o.faceW, faceW), m(o.faceH, faceH), m(o.r, r), m(o.g, g), m(o.b, b))
    }

    /** Steady while the head is still, quick when it moves. */
    fun after(before: FaceMap?): FaceMap {
        if (before == null || before.w != w || before.h != h) return this
        val moved = maxOf(kotlin.math.abs(faceX - before.faceX), kotlin.math.abs(faceY - before.faceY),
            kotlin.math.abs(eye0Y - before.eye0Y), kotlin.math.abs(eye1Y - before.eye1Y)) / maxOf(1f, eyeR)
        if (moved > 4f) return this
        return mixed(before, (0.35f + moved).coerceAtMost(1f))
    }

    /**
     * The same face in the camera's stored picture of [sw] x [sh], for a facecam turned clockwise by
     * [turn] degrees. Same turning as the layer shader.
     */
    fun stored(turn: Int, sw: Float, sh: Float): FaceMap {
        val t = ((turn / 90) % 4 + 4) % 4
        val k = (if (t % 2 == 0) sw else sh) / w
        fun px(x: Float, y: Float) = when (t) { 0 -> x * k; 1 -> y * k; 2 -> sw - x * k; else -> sw - y * k }
        fun py(x: Float, y: Float) = when (t) { 0 -> y * k; 1 -> sh - x * k; 2 -> sh - y * k; else -> x * k }
        return copy(w = sw, h = sh,
            eye0X = px(eye0X, eye0Y), eye0Y = py(eye0X, eye0Y), eye1X = px(eye1X, eye1Y), eye1Y = py(eye1X, eye1Y), eyeR = eyeR * k,
            mouthX = px(mouthX, mouthY), mouthY = py(mouthX, mouthY), mouthW = mouthW * k, mouthOpen = mouthOpen * k,
            faceX = px(faceX, faceY), faceY = py(faceX, faceY), faceW = faceW * k, faceH = faceH * k)
    }

    companion object {
        /** Builds the map from outline points (x, y, x, y...). null when they don't form a usable face. */
        fun from(w: Int, h: Int, oval: FloatArray, eyeA: FloatArray, eyeB: FloatArray, lipsOuter: FloatArray, lipsInner: FloatArray,
                 colour: (Float, Float) -> Int): FaceMap? {
            if (oval.size < 12 || eyeA.size < 6 || eyeB.size < 6 || lipsOuter.size < 6) return null
            fun mid(p: FloatArray): Pair<Float, Float> {
                var x = 0f; var y = 0f
                for (i in p.indices step 2) { x += p[i]; y += p[i + 1] }
                return x * 2 / p.size to y * 2 / p.size
            }
            val m = mid(lipsOuter)
            var a = mid(eyeA); var b = mid(eyeB); var pa = eyeA; var pb = eyeB
            // eye 0 to eye 1 must run so that the mouth is on the "down" side
            if ((b.first - a.first) * (m.second - a.second) - (b.second - a.second) * (m.first - a.first) < 0) {
                a = b.also { b = a }; pa = pb.also { pb = pa }
            }
            val d = kotlin.math.hypot(b.first - a.first, b.second - a.second)
            if (d < 8f) return null
            val ux = (b.first - a.first) / d; val uy = (b.second - a.second) / d
            fun span(p: FloatArray, ax: Float, ay: Float): Pair<Float, Float> {
                var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
                for (i in p.indices step 2) { val v = p[i] * ax + p[i + 1] * ay; if (v < lo) lo = v; if (v > hi) hi = v }
                return lo to hi
            }
            val sx = span(oval, ux, uy); val sy = span(oval, -uy, ux)
            val cx = (sx.first + sx.second) / 2; val cy = (sy.first + sy.second) / 2
            val eyeR = (span(pa, ux, uy).let { it.second - it.first } + span(pb, ux, uy).let { it.second - it.first }) / 4
            val open = if (lipsInner.size >= 6) span(lipsInner, -uy, ux).let { (it.second - it.first) / 2 } else 0f
            var r = 0f; var g = 0f; var bl = 0f; var n = 0
            for (e in listOf(a, b)) for (dx in -1..1) for (dy in -1..1) {
                val s = eyeR * 0.35f
                val x = e.first - uy * eyeR * 2.1f + (ux * dx - uy * dy) * s; val y = e.second + ux * eyeR * 2.1f + (uy * dx + ux * dy) * s
                if (x < 0 || y < 0 || x > w - 1 || y > h - 1) continue
                val c = colour(x, y)
                r += (c shr 16 and 255) / 255f; g += (c shr 8 and 255) / 255f; bl += (c and 255) / 255f; n++
            }
            if (n == 0) return null
            return FaceMap(w.toFloat(), h.toFloat(), a.first, a.second, b.first, b.second, eyeR, m.first, m.second,
                span(lipsOuter, ux, uy).let { (it.second - it.first) / 2 }, open,
                cx * ux - cy * uy, cx * uy + cy * ux, (sx.second - sx.first) / 2, (sy.second - sy.first) / 2, r / n, g / n, bl / n)
        }
    }
}

/** Finds the face in a small upright picture of the facecam. */
interface FaceFinder {
    /** [done] gets null when there is no face. Call it exactly once, from any thread; the picture is used again after that. */
    fun find(picture: android.graphics.Bitmap, done: (FaceMap?) -> Unit)
}

/**
 * Chooses between the full and the light face effect, once a second. A slow or hot phone gets the
 * light one, so the stream never pays for it; the full one comes back after a calm minute, and
 * later each time it had to step down again.
 */
class BeautyTuner(weakPhone: Boolean) {
    var light = weakPhone; private set
    private val canBeFull = !weakPhone
    private var busy = 0
    private var calm = 0
    private var wait = 60

    /** [late] = frames missed in the last second. True when [light] changed. */
    fun second(late: Int, fps: Int, hot: Boolean): Boolean {
        val struggling = hot || late * 10 > fps
        busy = if (struggling) busy + 1 else 0
        calm = if (struggling || late > 0) 0 else calm + 1
        if (!light && (hot || busy >= 3)) { light = true; busy = 0; calm = 0; return true }
        if (light && canBeFull && calm >= wait) { light = false; wait = (wait * 2).coerceAtMost(960); calm = 0; return true }
        return false
    }
}
