package app.halostudio.core

/**
 * Keeps the facecam upright however the phone is held. Fed with the phone's position (degrees
 * clockwise from standing up, or -1 when it lies flat), it answers with 0, 90, 180 or 270.
 * It only changes after the phone has clearly settled in a new position, so the picture doesn't
 * jump while the phone is being turned or is held at a slant.
 */
class AutoTurn(start: Int = 0) {
    var turn = start; private set
    private var next = -1
    private var since = 0L
    private var first = true

    /** Returns true when [turn] changed. */
    fun position(degrees: Int, nowMs: Long): Boolean {
        if (degrees < 0) { next = -1; return false }
        val d = ((degrees % 360) + 360) % 360
        val near = ((d + 45) / 90 % 4) * 90
        val off = kotlin.math.abs(((d - near + 540) % 360) - 180)
        if (first) { first = false; return set(near) }   // the way the phone is held when the app opens
        if (near == turn || off > 30) { next = -1; return false }
        if (near != next) { next = near; since = nowMs; return false }
        if (nowMs - since < SETTLE_MS) return false
        return set(near)
    }

    private fun set(t: Int): Boolean { next = -1; val changed = t != turn; turn = t; return changed }

    companion object {
        const val SETTLE_MS = 350L

        /** The phone's position from the motion sensor: degrees clockwise from standing up, or -1 when it lies flat. */
        fun degrees(x: Float, y: Float, z: Float): Int {
            if ((x * x + y * y) * 4 < z * z || x * x + y * y < 4f) return -1
            return (Math.round(Math.toDegrees(kotlin.math.atan2(-x, y).toDouble())).toInt() + 360) % 360
        }
    }
}
