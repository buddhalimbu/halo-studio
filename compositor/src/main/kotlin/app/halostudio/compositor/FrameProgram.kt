package app.halostudio.compositor

import android.opengl.GLES30
import app.halostudio.core.FacecamFrame
import app.halostudio.core.FrameStyle
import kotlin.math.max
import kotlin.math.min

/**
 * Draws a facecam frame around a box. The frame is worked out from the box's own size and corner
 * radius for every pixel, so it follows any size and shape without stretching.
 */
class FrameProgram {
    private val program = GlUtil.program(VS, FS)
    private val uCanvas = GLES30.glGetUniformLocation(program, "uCanvas")
    private val uQuad = GLES30.glGetUniformLocation(program, "uQuad")
    private val uHalf = GLES30.glGetUniformLocation(program, "uHalf")
    private val uRound = GLES30.glGetUniformLocation(program, "uRound")
    private val uWide = GLES30.glGetUniformLocation(program, "uWide")
    private val uLook = GLES30.glGetUniformLocation(program, "uLook")
    private val uTint = GLES30.glGetUniformLocation(program, "uTint")
    private val uTime = GLES30.glGetUniformLocation(program, "uTime")
    private val uOpacity = GLES30.glGetUniformLocation(program, "uOpacity")
    private val vao = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]

    /** [seconds] only needs to keep counting; every movement repeats within a minute. */
    fun draw(f: FacecamFrame, box: DrawPlan, radius: Float, canvasW: Int, canvasH: Int, opacity: Float, seconds: Float) {
        val w = thickness(f, box)
        val room = if (f.style == FrameStyle.NEON) w * 2.6f else 1f   // the glow reaches outside the box
        GLES30.glUseProgram(program)
        GLES30.glUniform2f(uCanvas, canvasW.toFloat(), canvasH.toFloat())
        GLES30.glUniform4f(uQuad, box.x0 - room, box.y0 - room, box.x1 + room, box.y1 + room)
        GLES30.glUniform2f(uHalf, box.width / 2, box.height / 2)
        GLES30.glUniform1f(uRound, min(radius, min(box.width, box.height) / 2))
        GLES30.glUniform1f(uWide, w)
        GLES30.glUniform1f(uLook, f.style.code.toFloat())
        GLES30.glUniform3f(uTint, (f.color shr 16 and 255) / 255f, (f.color shr 8 and 255) / 255f, (f.color and 255) / 255f)
        GLES30.glUniform1f(uTime, if (f.animated) seconds else 0f)
        GLES30.glUniform1f(uOpacity, opacity)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    fun release() { GLES30.glDeleteProgram(program); GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0) }

    companion object {
        /** The frame gets thicker and thinner with the facecam. */
        fun thickness(f: FacecamFrame, box: DrawPlan): Float {
            val side = min(box.width, box.height)
            val k = if (f.style == FrameStyle.NEPALI) 0.085f else 0.04f
            return max(3f, min(side * k * f.size.coerceIn(0.4f, 2.5f), side * 0.2f))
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

        private const val FS = """#version 300 es
precision highp float;
in highp vec2 vP;
uniform vec2 uHalf;
uniform float uRound;
uniform float uWide;
uniform float uLook;
uniform vec3 uTint;
uniform float uTime;
uniform float uOpacity;
out vec4 outColor;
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
vec3 wheel(float t) {
    vec3 a = vec3(1.0, 0.24, 0.43);
    vec3 b = vec3(1.0, 0.70, 0.18);
    vec3 c = vec3(0.21, 0.84, 0.54);
    vec3 d = vec3(0.18, 0.61, 1.0);
    vec3 e = vec3(0.64, 0.36, 1.0);
    float x = fract(t) * 5.0;
    vec3 o = mix(a, b, clamp(x, 0.0, 1.0));
    o = mix(o, c, clamp(x - 1.0, 0.0, 1.0));
    o = mix(o, d, clamp(x - 2.0, 0.0, 1.0));
    o = mix(o, e, clamp(x - 3.0, 0.0, 1.0));
    return mix(o, a, clamp(x - 4.0, 0.0, 1.0));
}
vec4 frame(vec2 p, vec2 h, float r, float w, float look, vec3 tint, float time) {
    float d = edge(p, h, r);
    float band = clamp(0.5 - d, 0.0, 1.0) * clamp(d + w + 0.5, 0.0, 1.0);
    float turn = atan(p.y, p.x) / 6.2831853;
    if (look < 1.5) {
        float l = abs(d + w * 0.5) - w * 0.18;
        float core = clamp(0.5 - l, 0.0, 1.0);
        float glow = exp(-max(l, 0.0) / max(w * 0.55, 1.0)) * (0.72 + 0.28 * cos(6.2831853 * (turn * 2.0 - time / 4.0)));
        glow *= 1.0 - smoothstep(w * 1.6, w * 2.4, l);
        float al = max(core, glow * 0.95);
        return vec4(mix(tint, vec3(1.0), core * 0.8) * al, al);
    }
    if (look < 2.5) return vec4(wheel(turn - time / 12.0) * band, band);
    if (look < 3.5) {
        vec2 s = along(p, h, r);
        float mid = h.x - r + r * 0.7853982;
        float len = min(h.x, h.y) * (0.42 + 0.05 * sin(6.2831853 * time / 3.0)) + r * 0.4;
        float corner = clamp(len - abs(s.x - mid) + 0.5, 0.0, 1.0);
        bool main1 = p.x * p.y > 0.0;
        float thin = clamp(0.5 - d, 0.0, 1.0) * clamp(d + w * 0.6 + 0.5, 0.0, 1.0);
        float al = corner * (main1 ? band : thin);
        return vec4((main1 ? tint : vec3(1.0)) * al, al);
    }
    if (look < 4.5) {
        float x = (p.x + p.y) / (h.x + h.y);
        vec3 g = mix(vec3(0.56, 0.36, 0.07), vec3(1.0, 0.90, 0.62), pow(0.5 + 0.5 * sin(x * 7.0 + 0.6), 1.4));
        float shine = (x - (fract(time / 5.0) * 5.0 - 1.6)) * 5.0;
        g = mix(g, vec3(1.0, 0.99, 0.93), exp(-shine * shine) * 0.9);
        g *= 1.0 - 0.55 * smoothstep(w * 0.80, w * 0.92, -d);
        return vec4(g * band, band);
    }
    if (look < 5.5) {
        float al = clamp(0.5 - d, 0.0, 1.0) * clamp(d + w * 0.3 + 0.5, 0.0, 1.0);
        return vec4(tint * al, al);
    }
    vec2 s = along(p, h, r);
    float n = max(floor(s.y / (w * 0.75) + 0.5), 1.0);
    float u = s.x / s.y * n;
    float v = -d / w;
    float cell = mod(floor(u), 4.0);
    vec3 yarn = cell < 0.5 ? vec3(1.0) : cell < 1.5 ? vec3(0.95, 0.70, 0.16) : cell < 2.5 ? vec3(1.0) : vec3(0.08, 0.19, 0.43);
    float tri = clamp((1.0 - abs(2.0 * fract(u) - 1.0) - (v - 0.08) / 0.66) * w * 0.35 + 0.5, 0.0, 1.0) * step(0.08, v);
    vec3 cloth = mix(vec3(0.70, 0.12, 0.17), yarn, tri);
    cloth = mix(cloth, vec3(1.0), smoothstep(0.86, 0.90, v));
    return vec4(cloth * band, band);
}
void main() { outColor = frame(vP, uHalf, uRound, uWide, uLook, uTint, uTime) * uOpacity; }"""
    }
}
