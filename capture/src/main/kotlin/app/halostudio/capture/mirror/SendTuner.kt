package app.halostudio.capture.mirror

/** A picture quality for sending this phone's screen. */
enum class SendLevel(val label: String, val shortSide: Int, val fps: Int, val bitrate: Int) {
    LIGHT("540p 30 fps", 540, 30, 2_500_000),
    NORMAL("720p 30 fps", 720, 30, 4_000_000),
    SMOOTH("720p 60 fps", 720, 60, 5_000_000),
    HIGH("1080p 30 fps", 1080, 30, 7_000_000),
    MAX("1080p 60 fps", 1080, 60, 8_000_000);

    /** The next lighter quality, or null at the bottom. */
    val lower: SendLevel? get() = when (this) { LIGHT -> null; NORMAL -> LIGHT; SMOOTH, HIGH -> NORMAL; MAX -> HIGH }

    companion object {
        /** A sensible start for a phone that also has to run the game. */
        fun forPhone(memoryGb: Float, lowEnd: Boolean) = when {
            lowEnd || memoryGb < 3.6f -> LIGHT
            memoryGb < 7f -> NORMAL
            else -> HIGH
        }
    }
}

/**
 * Lowers the sending quality when the phone is hot or the Wi-Fi can't keep up, and brings it
 * back later. Fed once a second; knows nothing about Android, so it can be tested on its own.
 */
class SendTuner(private val start: SendLevel) {
    var level = start; private set
    /** Part of the level's bitrate in use. */
    var share = 1f; private set
    /** Why the quality is lower than chosen; empty when it isn't. */
    var reason = ""; private set
    val bitrate get() = (level.bitrate * share).toInt()

    private var slow = 0
    private var good = 0
    private var sinceHeat = HEAT_STEP
    private var sinceRaise = 1000
    private var raiseAfter = 60

    /** [late]: 0 = the network takes everything at once, 1 = it is completely behind. True when something changed. */
    fun second(late: Float, hot: Boolean): Boolean {
        sinceHeat++; sinceRaise++
        good = if (!hot && late < 0.2f) good + 1 else 0
        slow = if (late > 0.5f) slow + 1 else 0
        if (hot && sinceHeat >= HEAT_STEP && level.lower != null) { sinceHeat = 0; return down("the phone is hot") }
        if (slow >= 2) {
            slow = 0
            if (share > 0.55f) { share *= 0.7f; reason = SLOW; return true }
            return level.lower != null && down(SLOW)
        }
        if (share < 1f && good >= 10) { good = 0; share = minOf(1f, share * 1.25f); if (share == 1f && level == start) reason = ""; return true }
        if (level != start && share == 1f && good >= raiseAfter) {
            good = 0; sinceRaise = 0
            level = path().last { it.lower == level }
            if (level == start) reason = ""
            return true
        }
        return false
    }

    private fun down(why: String): Boolean {
        // it went wrong soon after going up: wait longer before trying that again
        if (sinceRaise < 40) raiseAfter = minOf(600, raiseAfter * 2)
        level = level.lower ?: return false
        share = 1f; good = 0; reason = why
        return true
    }

    /** From the chosen quality down to the lightest. */
    private fun path() = generateSequence(start) { it.lower }.toList()

    private companion object { const val HEAT_STEP = 20; const val SLOW = "the Wi-Fi is slow" }
}
