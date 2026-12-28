package app.halostudio.core

/** The frame lists the user picks from. */
enum class FrameGroup(val label: String) { LINES("Moving lines"), WHITE("White"), SOFT("Soft white glow") }

/** The facecam frames. Every one is drawn by the same small shader; see [LinePlan]. */
enum class FrameStyle(
    val label: String, val group: FrameGroup? = null,
    /** The user can give it another colour. */
    val tinted: Boolean = true,
    /** Made for a round facecam. */
    val round: Boolean = false,
    /** How far it reaches outside the facecam, in frame units. */
    val room: Float = 0f,
) {
    NONE("None", tinted = false),
    F1("Moving Dashes", FrameGroup.LINES, room = 16f),
    F2("Snake Line", FrameGroup.LINES, room = 16f),
    F3("Two Colour Chase", FrameGroup.LINES, tinted = false, room = 16f),
    F4("Candy Stripes", FrameGroup.LINES, room = 21f),
    F5("Running Dots", FrameGroup.LINES, tinted = false, room = 21f),
    F6("Arrows", FrameGroup.LINES, room = 22f),
    F7("Dhaka Border", FrameGroup.LINES, tinted = false, room = 28f),
    F8("Film Strip", FrameGroup.LINES, tinted = false, room = 26f),
    F9("Circle Dashes", FrameGroup.LINES, tinted = false, round = true, room = 28f),
    F10("Fading Tail", FrameGroup.LINES, room = 16f),
    F11("Four Runners", FrameGroup.LINES, tinted = false, room = 16f),
    F12("Corner Walk", FrameGroup.LINES, room = 16f),
    F13("Double Line", FrameGroup.LINES, room = 20f),
    F14("Draw and Erase", FrameGroup.LINES, room = 16f),
    F15("Dash and Dot", FrameGroup.LINES, room = 16f),
    F16("Three Colour Chase", FrameGroup.LINES, tinted = false, room = 16f),
    F17("Stretch Line", FrameGroup.LINES, room = 16f),
    F18("Circle Snake", FrameGroup.LINES, round = true, room = 23f),
    G1("White Runner", FrameGroup.SOFT, room = 44f),
    G2("White Breathing", FrameGroup.SOFT, room = 44f),
    G3("White Dashes", FrameGroup.SOFT, room = 44f),
    G4("White Double", FrameGroup.SOFT, room = 44f),
    G5("White Draw and Erase", FrameGroup.SOFT, room = 44f),
    G6("White Corner Walk", FrameGroup.SOFT, room = 44f),
    G7("Warm White", FrameGroup.SOFT, room = 44f),
    G8("Ice White", FrameGroup.SOFT, room = 44f),
    G9("White Circle", FrameGroup.SOFT, round = true, room = 44f),
    H1("White Tail", FrameGroup.WHITE, room = 16f),
    H2("White Snake", FrameGroup.WHITE, room = 16f),
    H3("Small Dashes", FrameGroup.WHITE, room = 16f),
    H4("Double Line", FrameGroup.WHITE, room = 20f),
    H5("White Dots", FrameGroup.WHITE, room = 16f),
    H6("Corner Walk", FrameGroup.WHITE, room = 16f),
    H7("White Stripes", FrameGroup.WHITE, room = 17f),
    H8("Six Lines", FrameGroup.WHITE, room = 16f),
    H9("White Circle", FrameGroup.WHITE, round = true, room = 22f),
    /** The user's own PNG, stretched over the facecam. */
    CUSTOM("My PNG", tinted = false);

    val drawn get() = group != null
}

enum class FrameSpeed(val label: String, val times: Float) { SLOW("Slow", 0.5f), NORMAL("Normal", 1f), FAST("Fast", 2f) }

/** A frame drawn as part of the facecam: it always has the facecam's place, size and shape. */
data class FacecamFrame(
    val style: FrameStyle = FrameStyle.NONE,
    /** null = the frame's own colours. */
    val color: Int? = null,
    /** 1 = normal. The frame also follows the facecam's size. */
    val size: Float = 1f,
    val speed: FrameSpeed = FrameSpeed.NORMAL,
    val animated: Boolean = true,
    val tagOn: Boolean = false,
    val tag: String = "",
) {
    val showsTag get() = tagOn && tag.isNotBlank()
    val isNone get() = style == FrameStyle.NONE && !showsTag

    /** One drawing unit in pixels: the frames were drawn around a facecam 292 units high. */
    fun unit(w: Float, h: Float) = minOf(w, h) / 292f * size.coerceIn(MIN, MAX)

    /** [box] moved in from the edges of a [canvasW] x [canvasH] canvas, so nothing of the frame is cut off. */
    fun movedIn(box: NRect, canvasW: Int, canvasH: Int): NRect {
        val room = style.room * unit(box.width * canvasW, box.height * canvasH)
        fun shift(lo: Float, hi: Float, a: Float) = when {
            hi - lo + 2 * a >= 1f -> 0.5f - (lo + hi) / 2
            lo < a -> a - lo
            hi > 1f - a -> 1f - a - hi
            else -> 0f
        }
        return box.offset(shift(box.left, box.right, room / canvasW), shift(box.top, box.bottom, room / canvasH))
    }

    companion object { const val MIN = 0.6f; const val MAX = 1.8f }
}
