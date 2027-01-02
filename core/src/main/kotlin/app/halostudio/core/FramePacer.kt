package app.halostudio.core

/**
 * Turns the sender's own picture times into times on this phone's clock. Pictures that arrive in
 * Wi-Fi bursts then still come out evenly. The waiting time is as short as the Wi-Fi allows: it
 * grows when pictures come late and shrinks slowly when they all come early.
 */
class FramePacer {
    private var offset = NONE
    private var windowStart = 0L
    private var least = Long.MAX_VALUE
    private var most = Long.MIN_VALUE

    /** How long the quickest pictures wait at the moment, for the log. */
    var waitNs = 0L; private set

    fun reset() { offset = NONE }

    /**
     * When the picture with sender time [ptsNs], decoded at [nowNs], is to be shown. [held] = it had to stay in
     * the decoder for lack of room, so [nowNs] says nothing about the Wi-Fi.
     */
    fun due(ptsNs: Long, nowNs: Long, held: Boolean = false): Long {
        if (offset == NONE) return restart(ptsNs, nowNs)
        val early = ptsNs + offset - nowNs            // time left until it is due; negative = already late
        if (early < -250_000_000L || early > 400_000_000L) return restart(ptsNs, nowNs)
        if (held) return ptsNs + offset
        most = maxOf(most, early)
        if (early < 0) offset += minOf(-early, 8_000_000L, (MAX_WAIT - most).coerceAtLeast(0L))
        least = minOf(least, ptsNs + offset - nowNs)
        if (nowNs - windowStart > 2_000_000_000L) {
            if (least > SPARE) offset -= minOf((least - SPARE) / 4, 2_000_000L)
            waitNs = most
            least = Long.MAX_VALUE; most = Long.MIN_VALUE; windowStart = nowNs
        }
        return ptsNs + offset
    }

    private fun restart(ptsNs: Long, nowNs: Long): Long {
        offset = nowNs - ptsNs + FIRST_WAIT
        least = Long.MAX_VALUE; most = FIRST_WAIT; windowStart = nowNs
        return ptsNs + offset
    }

    private companion object {
        const val NONE = Long.MIN_VALUE
        const val FIRST_WAIT = 30_000_000L
        /** More would need more pictures in the decoder's hands than some phones have. */
        const val MAX_WAIT = 50_000_000L
        const val SPARE = 5_000_000L
    }
}

/** When the studio draws: at [lastNs] and every [periodNs] after it. Written by the drawing thread. */
class FrameClock {
    @Volatile var lastNs = 0L
    @Volatile var periodNs = 33_333_333L

    /** The first drawing moment after [afterNs]. 0 when nothing is drawn at the moment. */
    fun next(afterNs: Long, nowNs: Long): Long {
        val last = lastNs; val period = periodNs
        if (last == 0L || nowNs - last > 500_000_000L) return 0L
        return if (afterNs < last) last else last + ((afterNs - last) / period + 1) * period
    }
}

/**
 * Chooses, for every picture the studio draws, which of the sender's pictures belongs to it.
 * Two clocks never run exactly alike, so without care a picture is now and then shown twice and the
 * next one left out. This keeps the studio's moment in the middle between two pictures.
 *
 * The pictures wait inside the decoder until their turn. Waiting in the texture's own queue doesn't work:
 * before Android 10 a picture that waits there is thrown away when the next one comes.
 */
class FramePicker(private val hand: (id: Int, dueNs: Long, show: Boolean) -> Unit) {
    private val ids = ArrayDeque<Int>()
    private val dues = ArrayDeque<Long>()
    private var shift = 0L
    private var period = 16_666_667L
    private var newest = 0L
    private var shown = 0L
    /** Enough are waiting: leave further ones in the decoder, which then simply pauses for a moment. */
    val full get() = ids.size >= MOST

    /** [tickNs], [everyNs]: one of the coming drawings and the time between two. */
    fun add(id: Int, dueNs: Long, tickNs: Long, everyNs: Long) {
        val step = dueNs - newest
        if (step in 5_000_000L..60_000_000L) period += (step - period) / 16
        newest = dueNs
        // a 60 fps game in a 30 fps recording: of two pictures for the same drawing the first is never seen, so it
        // goes back at once and the decoder keeps its room
        if (dues.isNotEmpty() && turn(dues.last(), tickNs, everyNs) == turn(dueNs, tickNs, everyNs)) hand(ids.removeLast(), dues.removeLast(), false)
        ids.addLast(id); dues.addLast(dueNs)
    }

    private fun turn(dueNs: Long, tickNs: Long, everyNs: Long) = Math.floorDiv(dueNs - shift - tickNs - 1, everyNs)

    /** Hands over the picture for the drawing at [tickNs]; earlier ones are not needed any more. */
    fun pick(tickNs: Long) {
        var n = 0
        while (n < dues.size && (dues[n] <= tickNs + shift || dues[n] > tickNs + 300_000_000L)) n++
        for (k in 0 until n) { val due = dues.removeFirst(); if (k == n - 1) shown = due; hand(ids.removeFirst(), due, k == n - 1) }
        if (shown == 0L) return
        val age = tickNs + shift - shown
        if (age < -period || age > period * 2) return   // nothing new comes at the moment
        shift -= ((age - period / 2) / 32).coerceIn(-100_000L, 100_000L)
        if (shift > period / 2) shift -= period else if (shift < -period / 2) shift += period
    }

    /** Nothing is being drawn: hand over everything, so the decoder can go on. */
    fun flush() { while (ids.isNotEmpty()) hand(ids.removeFirst(), dues.removeFirst(), ids.isEmpty()) }

    private companion object { const val MOST = 5 }
}
