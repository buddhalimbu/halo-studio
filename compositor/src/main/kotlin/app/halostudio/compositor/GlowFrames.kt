package app.halostudio.compositor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import app.halostudio.core.FacecamFrame
import app.halostudio.core.FrameStyle
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The frames with racing lights, and Nepal Pride and Jade Dragon on top of them. Everything is
 * worked out from the facecam's own box, so it follows any size. GL thread only.
 */
class GlowFrames {
    private val race = GlUtil.program(VS, RACE)
    private val vao = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]
    private var coil = 0
    private var sprite = 0
    private val places = HashMap<String, Int>()
    private class Art(val texture: Int, val w: Float, val h: Float)
    private val art = HashMap<String, Art>()

    private fun at(program: Int, name: String) = places.getOrPut("$program $name") { GLES30.glGetUniformLocation(program, name) }

    /** [shape] 0..3 = which corners are cut; [light] leaves out the dots and flying sparks. */
    fun draw(f: FacecamFrame, box: DrawPlan, radius: Float, shape: Int, canvasW: Int, canvasH: Int, opacity: Float, seconds: Float, light: Boolean) {
        val t = if (f.animated) seconds else 1.4f
        val u = max(0.05f, f.unit(box.width, box.height))
        val r = min(radius, min(box.width, box.height) / 2)
        GLES30.glBindVertexArray(vao)
        when (f.style) {
            FrameStyle.NEPAL -> {
                lights(box, r, 0, u, 0f, RED, BLUE, false, f.dots && !light, canvasW, canvasH, opacity, t)
                nepal(box, u, canvasW, canvasH, opacity, t)
            }
            FrameStyle.DRAGON -> {
                lights(box, r, 0, u, 0f, GREEN, JADE, false, false, canvasW, canvasH, opacity, t)
                dragon(box, r, u, canvasW, canvasH, opacity, t)
            }
            else -> lights(box, r, shape, u, if (f.style == FrameStyle.ENERGY) 1f else 0f, f.color, f.color2, f.rainbow, f.dots && !light, canvasW, canvasH, opacity, t)
        }
        GLES30.glBindVertexArray(0)
    }

    private fun lights(box: DrawPlan, r: Float, shape: Int, u: Float, style: Float, one: Int, two: Int, rainbow: Boolean, more: Boolean,
                       canvasW: Int, canvasH: Int, opacity: Float, t: Float) {
        val p = race
        quad(p, box, 70f * u, canvasW, canvasH, opacity)
        GLES30.glUniform4f(at(p, "uShape"), r, shape.toFloat(), cutSize(box.width, box.height), u)
        GLES30.glUniform4f(at(p, "uKind"), style, if (rainbow) 1f else 0f, t, if (more) 1f else 0f)
        colour(at(p, "uOne"), one); colour(at(p, "uTwo"), two)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun quad(p: Int, box: DrawPlan, room: Float, canvasW: Int, canvasH: Int, opacity: Float) {
        GLES30.glUseProgram(p)
        GLES30.glUniform2f(at(p, "uCanvas"), canvasW.toFloat(), canvasH.toFloat())
        GLES30.glUniform4f(at(p, "uQuad"), box.x0 - room, box.y0 - room, box.x1 + room, box.y1 + room)
        GLES30.glUniform2f(at(p, "uHalf"), box.width / 2, box.height / 2)
        GLES30.glUniform1f(at(p, "uOpacity"), opacity)
    }

    private fun colour(at: Int, c: Int) = GLES30.glUniform3f(at, (c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f)

    // ---------------------------------------------------------------- pictures

    private fun art(name: String): Art? = art[name] ?: run {
        val bmp: Bitmap = GlowFrames::class.java.getResourceAsStream("/frames/$name.png")?.use { BitmapFactory.decodeStream(it) } ?: return null
        val id = IntArray(1)
        GLES30.glGenTextures(1, id, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        val wrap = if (name == "dragon_skin") GLES30.GL_REPEAT else GLES30.GL_CLAMP_TO_EDGE
        if (name != "dragon_skin") GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, if (name == "dragon_skin") GLES30.GL_LINEAR else GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, wrap)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        Art(id[0], bmp.width.toFloat(), bmp.height.toFloat()).also { art[name] = it; bmp.recycle() }
    }

    /**
     * One picture turned by [turn] radians about (x, y). [left], [top], [right], [bottom] are where its
     * edges lie from there, in units of [u]; [flipX], [flipY] mirror it about that point.
     */
    private fun picture(name: String, x: Float, y: Float, turn: Float, u: Float, left: Float, top: Float, right: Float, bottom: Float,
                        canvasW: Int, canvasH: Int, opacity: Float, flipX: Boolean = false, flipY: Boolean = false, wave: Float = 0f, waveAt: Float = 0f, shine: Float = -9f) {
        val a = art(name) ?: return
        if (sprite == 0) sprite = GlUtil.program(SPRITE_VS, SPRITE)
        val p = sprite
        GLES30.glUseProgram(p)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, a.texture)
        GLES30.glUniform2f(at(p, "uCanvas"), canvasW.toFloat(), canvasH.toFloat())
        GLES30.glUniform4f(at(p, "uAt"), x, y, cos(turn), sin(turn))
        GLES30.glUniform4f(at(p, "uEdges"), left * u, top * u, right * u, bottom * u)
        GLES30.glUniform2f(at(p, "uFlip"), if (flipX) -1f else 1f, if (flipY) -1f else 1f)
        GLES30.glUniform4f(at(p, "uMove"), wave, waveAt, shine, opacity)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun nepal(box: DrawPlan, u: Float, cw: Int, ch: Int, o: Float, t: Float) {
        val cx = (box.x0 + box.x1) / 2
        val tau = 2 * Math.PI.toFloat()
        for (side in intArrayOf(-1, 1)) {
            val pole = (if (side < 0) box.x0 else box.x1) + side * 14f * u
            picture("flag", pole + side * 3f * u, box.y0 - 40f * u, 0f, u, 0f, 0f, 78f, 94f, cw, ch, o, flipX = side < 0, wave = 0.07f, waveAt = tau * t / 2f)
            picture("pole", pole, box.y0 + 138f * u, 0f, u, -20f, -212f, 20f, 22f, cw, ch, o)
            picture("khukuri", cx + side * 62f * u, box.y1 + 25f * u, side * (0.17f + 0.025f * sin(tau * t / 3f)), u * 1.02f, -80f, -36f, 196f, 72f, cw, ch, o,
                flipX = side < 0, flipY = true, shine = (t / 3f % 1f) * 2.4f - 0.7f)
        }
        picture("badge", cx, box.y1 + 16f * u, 0f, u * (1f + 0.03f * sin(tau * t / 2f)), -50f, -50f, 50f, 50f, cw, ch, o)
    }

    private fun dragon(box: DrawPlan, radius: Float, u: Float, cw: Int, ch: Int, o: Float, t: Float) {
        val hx = box.width / 2 + 10f * u
        val hy = box.height / 2 + 10f * u
        val r = min(max(radius + 10f * u, 46f * u), min(hx, hy))
        val whole = outlineLength(hx, hy, r) / u
        val head = (t / 12f) % 1f
        if (coil == 0) coil = GlUtil.program(VS, COIL)
        val skin = art("dragon_skin") ?: return
        quad(coil, box, 60f * u, cw, ch, o)
        GLES30.glUniform2f(at(coil, "uHalf"), hx, hy)
        GLES30.glUniform4f(at(coil, "uCoil"), r, u, head, t)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, skin.texture)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        val cx = (box.x0 + box.x1) / 2
        val cy = (box.y0 + box.y1) / 2
        fun place(s: Float, draw: (Float, Float, Float) -> Unit) {
            val a = onOutline(s - 9f / whole, hx, hy, r); val b = onOutline(s + 9f / whole, hx, hy, r); val m = onOutline(s, hx, hy, r)
            draw(cx + m[0], cy + m[1], atan2(b[1] - a[1], b[0] - a[0]))
        }
        place(head - 0.835f + 1f) { x, y, a -> picture("dragon_tail", x, y, a + Math.PI.toFloat(), u, -12f, -24f, 50f, 24f, cw, ch, o) }
        place(head + min(0.105f, 128f / whole)) { x, y, a ->
            picture("dragon_pearl", x, y, a, u * (1f + 0.06f * sin(t * 6.2831853f)), -30f, -44f, 30f, 26f, cw, ch, o) }
        place(head) { x, y, a ->
            val turn = a - 0.06f + 0.05f * sin(6.2831853f * t / 1.5f)
            picture("dragon_head", x + (7f * cos(turn) + 3f * sin(turn)) * u, y + (7f * sin(turn) - 3f * cos(turn)) * u, turn, u * 1.18f, -62f, -62f, 110f, 44f, cw, ch, o) }
    }

    fun release() {
        for (p in intArrayOf(race, coil, sprite)) if (p != 0) GLES30.glDeleteProgram(p)
        art.values.forEach { GLES30.glDeleteTextures(1, intArrayOf(it.texture), 0) }
        art.clear()
        GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
    }

    companion object {
        private const val RED = 0xFFFF1432.toInt()
        private const val BLUE = 0xFF1E4BFF.toInt()
        private const val GREEN = 0xFF12E08A.toInt()
        private const val JADE = 0xFF0FB4A0.toInt()

        /** How much is cut off each corner of a facecam of this size. */
        fun cutSize(w: Float, h: Float) = min(w, h) * 0.115f

        fun outlineLength(hx: Float, hy: Float, r: Float) = 4 * (hx - r + hy - r) + 2 * Math.PI.toFloat() * r

        /** The place [s] (0..1, clockwise from the middle of the top edge) on a rounded box, from its centre. */
        fun onOutline(s: Float, hx: Float, hy: Float, r: Float): FloatArray {
            val sx = hx - r; val sy = hy - r; val arc = r * (Math.PI / 2).toFloat(); val quarter = sx + arc + sy
            var d = (s - kotlin.math.floor(s)) * 4 * quarter
            val q = min((d / quarter).toInt(), 3)
            d -= q * quarter
            val t = if (q % 2 == 0) d else quarter - d       // from the middle of the top or bottom edge
            val x: Float; val y: Float
            if (t < sx) { x = t; y = hy }
            else if (t < sx + arc && r > 0f) { val a = (t - sx) / r; x = sx + r * sin(a); y = sy + r * cos(a) }
            else { x = hx; y = sy - (t - sx - arc) }
            return floatArrayOf(if (q < 2) x else -x, if (q == 0 || q == 3) -y else y)
        }

        private const val VS = """#version 300 es
uniform highp vec2 uCanvas;
uniform highp vec4 uQuad;
out highp vec2 vP;
void main() {
    vec2 k = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    vec2 p = mix(uQuad.xy, uQuad.zw, k);
    vP = p - (uQuad.xy + uQuad.zw) * 0.5;
    gl_Position = vec4(p.x / uCanvas.x * 2.0 - 1.0, 1.0 - p.y / uCanvas.y * 2.0, 0.0, 1.0);
}"""

        private const val EDGE = """
float edge(vec2 p, vec2 h, float r) {
    vec2 q = abs(p) - h + vec2(r);
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}
// distance along the outline from the middle of the top or bottom edge, and the length of one quarter
vec2 along(vec2 p, vec2 h, float r) {
    vec2 q = abs(p);
    vec2 s = h - vec2(r);
    float arc = r * 1.5707963;
    float t = q.x;
    if (q.x > s.x && q.y > s.y && r > 0.5) t = s.x + r * atan(q.x - s.x, q.y - s.y);
    else if (h.x - q.x < h.y - q.y) t = s.x + arc + max(s.y - q.y, 0.0);
    return vec2(min(t, s.x + arc + s.y), s.x + arc + s.y);
}
"""

        /** Shared with the picture's own mask, so both are cut in the same place. */
        const val OUTLINE = """
float outline(vec2 p, vec2 h, float r, float kind, float cut) {
    if (kind < 0.5) return edge(p, h, r);
    vec2 a = abs(p);
    vec2 q = a - h;
    float n = cut * 0.4;
    if (kind > 1.5 && kind < 2.5) {
        // the step gets softer away from the line, so the light around it has no hard edge
        float far = max(max(q.x, q.y), 0.0) + max(-max(q.x, q.y) - n, 0.0);
        q.y += n * clamp((h.x * 0.34 - a.x + far * 0.5) / (n + far), 0.0, 1.0);
        q.x += n * clamp((h.y * 0.30 - a.y + far * 0.5) / (n + far), 0.0, 1.0);
    }
    float c = (kind > 2.5 && p.x * p.y < 0.0) ? 0.0 : cut;
    return max(max(q.x, q.y), (q.x + q.y + c) * 0.70710678);
}
"""

        private const val RACE = """#version 300 es
precision highp float;
in highp vec2 vP;
uniform vec2 uHalf;
uniform vec4 uShape;
uniform vec4 uKind;
uniform vec3 uOne;
uniform vec3 uTwo;
uniform float uOpacity;
out vec4 outColor;
$EDGE$OUTLINE
float rnd(vec2 p) {
    vec3 q = fract(vec3(p.x, p.y, p.x) * 0.1031);
    q += vec3(dot(q, q.yzx + vec3(33.33)));
    return fract((q.x + q.y) * q.z);
}
vec2 rnd2(vec2 p) {
    vec3 q = fract(vec3(p.x, p.y, p.x) * vec3(0.1031, 0.1030, 0.0973));
    q += vec3(dot(q, q.yzx + vec3(33.33)));
    return fract((q.xx + q.yz) * q.zy);
}
float bump(vec2 p) {
    vec2 i = floor(p);
    vec2 f = p - i;
    vec2 u = f * f * (vec2(3.0) - 2.0 * f);
    float a = dot(rnd2(i) - vec2(0.5), f);
    float b = dot(rnd2(i + vec2(1.0, 0.0)) - vec2(0.5), f - vec2(1.0, 0.0));
    float c = dot(rnd2(i + vec2(0.0, 1.0)) - vec2(0.5), f - vec2(0.0, 1.0));
    float d = dot(rnd2(i + vec2(1.0, 1.0)) - vec2(0.5), f - vec2(1.0, 1.0));
    return 2.0 * mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}
vec3 hue(float t) {
    vec3 k = abs(fract(vec3(t) + vec3(0.0, 0.6666667, 0.3333333)) * 6.0 - vec3(3.0)) - vec3(1.0);
    k = clamp(k, 0.0, 1.0);
    return k * k * (vec3(3.0) - 2.0 * k);
}
float part(vec2 p, vec2 a, vec2 b) {
    vec2 e = b - a;
    vec2 v = p - a;
    vec2 q = v - e * clamp(dot(v, e) / max(dot(e, e), 0.0001), 0.0, 1.0);
    return dot(q, q);
}
// one moving dot of the net per cell; z = how bright it is
vec3 dotAt(vec2 c, float time) {
    vec2 r = rnd2(c + vec2(7.0, 3.0));
    float w = 0.10471976 * time;
    vec2 o = vec2(sin(w * floor(4.0 + r.x * 6.0) + r.y * 6.28), cos(w * floor(4.0 + r.y * 6.0) + r.x * 6.28));
    return vec3(c + vec2(0.5) + (r - vec2(0.5)) * 0.7 + o * 0.22, step(0.22, rnd(c)) * (0.7 + 0.3 * sin(w * 12.0 + r.x * 50.0)));
}
float joined(vec2 p, vec3 a, vec3 b, float th) {
    float far = distance(a.xy, b.xy);
    return a.z * b.z * (1.0 - smoothstep(0.7, 1.55, far)) * exp(-part(p, a.xy, b.xy) / th);
}
// Two lights race round the outline. style 0 = neon with a net of dots, 1 = electric energy.
// u = one drawing unit in pixels, more = the dots or the far sparks
vec4 race(vec2 p, vec2 h, float r, float kind, float cut, float u, float style, vec3 one, vec3 two, float rainbow, float time, float more) {
    float d = outline(p, h, r, kind, cut) / u;
    float line = max(u, 1.05) / u;
    if (d > 70.0) return vec4(0.0);
    vec2 on = p / max(max(abs(p.x) / h.x, abs(p.y) / h.y), 0.001);
    vec2 al = along(on, h, r);
    float s = p.x > 0.0 ? (p.y < 0.0 ? al.x : 2.0 * al.y - al.x) : (p.y > 0.0 ? 2.0 * al.y + al.x : 4.0 * al.y - al.x);
    s /= 4.0 * al.y;
    float lap = time / (style < 0.5 ? 6.0 : 12.0);
    float q = fract(s - lap) * 2.0;
    float f = fract(q);
    vec3 col = q < 1.0 ? one : two;
    vec3 before = q < 1.0 ? two : one;
    if (rainbow > 0.5) { col = hue(s + 2.0 * lap); before = col; }
    float head = style < 0.5 ? 1.6 : 1.4;
    float b = style < 0.5 ? 0.1 + 1.15 * pow(f, 1.35) + 0.35 * pow(f, 14.0) : 0.2 + 0.55 * f * sqrt(f) + 0.65 * pow(f, 9.0);
    // the soft light runs a little past the head of each trail
    vec3 light = col * b * (1.0 - 0.5 * smoothstep(0.92, 1.0, f)) + before * (head * 0.5 * (1.0 - smoothstep(0.0, 0.08, f)) + (style < 0.5 ? 0.1 : 0.2) * smoothstep(0.92, 1.0, f));
    float sharp = b * clamp((1.0 - f) * 60.0, 0.0, 1.0);
    float soft = 0.50 / (1.0 + d * d / 260.0) + 0.60 * exp(-d * d / 2600.0);
    soft *= 1.0 - smoothstep(26.0, 68.0, d);
    vec3 sum = light * (soft * (d < 0.0 ? 0.62 * (0.45 + 0.55 * exp(d * 0.03)) : 1.0));
    float hot = 0.0;
    if (style < 0.5) {
        float l = max(abs(d) - (0.35 + 1.05 * min(b, 1.0)), 0.0) / line;
        float core = sharp * (2.4 * exp(-l * l * 1.7) + exp(-l * 0.42) + 0.35 * exp(-l * 0.12)) + 0.32 * exp(-l * l * 3.0);
        core *= step(abs(d), 45.0);
        sum += col * core;
        hot = clamp((core - 1.1) * 0.42, 0.0, 0.8);
        if (more > 0.5 && d > 3.0) {
            vec2 g = p / (u * 25.0) + vec2(0.37, 0.21);
            vec2 c = floor(g);
            float th = 0.0011 * line * line;
            vec3 m = dotAt(c, time);
            vec3 e = dotAt(c + vec2(1.0, 0.0), time);
            vec3 w = dotAt(c - vec2(1.0, 0.0), time);
            vec3 n = dotAt(c - vec2(0.0, 1.0), time);
            vec3 v = dotAt(c + vec2(0.0, 1.0), time);
            float net = 0.0;
            net += exp(-dot(g - m.xy, g - m.xy) / (th * 4.0)) * m.z * 1.7;
            net += exp(-dot(g - e.xy, g - e.xy) / (th * 4.0)) * e.z * 1.7 + exp(-dot(g - w.xy, g - w.xy) / (th * 4.0)) * w.z * 1.7;
            net += exp(-dot(g - n.xy, g - n.xy) / (th * 4.0)) * n.z * 1.7 + exp(-dot(g - v.xy, g - v.xy) / (th * 4.0)) * v.z * 1.7;
            float lines = joined(g, m, e, th) + joined(g, m, w, th) + joined(g, m, n, th) + joined(g, m, v, th);
            for (int i = 0; i < 4; i++) {
                vec2 k = vec2(i < 2 ? -1.0 : 1.0, (i == 0 || i == 2) ? -1.0 : 1.0);
                vec3 o = dotAt(c + k, time);
                lines += joined(g, m, o, th) + joined(g, i < 2 ? w : e, (i == 0 || i == 2) ? n : v, th);
                net += exp(-dot(g - o.xy, g - o.xy) / (th * 4.0)) * o.z * 1.7;
            }
            net = min(net + lines * 0.8, 1.4) * smoothstep(3.0, 9.0, d) * (1.0 - smoothstep(38.0, 66.0, d));
            sum += (col * 0.30 + light * 1.3) * net;
        }
    } else {
        float gap = 8.0;
        float l1 = max(abs(d) - 0.55, 0.0) / line;
        float l2 = max(abs(d + gap) - 0.8, 0.0) / line;
        float core = 1.5 * exp(-l1 * l1 * 2.2) + 2.1 * exp(-l2 * l2 * 1.6) + 0.55 * exp(-l1 * 0.32) + 0.6 * exp(-l2 * 0.32);
        float wisp = 0.0;
        if (d > -26.0 && d < 60.0) {
            vec2 g = p / u * 0.05;
            float t = time * 0.55;
            float w1 = bump(g + vec2(t, -t * 0.7)) + 0.5 * bump(g * 2.0 - vec2(t * 1.3, t));
            float w2 = bump(g + vec2(40.0 - t * 0.8, 5.0 + t)) + 0.5 * bump(g * 2.0 + vec2(11.0 + t, t * 1.4));
            float busy = clamp(0.45 + 1.5 * bump(g * 0.5 + vec2(90.0 + t * 0.4, 3.0 - t * 0.3)), 0.0, 1.0);
            busy *= busy;
            float e1 = abs(d + gap * 0.5 - 15.0 * w1 * (1.0 + busy)) / line;
            float e2 = abs(d + gap * 0.5 - 15.0 * w2 * (1.0 + busy)) / line;
            float e3 = abs(d - 2.0 - 20.0 * (w1 - w2)) / line;
            vec3 t3 = vec3(1.0) / (vec3(1.0) + vec3(e1, e2, e3) * 1.15);
            core += dot(t3 * t3, vec3(1.25, 1.25, 1.7)) * (0.18 + 1.7 * busy);
            if (more > 0.5 && d > -14.0) {
                vec2 k = g * 0.8 + vec2(w1, w2) * 0.45;
                float a1 = max(1.0 - abs(bump(k + vec2(3.0, t * 0.5)) + 0.4 * bump(k * 2.0 + vec2(t, 9.0))) * 2.3, 0.0);
                float a2 = max(1.0 - abs(bump(k * 1.7 + vec2(31.0 - t * 0.6, 2.0))) * 2.6, 0.0);
                a1 *= a1; a1 *= a1; a1 = a1 * a1 * a1;
                a2 *= a2; a2 *= a2; a2 = a2 * a2 * a2;
                float dd = d + 5.0;
                float fall = exp(-(dd < 0.0 ? -dd * 2.4 : dd) / (4.5 + 11.0 * busy)) * (1.0 - smoothstep(38.0, 58.0, d));
                float mist = max(0.45 + 0.8 * w2, 0.0);
                wisp = fall * ((2.3 * a1 + 1.1 * a2) * (0.15 + 1.5 * busy) + 0.5 * mist * mist);
            }
        }
        core *= sharp * (d < -gap ? exp((d + gap) * 0.17) : 1.0) * step(d, 60.0);
        sum += col * core + light * (wisp * 2.0);
        hot = clamp((core - 0.95) * 0.5, 0.0, 1.0) + clamp(wisp * max(light.r, max(light.g, light.b)) * 1.5 - 0.8, 0.0, 1.0) * 0.45;
    }
    vec3 v = vec3(1.0) - exp((sum + vec3(hot)) * -1.25);
    return vec4(v, max(v.r, max(v.g, v.b)));
}
void main() { outColor = race(vP, uHalf, uShape.x, uShape.y, uShape.z, uShape.w, uKind.x, uOne, uTwo, uKind.y, uKind.z, uKind.w) * uOpacity; }"""

        private const val COIL = """#version 300 es
precision highp float;
in highp vec2 vP;
uniform vec2 uHalf;
uniform vec4 uCoil;
uniform sampler2D sTex;
uniform float uOpacity;
out vec4 outColor;
$EDGE
// The dragon's body lies on the outline: which spot of its skin (40 x 52 units) is at p.
// x, y = place in the skin picture 0..1, z = 1 on the body, w = the glow around it
vec4 coil(vec2 p, vec2 h, float r, float u, float headAt, float time) {
    float d = edge(p, h, r) / u;
    vec2 on = p / max(max(abs(p.x) / h.x, abs(p.y) / h.y), 0.001);
    vec2 al = along(on, h, r);
    float s = p.x > 0.0 ? (p.y < 0.0 ? al.x : 2.0 * al.y - al.x) : (p.y > 0.0 ? 2.0 * al.y + al.x : 4.0 * al.y - al.x);
    float whole = 4.0 * al.y / u;
    float back = fract(headAt - s / (4.0 * al.y)) * whole;
    float body = whole * 0.835;
    float k = 1.0 - back / body;
    float wide = k < 0.04 ? 2.0 + k * 120.0 : k < 0.25 ? 6.8 + (k - 0.04) * 36.0 : 14.4 + sin(k * 30.0) * 0.8;
    float v = (d - sin(k * 6.2831853 * floor(body / 146.0 + 0.5) + time * 2.0943951) * 6.5 * (1.0 - max(0.0, (k - 0.93) / 0.07))) * 14.4 / wide;
    float live = step(0.0, k);
    float l = max(abs(v) - 13.0, 0.0);
    return vec4(fract(-back / 40.0), clamp((34.0 - v) / 52.0, 0.0, 1.0), live * step(-17.0, v) * step(v, 33.5), live * exp(-l * 0.09) * 0.55 * (1.0 - smoothstep(20.0, 45.0, l)));
}
void main() {
    vec4 c = coil(vP, uHalf, uCoil.x, uCoil.y, uCoil.z, uCoil.w);
    vec4 skin = texture(sTex, c.xy) * c.z;
    vec4 glow = vec4(0.0, 0.85, 0.53, 1.0) * c.w;
    outColor = (skin + glow * (1.0 - skin.a)) * uOpacity;
}"""

        private const val SPRITE_VS = """#version 300 es
uniform highp vec2 uCanvas;
uniform highp vec4 uAt;
uniform highp vec4 uEdges;
uniform highp vec2 uFlip;
out highp vec2 vUv;
void main() {
    vec2 k = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    k.y = (k.y - 0.5) * 1.2 + 0.5;                       // spare room for the wave
    vec2 p = mix(uEdges.xy, uEdges.zw, k) * uFlip;
    p = vec2(p.x * uAt.z - p.y * uAt.w, p.x * uAt.w + p.y * uAt.z) + uAt.xy;
    vUv = k;
    gl_Position = vec4(p.x / uCanvas.x * 2.0 - 1.0, 1.0 - p.y / uCanvas.y * 2.0, 0.0, 1.0);
}"""

        private const val SPRITE = """#version 300 es
precision highp float;
in highp vec2 vUv;
uniform sampler2D sTex;
uniform vec4 uMove;
out vec4 outColor;
void main() {
    vec2 k = vUv;
    float bend = sin(k.x * 6.2 - uMove.y) * k.x;
    k.y -= bend * uMove.x;
    vec4 c = texture(sTex, clamp(k, 0.0, 1.0)) * step(abs(k.y - 0.5), 0.5);
    c.rgb *= 1.0 + (uMove.x > 0.0 ? 0.28 * cos(k.x * 6.2 - uMove.y) * k.x : 0.0);
    float s = (k.x + k.y * 0.18 - uMove.z) * 13.0;
    c.rgb = min(c.rgb + vec3(0.75 * exp(-s * s)) * c.a, vec3(c.a));
    outColor = c * uMove.w;
}"""
    }
}
