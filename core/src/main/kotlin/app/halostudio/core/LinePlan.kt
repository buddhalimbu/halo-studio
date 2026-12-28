package app.halostudio.core

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/**
 * What the frame shader needs to draw one frame at one moment. Lengths are in frame units.
 * [hx], [hy] = half the facecam, [r] = its corner radius, [u] = 0..1 through a six second round.
 * The iPhone app has the same table in LineFrames.swift: change both together.
 */
class LinePlan(style: FrameStyle, hx: Double, hy: Double, r: Double, u: Double, tint: Int?) {
    /** Middle of the road the pieces travel on, outside the facecam. */
    var mid = 0f; private set
    /** Strength of the soft light. */
    var glow = 0.0; private set
    private val base = 2 * (2 * (hx - r) + 2 * (hy - r)) + PI * 2 * r
    private var L = base
    /** Moving pieces: start, length, step to the next one, thin tail (1) or fading tail (2). */
    var a1 = v(0, 0, base, 0); private set
    /** Their distance outside, thickness, direction and strength. */
    var b1 = v(0, 0, 1, 0); private set
    var a2 = v(0, 1, base, 0); private set
    var b2 = v(0, 0, 1, 0); private set
    /** Where four pieces are that walk from corner to corner; last one 0 = not used. */
    var corner = v(0, 0, 0, 0); private set
    /** Still lines: distance, thickness, strength. */
    var r1 = v(0, 0, 0, 0); private set
    var r2 = v(0, 0, 0, 0); private set
    /** Kind of pattern, number of colours, dark edge, strength. */
    val k = floatArrayOf(0f, 1f, 0f, 1f)
    var q = v(0, 0, 0, 0); private set
    var c = intArrayOf(0xffffff, 0xffffff, 0xffffff, 0xffffff); private set
    var rc = 0xffffff; private set
    var gc = 0xdfe9ff; private set

    private fun v(a: Number, b: Number, c: Number, d: Number) = floatArrayOf(a.toFloat(), b.toFloat(), c.toFloat(), d.toFloat())
    private fun ez(x: Double): Double { val t = x.coerceIn(0.0, 1.0); return t * t * (3 - 2 * t) }
    private fun mid(m: Double) { mid = m.toFloat(); L = base + 2 * PI * m }
    private fun mid(m: Int) = mid(m.toDouble())
    private fun col(vararg x: Int) { x.forEachIndexed { i, n -> c[i] = n }; k[1] = x.size.toFloat() }
    private fun ring(o: Number, w: Number, a: Number = 1) { r1 = v(o, w, a, 0) }
    private fun ring2(o: Number, w: Number, a: Number = 1) { r2 = v(o, w, a, 0) }
    private fun one(p: Pair<FloatArray, FloatArray>) { a1 = p.first; b1 = p.second }
    private fun two(p: Pair<FloatArray, FloatArray>) { a2 = p.first; b2 = p.second }

    /** Evenly spaced pieces, about [per] apart; [mult] keeps their colours in step all the way round. */
    private fun cells(per: Int, mult: Int, duty: Number, moves: Int, off: Number, w: Number): Pair<FloatArray, FloatArray> {
        val n = max(1.0, floor(L / per / mult + 0.5)) * mult
        val d = L / n
        return v(d * u * moves, d * duty.toDouble(), d, 0) to v(off, w, 1, 1)
    }

    /** [n] pieces of [len] times the whole way round. */
    private fun run(n: Int, len: Double, laps: Int, off: Number, w: Number, dir: Int = 1, tail: Int = 0) =
        v(L * u * laps - (if (tail != 0) len * L else 0.0), len * L, L / n, tail) to v(off, w, dir, 1)

    private val u = u
    private val hx = hx
    private val hy = hy
    private val r = r

