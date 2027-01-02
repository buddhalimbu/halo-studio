package app.halostudio.core

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class FramePacerTest {
    private val ms = 1_000_000L

    /** Share of drawn frames whose picture didn't move on by the usual step, after the first 3 s. */
    private fun uneven(srcFps: Double, outFps: Int, paced: Boolean, late: (Int, Random) -> Long): Double {
        val rnd = Random(7); val pacer = FramePacer(); var got = -1; var held = false; var free = 0L
        val picker = FramePicker { id, _, show -> if (show) got = id }
        val n = (srcFps * 60).toInt()
        var before = 0L
        val arrive = LongArray(n) { i -> val t = (i * 1e9 / srcFps).toLong() + 20 * ms + late(i, rnd); before = maxOf(before, t); before }
        var next = 0; var shownAt = -1; var bad = 0; var all = 0
        val step = (srcFps / outFps).let { Math.round(it).toInt() }.coerceAtLeast(1)
        val lead = minOf(8 * ms, 500_000_000L / outFps)
        for (k in 0 until outFps * 58) {
            val tick = k * 1_000_000_000L / outFps
            val was = shownAt
            if (!paced) while (next < n && arrive[next] <= tick) shownAt = next++
            else {
                // the decoder hands out what has arrived, one after the other, as long as there is room
                while (next < n && !picker.full && arrive[next] <= tick - lead) {
                    val at = maxOf(arrive[next], free)
                    picker.add(next, pacer.due((next * 1e9 / srcFps).toLong() + 777_000 * ms, at + lead, held), tick, 1_000_000_000L / outFps); next++
                }
                held = picker.full && next < n && arrive[next] <= tick - lead; free = tick - lead
                picker.pick(tick); shownAt = got
            }
            if (k > outFps * 3) { all++; if (shownAt - was != step) bad++ }
        }
        return bad.toDouble() / all
    }

    private val calm = { _: Int, r: Random -> (r.nextDouble() * 4 * ms).toLong() }
    private val bursts = { i: Int, r: Random -> ((2 - i % 3) * 16.67 * ms + r.nextDouble() * 3 * ms).toLong() }
    private val rough = { _: Int, r: Random -> (Math.abs(r.nextGaussian()) * 12 * ms).toLong() }

    @Test fun evenOutput() {
        for ((name, late) in listOf("calm" to calm, "bursts" to bursts, "rough" to rough)) for ((src, out) in listOf(60.0 to 60, 59.97 to 60, 60.0 to 30, 30.0 to 30)) {
            val old = uneven(src, out, false, late); val new = uneven(src, out, true, late)
            println("SMOOTH %-7s %5.2f -> %d  before %5.1f%%  now %5.1f%%".format(name, src, out, old * 100, new * 100))
            assertTrue("$name $src $out $new", new < if (name == "rough") 0.08 else 0.02)
        }
    }

    @Test fun recoversAfterAPause() {
        val p = FramePacer(); var now = 0L
        for (i in 0 until 100) { now = i * 16 * ms; p.due(now, now) }
        now += 3000 * ms                       // the Wi-Fi was away; the sender's clock went on
        val d = p.due(100 * 16 * ms, now)
        assertTrue(d - now in 0..50 * ms)
    }
}
