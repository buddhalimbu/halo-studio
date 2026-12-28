package app.halostudio.compositor

import android.opengl.GLES30
import app.halostudio.core.FacecamFrame
import app.halostudio.core.LinePlan
import kotlin.math.min

/**
 * Draws the facecam frames: lines, dashes, dots and patterns that travel round the facecam, some
 * with a soft light. One shader for all of them, run only on the strip around the facecam.
 */
internal class LineFrames {
    private val program = GlUtil.program(VS, FS)
    private val at = HashMap<String, Int>()
    private val vao: Int

    init {
        val id = IntArray(1); GLES30.glGenVertexArrays(1, id, 0); vao = id[0]
    }

    private fun u(name: String) = at.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }
    private fun four(name: String, v: FloatArray) = GLES30.glUniform4fv(u(name), 1, v, 0)
    private fun colour(name: String, c: Int) =
        GLES30.glUniform3f(u(name), (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f)

    /** [seconds] may start again every hour: that is a whole number of rounds at every speed. */
    fun draw(f: FacecamFrame, box: DrawPlan, radius: Float, canvasW: Int, canvasH: Int, opacity: Float, seconds: Float) {
        val unit = f.unit(box.width, box.height)
        if (unit <= 0f) return
        val hx = box.width / 2 / unit
        val hy = box.height / 2 / unit
        val r = min(radius / unit, min(hx, hy))
        val round = if (f.animated) (seconds.toDouble() / 6 * f.speed.times) % 1.0 else 0.09
        val p = LinePlan(f.style, hx.toDouble(), hy.toDouble(), r.toDouble(), round, f.color)
        GLES30.glUseProgram(program)
        GLES30.glBindVertexArray(vao)
        GLES30.glUniform2f(u("uCanvas"), canvasW.toFloat(), canvasH.toFloat())
        GLES30.glUniform4f(u("uBox"), (box.x0 + box.x1) / 2, (box.y0 + box.y1) / 2, unit, f.style.room + 4f)
        GLES30.glUniform2f(u("uHalf"), hx, hy)
        GLES30.glUniform4f(u("uG"), r, unit, p.mid, p.glow.toFloat())
        p.k[3] = opacity
        four("a1", p.a1); four("b1", p.b1); four("a2", p.a2); four("b2", p.b2); four("cor", p.corner)
        four("r1", p.r1); four("r2", p.r2); four("k", p.k); four("q", p.q)
        p.c.forEachIndexed { i, c -> colour("c$i", c) }
        colour("rc", p.rc); colour("gc", p.gc)
        // four strips around the edge; the face in the middle costs nothing
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, 4)
        GLES30.glBindVertexArray(0)
    }

    fun release() { GLES30.glDeleteProgram(program); GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0) }

    companion object {
        private const val VS = """#version 300 es
precision highp float;
uniform vec2 uCanvas;
uniform vec4 uBox;     // middle of the facecam and one unit in pixels, room outside in units
uniform vec2 uHalf;
uniform vec4 uG;
out vec2 vAt;
void main() {
    vec2 k = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    vec2 big = uHalf + vec2(uBox.w);
    vec2 inner = max(uHalf - vec2(max(uG.x, 0.0) + 32.0), vec2(0.0));
    vec2 lo; vec2 hi;
    if (gl_InstanceID == 0) { lo = -big; hi = vec2(big.x, -inner.y); }
    else if (gl_InstanceID == 1) { lo = vec2(-big.x, inner.y); hi = big; }
    else if (gl_InstanceID == 2) { lo = vec2(-big.x, -inner.y); hi = vec2(-inner.x, inner.y); }
    else { lo = vec2(inner.x, -inner.y); hi = vec2(big.x, inner.y); }
    vAt = mix(lo, hi, k);
    vec2 px = uBox.xy + vAt * uBox.z;
    gl_Position = vec4(px.x / uCanvas.x * 2.0 - 1.0, 1.0 - px.y / uCanvas.y * 2.0, 0.0, 1.0);
}
"""

        /** The same text runs on the iPhone (LineFrames.swift): change both together. */
        internal const val LINES = """
// Where a point lies along the frame: x = how far outside the line o, y = the way travelled
// clockwise from the top left corner, z = the whole way round. h = half size, r = corner radius.
vec3 road(vec2 p, vec2 h, float r) {
    vec2 c = h - vec2(r);
    float a = c.x * 2.0;
    float b = c.y * 2.0;
    float q = r * 1.5707963;
    float all = (a + b) * 2.0 + q * 4.0;
    vec2 e = abs(p) - h;
    if (abs(p.x) > c.x && abs(p.y) > c.y) {
        vec2 v = vec2(p.x > 0.0 ? p.x - c.x : p.x + c.x, p.y > 0.0 ? p.y - c.y : p.y + c.y);
        float o = length(v) - r;
        if (p.x > 0.0 && p.y < 0.0) return vec3(o, a + r * atan(abs(v.x), abs(v.y) + 0.0001), all);
        if (p.x > 0.0) return vec3(o, a + q + b + r * atan(abs(v.y), abs(v.x) + 0.0001), all);
        if (p.y > 0.0) return vec3(o, a * 2.0 + q * 2.0 + b + r * atan(abs(v.x), abs(v.y) + 0.0001), all);
        return vec3(o, a * 2.0 + q * 3.0 + b * 2.0 + r * atan(abs(v.y), abs(v.x) + 0.0001), all);
    }
    if (e.x > e.y) {
        if (p.x > 0.0) return vec3(e.x, a + q + p.y + c.y, all);
        return vec3(e.x, a * 2.0 + q * 3.0 + b + c.y - p.y, all);
    }
    if (p.y < 0.0) return vec3(e.y, p.x + c.x, all);
    return vec3(e.y, a + q * 2.0 + b + c.x - p.x, all);
}
// The nearest moving piece: x = distance to its edge, y = which one, z = 0 at its tail to 1 at its front.
// a = start, length, step to the next one, thin tail; b = distance outside, thickness, direction.
vec3 track(float s, float o, float all, vec4 a, vec4 b) {
    float t = mod((b.z < 0.0 ? all - s : s) - a.x, all);
    float i = floor(t / a.z);
    float x = t - i * a.z;
    float f = clamp(x / max(a.y, 0.001), 0.0, 1.0);
    float ds = 0.0;
    if (x > a.y) {
        if (x - a.y < a.z - x) ds = x - a.y;
        else { ds = a.z - x; i = i + 1.0; f = 0.0; }
    }
    float w = a.w > 0.5 ? 1.5 + (b.y - 1.5) * f : b.y;
    return vec3(length(vec2(ds, o - b.x)) - w * 0.5, i, f);
}
// Four pieces that rest at the corners k.
vec3 corners(float s, float o, float all, vec4 a, vec4 b, vec4 k) {
    vec4 d = abs(mod(vec4(s) - k + vec4(all * 0.5), vec4(all)) - vec4(all * 0.5));
    float m = min(min(d.x, d.y), min(d.z, d.w));
    float i = (m == d.x || m == d.z) ? 0.0 : 1.0;
    return vec3(length(vec2(max(m - a.y, 0.0), o - b.x)) - b.y * 0.5, i, 1.0);
}
float cover(float d, float px) { return clamp(0.5 - d * px, 0.0, 1.0); }
vec4 put(vec4 under, vec3 c, float a) { return vec4(c * a, a) + under * (1.0 - a); }
vec3 pickOf(float i, float n, vec3 c0, vec3 c1, vec3 c2, vec3 c3) {
    float k = mod(i + 0.5, n);
    if (k < 1.0) return c0;
    if (k < 2.0) return c1;
    if (k < 3.0) return c2;
    return c3;
}
float shine(float d) { float e = max(d, 0.0); return 0.50 * exp(e * -0.30) + 0.26 * exp(e * -0.10); }
float diamond(float x, float y, float r) { return (abs(x) * 0.8 + abs(y) - r) * 0.78; }

// p = point from the middle (y down), h = half the facecam, both in frame units; g = corner radius,
// pixels per unit, middle of the road outside the facecam, strength of the light.
// r1, r2 = still lines: distance, thickness, strength; k = kind, number of colours, dark edge, strength.
vec4 lineFrame(vec2 p, vec2 h, vec4 g, vec4 a1, vec4 b1, vec4 a2, vec4 b2, vec4 cor, vec4 r1, vec4 r2, vec4 k, vec4 q,
               vec3 c0, vec3 c1, vec3 c2, vec3 c3, vec3 rc, vec3 gc) {
    vec3 w = road(p, h + vec2(g.z), g.x + g.z);
    float o = w.x + g.z;
    float px = g.y;
    vec4 c = vec4(0.0);
    vec3 dark = vec3(0.03, 0.04, 0.06);
    if (o < -30.0) return c;
    if (k.x > 0.5) {
        // patterns that fill a band
        float t = mod(w.y - a1.x, w.z);
        float i = floor(t / a1.z);
        float x = t - (i + 0.5) * a1.z;
        float y = o - g.z;
        if (k.x < 1.5) {
            float band = cover(abs(y) - q.x * 0.5, px);
            float z = mod(w.y - a1.x - (y / q.x + 0.5) * q.y, a1.z);
            float st = clamp(0.5 - (abs(z - a1.z * 0.25) - a1.z * 0.25) * px * 0.75, 0.0, 1.0);
            st = max(st, clamp(0.5 - (a1.z - z) * px * 0.75, 0.0, 1.0));
            c = put(c, c1, band * q.z);
            c = put(c, c0, band * st);
            c = put(c, c2, cover(abs(abs(y) - q.x * 0.5) - q.w * 0.5, px));
        } else if (k.x < 2.5) {
            float wave = sin(6.2831853 * (i / floor(w.z / a1.z + 0.5) * q.z - q.w));
            if (k.z > 0.5) wave = max(wave, 0.0);
            float z = q.x + q.y * wave;
            float d = length(vec2(x, o - b1.x)) - z;
            c = put(c, rc, cover(abs(o - r1.x) - r1.y * 0.5, px) * r1.z);
            if (k.z > 0.5) c = put(c, dark, cover(d - 1.2, px) * 0.55);
            c = put(c, pickOf(i, k.y, c0, c1, c2, c3), cover(d, px));
        } else if (k.x < 3.5) {
            c = put(c, rc, cover(abs(y) - q.x * 0.5, px));
            float z = abs(y);
            float d = max(z - 6.5, (abs(x + z * 1.077 - 3.5) - 3.5) * 0.68);
            c = put(c, pickOf(i, k.y, c0, c1, c2, c3), cover(d, px));
        } else if (k.x < 4.5) {
            // woven pattern: rows of teeth, and diamonds with crosses between them
            c = put(c, rc, cover(abs(y) - 12.5, px));
            float z = abs(y);
            float tooth = abs(mod(t, a1.z * 0.5) - a1.z * 0.25);
            float d = max(max(4.0 - z, z - 10.0), (tooth / (a1.z * 0.25) * 6.0 - (z - 4.0)) * 0.72);
            c = put(c, dark, cover(d, px));
            c = put(c, dark, cover(diamond(x, y, 9.0), px));
            c = put(c, pickOf(i, k.y, c0, c1, c2, c3), cover(diamond(x, y, 7.2), px));
            c = put(c, rc, cover(diamond(x, y, 4.0), px));
            c = put(c, vec3(1.0), cover(diamond(x, y, 1.9), px));
            float v = a1.z * 0.5 - abs(x);
            float cross = min(max(v - 1.1, z - 4.5), max(v - 4.5, z - 1.1));
            c = put(c, vec3(1.0), cover(cross, px));
            c = put(c, dark, cover(abs(z - 12.0) - 1.5, px));
        } else {
            c = put(c, rc, cover(abs(y) - q.x * 0.5, px));
            vec2 e = abs(vec2(x, y)) - vec2(3.1, 2.6);
            c = put(c, c0, cover(length(max(e, vec2(0.0))) + min(max(e.x, e.y), 0.0) - 2.4, px));
            c = put(c, c0, cover(abs(o - 1.0) - 1.0, px));
        }
        return c * k.w;
    }
    float n1 = abs(o - r1.x) - r1.y * 0.5;
    float n2 = abs(o - r2.x) - r2.y * 0.5;
    if (k.z > 0.5) c = put(c, dark, max(cover(n1 - 1.2, px) * step(0.01, r1.z), cover(n2 - 1.2, px) * step(0.01, r2.z)) * 0.55);
    c = put(c, rc, max(cover(n1, px) * r1.z, cover(n2, px) * r2.z));
    vec3 m1 = cor.w > 0.0 ? corners(w.y, o, w.z, a1, b1, cor) : track(w.y, o, w.z, a1, b1);
    vec3 m2 = b2.w > 0.5 ? track(w.y, o, w.z, a2, b2) : vec3(999.0, 0.0, 0.0);
    // the tail of a soft light also fades
    float f1 = a1.w > 1.5 ? m1.z * sqrt(m1.z) : 1.0;
    float f2 = a2.w > 1.5 ? m2.z * sqrt(m2.z) : 1.0;
    if (k.z > 0.5) c = put(c, dark, max(cover(m1.x - 1.2, px) * b1.w, cover(m2.x - 1.2, px)) * 0.55);
    if (g.w > 0.0) {
        float l = (shine(m1.x) * f1 * b1.w + shine(m2.x) * f2) * g.w * (o < 0.0 ? 0.75 : 1.0);
        l = l * clamp((40.0 - abs(o - g.z)) / 14.0, 0.0, 1.0);
        c = c + vec4(gc * l, l * 0.7) * (1.0 - c.a * 0.5);
    }
    c = put(c, c3, cover(m2.x, px) * f2);
    c = put(c, pickOf(m1.y, k.y, c0, c1, c2, c3), cover(m1.x, px) * f1 * b1.w);
    return min(c, vec4(1.0)) * k.w;
}
"""

        private const val FS = """#version 300 es
precision highp float;
precision highp int;
in vec2 vAt;
uniform vec2 uHalf;
uniform vec4 uG, a1, b1, a2, b2, cor, r1, r2, k, q;
uniform vec3 c0, c1, c2, c3, rc, gc;
out vec4 outColor;
$LINES
void main() { outColor = lineFrame(vAt, uHalf, uG, a1, b1, a2, b2, cor, r1, r2, k, q, c0, c1, c2, c3, rc, gc); }
"""
    }
}