    private fun walk(half: Int, off: Int, w: Int) {
        val a = 2 * (hx - r); val b = 2 * (hy - r); val q = (r + mid) * PI / 2
        val z = u * 8; val k = floor(z).toInt(); val e = ez((z - k - 0.35) / 0.65)
        fun at(j: Int) = doubleArrayOf(a + q / 2, a + 1.5 * q + b, 2 * a + 2.5 * q + b, 2 * a + 3.5 * q + 2 * b)[j % 4] + (j / 4) * L
        fun p(i: Int) = (at(k + i).let { it + (at(k + i + 1) - it) * e }) % L + 0.001
        corner = v(p(0), p(1), p(2), p(3)); a1 = v(0, half, L, 0); b1 = v(off, w, 1, 1)
    }

    private fun draw(off: Number, w: Number) {
        val p = (u * 2) % 1; val h = ez(p / 0.55); val t = ez((p - 0.45) / 0.55)
        a1 = v(t * 0.5 * L, (h - t) * 0.5 * L, L / 2, 0); b1 = v(off, w, 1, if (h - t > 0.003) 1 else 0)
    }

    init {
        when (style) {
            FrameStyle.F1 -> { mid(7); rc = 0x10131b; ring(1.5,3); one(cells(34,1,0.55,6,7,5)) }
            FrameStyle.F2 -> { mid(4); col(0xff7a1a); ring(1.5,3); one(run(2,0.2,1,4,10)) }
            FrameStyle.F3 -> { mid(7); col(0xe3173e,0x1f4fd8); one(run(2,0.5,1,7,9)); a1[1]-=16 }
            FrameStyle.F4 -> { mid(8.5); k[0] = 1f; c = intArrayOf(0xe3173e,0xffffff,0x7d0c22,0); one(cells(32,1,0.5,6,0,0)); q = v(17,13,1,2.5) }
            FrameStyle.F5 -> { mid(11); k[0] = 2f; col(0xffd23f,0xff6b6b,0x4dd4ac,0x5aa9ff); ring(1.25,2.5); one(cells(26,4,0.5,8,11,0)); q = v(4.6,2,4,u*2) }
            FrameStyle.F6 -> { mid(9.5); k[0] = 3f; col(0xffb400,0xffb400,0xffffff); rc = 0x151924; one(cells(24,3,0.5,6,0,0)); q = v(19,0,0,0) }
            FrameStyle.F7 -> { mid(12.5); k[0] = 4f; col(0xffffff,0xf6a800,0x1d7a4c); rc = 0xb3122e; one(cells(30,3,0.5,3,0,0)) }
            FrameStyle.F8 -> { mid(11.5); k[0] = 5f; col(0xf4f1e8); rc = 0x0d0f14; one(cells(21,1,0.5,6,0,0)); q = v(23,0,0,0) }
            FrameStyle.F9 -> { mid(12); col(0xff5d5d,0x19b5a5); ring(2,4); one(cells(60,2,0.62,4,12,7)); two(cells(30,1,0.4,4,23,3.4)); b2[2] = -1f }
            FrameStyle.F10 -> { mid(5); col(0x00a99d); ring(1,2); one(run(2,0.3,2,5,10.5,1,1)) }
            FrameStyle.F11 -> { mid(4); col(0xff4d4d,0xffc22e,0x2fbf71,0x3d8bff); ring(1.25,2.5); one(run(4,0.11,1,4,9)) }
            FrameStyle.F12 -> { mid(6); col(0xff7a1a,0xffffff); ring(1,2,0.33); walk(34,6,8) }
            FrameStyle.F13 -> { mid(9); col(0xff2e63); c[3] = 0x22b8cf; ring(4,2.5); ring2(14,2.5); one(run(2,0.17,1,4,7)); two(run(2,0.17,1,14,7,-1)) }
            FrameStyle.F14 -> { mid(4); ring(1,2,0.25); draw(4,8) }
            FrameStyle.F15 -> { mid(6); col(0xffd23f); rc = 0x10131b; ring(1.25,2.5); one(cells(58,1,0.4,5,6,6)); two(cells(58,1,0,5,6,6)); a2[0] += a2[2] * 0.7f }
            FrameStyle.F16 -> { mid(7); col(0xe3173e,0xffffff,0x1f4fd8); one(run(3,1.0 / 3,1,7,9)); a1[1]-=16 }
            FrameStyle.F17 -> { mid(4); col(0x8b5cf6); ring(1.5,3); val g = (u * 3) % 1; val h = ez(g / 0.5); val t = ez((g - 0.5) / 0.5); val b = floor(u * 3) / 3; a1 = v(L*(b+t/3),L*(0.07+(h-t)/3),L / 2,0); b1 = v(4,11,1,1) }
            FrameStyle.F18 -> { mid(8); col(0xff7a1a); ring(1.5,3); one(run(2,0.24,1,5,10)); two(run(2,0.12,1,17,5,-1)) }
            FrameStyle.G1 -> { mid(5); glow = 1.0; ring(5,2,0.38); one(run(2,0.36,1,5,4.6,1,2)) }
            FrameStyle.G2 -> { mid(2); val g = 0.72 + 0.28 * sin(PI * 4 * u); glow = 0.35+0.6*g; a1 = v(0,L,L,0); b1 = v(2,3.4,1,0.62+0.38*g) }
            FrameStyle.G3 -> { mid(2); glow = 0.55; one(cells(40,1,0.55,6,2,3.8)) }
            FrameStyle.G4 -> { mid(9); glow = 1.0; ring(4,1.8,0.42); ring2(15,1.8,0.42); one(run(2,0.24,1,4,3.8,1,2)); two(run(2,0.24,1,15,3.8,-1,2)) }
            FrameStyle.G5 -> { mid(3); glow = 0.8; ring(3,1.6,0.25); draw(3,4.4) }
            FrameStyle.G6 -> { mid(5); glow = 0.8; ring(5,1.8,0.4); walk(38,5,5) }
            FrameStyle.G7 -> { mid(5); glow = 1.1; rc = 0xffeccf; gc = 0xffd9a0; ring(5,2,0.45); one(run(2,0.42,1,5,5,1,2)) }
            FrameStyle.G8 -> { mid(5); glow = 1.1; rc = 0xd6f0ff; gc = 0x9edcff; ring(5,2,0.45); one(run(4,0.17,1,5,4.6,1,2)) }
            FrameStyle.G9 -> { mid(10); glow = 1.0; ring(5,2,0.4); one(run(2,0.34,1,5,4.6,1,2)); two(run(2,0.14,1,18,2.8,-1,2)) }
            FrameStyle.H1 -> { mid(5); k[2] = 1f; ring(5,1.5); one(run(2,0.32,1,5,8,1,1)) }
            FrameStyle.H2 -> { mid(4); k[2] = 1f; ring(4,2); one(run(2,0.2,1,4,8)) }
            FrameStyle.H3 -> { mid(2); k[2] = 1f; one(cells(24,1,0.5,8,2,3.2)) }
            FrameStyle.H4 -> { mid(8); k[2] = 1f; ring(3,1.6); ring2(14,1.6); one(run(2,0.17,1,3,5)); two(run(2,0.17,1,14,5,-1)) }
            FrameStyle.H5 -> { mid(4); k[0] = 2f; k[2] = 1f; one(cells(17,1,0.5,4,4,0)); q = v(2,1.9,3,u*2) }
            FrameStyle.H6 -> { mid(5); k[2] = 1f; ring(5,1.4); walk(38,5,6) }
            FrameStyle.H7 -> { mid(7); k[0] = 1f; c = intArrayOf(0xffffff,0x080a10,0xffffff,0); one(cells(26,1,0.5,6,0,0)); q = v(14,11,0.6,2) }
            FrameStyle.H8 -> { mid(6); k[2] = 1f; one(run(6,1.0 / 6,1,6,6.5)); a1[1]-=18 }
            FrameStyle.H9 -> { mid(10); k[2] = 1f; ring(4,2); one(run(2,0.22,1,4,7)); two(cells(37,1,0.5,3,17,2.6)); b2[2] = -1f }
            else -> k[3] = 0f
        }
        if (tint != null && style.tinted) { c[0] = tint; if (glow > 0) gc = tint }
    }
}
