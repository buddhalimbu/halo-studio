package app.halostudio.compositor

import android.opengl.GLES11Ext
import android.opengl.GLES30
import app.halostudio.core.Beauty
import app.halostudio.core.FaceMap
import kotlin.math.hypot
import kotlin.math.max

/** Draws the camera picture once into a texture of its own with the face effects applied. */
class BeautyProgram {
    private val program = GlUtil.program(VS, FS)
    private val names = HashMap<String, Int>()
    private fun at(n: String) = names.getOrPut(n) { GLES30.glGetUniformLocation(program, n) }
    private val vao = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]

    /**
     * [f] in pixels of a [w] x [h] picture. [strength] 0..1 fades the effect when the face comes and goes.
     * The result has the same row order as the studio's other buffers (draw it with flipY = true).
     */
    fun draw(texture: Int, matrix: FloatArray, f: FaceMap, b: Beauty, strength: Float, light: Boolean, w: Int, h: Int) {
        val d = max(1f, hypot(f.eye1X - f.eye0X, f.eye1Y - f.eye0Y))
        val ax = (f.eye1X - f.eye0X) / d; val ay = (f.eye1Y - f.eye0Y) / d
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES30.glUniformMatrix4fv(at("uTexMatrix"), 1, false, matrix, 0)
        GLES30.glUniform2f(at("size"), w.toFloat(), h.toFloat())
        GLES30.glUniform2f(at("c"), f.faceX, f.faceY)
        GLES30.glUniform2f(at("a"), max(1f, f.faceW), max(1f, f.faceH))
        GLES30.glUniform2f(at("ax"), ax, ay)
        GLES30.glUniform2f(at("ay"), -ay, ax)
        GLES30.glUniform2f(at("e0"), f.eye0X, f.eye0Y)
        GLES30.glUniform2f(at("e1"), f.eye1X, f.eye1Y)
        GLES30.glUniform1f(at("er"), max(1f, f.eyeR))
        GLES30.glUniform2f(at("m"), f.mouthX, f.mouthY)
        GLES30.glUniform2f(at("mh"), max(1f, f.mouthW), f.mouthOpen)
        GLES30.glUniform3f(at("skin"), f.r, f.g, f.b)
        fun v(x: Float) = x.coerceIn(0f, 1f) * strength
        GLES30.glUniform4f(at("look0"), v(b.smooth), v(b.young), v(b.glow), v(b.eyes))
        GLES30.glUniform4f(at("face1"), v(b.slim), v(b.jaw), v(b.bigEyes), v(b.teeth))
        GLES30.glUniform1f(at("light"), if (light) 1f else 0f)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    fun release() { GLES30.glDeleteProgram(program); GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0) }

    private companion object {
        const val VS = """#version 300 es
uniform highp vec2 size;
out highp vec2 at;                     // pixels of the camera picture, top-left origin
void main() {
    vec2 k = vec2(float(gl_VertexID & 1), float(gl_VertexID >> 1));
    at = k * size;
    gl_Position = vec4(k.x * 2.0 - 1.0, 1.0 - k.y * 2.0, 0.0, 1.0);
}"""

        const val FS = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in highp vec2 at;
uniform samplerExternalOES sTex;
uniform mat4 uTexMatrix;
uniform highp vec2 size;
uniform vec2 c;
uniform vec2 a;
uniform vec2 ax;
uniform vec2 ay;
uniform vec2 e0;
uniform vec2 e1;
uniform float er;
uniform vec2 m;
uniform vec2 mh;
uniform vec3 skin;
uniform vec4 look0;     // smooth, young, glow, eyes
uniform vec4 face1;     // slim, jaw, bigger eyes, teeth
uniform float light;
out vec4 outColor;
vec4 tap(vec2 p) {
    vec2 s = clamp(p / size, 0.0, 1.0);
    return texture(sTex, (uTexMatrix * vec4(s.x, 1.0 - s.y, 0.0, 1.0)).xy);
}
float lum(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
float blob(vec2 d, vec2 ax, vec2 ay, vec2 r) { return length(vec2(dot(d, ax), dot(d, ay)) / max(r, vec2(1.0))); }
vec2 warp(vec2 p, vec2 c, vec2 a, vec2 ax, vec2 ay, vec2 e0, vec2 e1, float er, float slim, float jaw, float big) {
    vec2 q = p - c;
    float x = dot(q, ax);
    float y = dot(q, ay) / a.y;
    float reach = length(vec2(x / a.x / 1.5, y / 1.35));
    float close = 1.0 - smoothstep(0.55, 1.0, reach);
    float k = slim * 0.16 * smoothstep(-0.5, 0.35, y) + jaw * 0.16 * smoothstep(0.25, 0.9, y);
    p += ax * (x * k * close);
    vec2 d0 = p - e0;
    vec2 d1 = p - e1;
    float r0 = 1.0 - min(length(d0) / (er * 2.6), 1.0);
    float r1 = 1.0 - min(length(d1) / (er * 2.6), 1.0);
    return p - d0 * (big * 0.3 * r0 * r0) - d1 * (big * 0.3 * r1 * r1);
}
void main() {
    vec2 p = warp(at, c, a, ax, ay, e0, e1, er, face1.x, face1.y, face1.z);
    vec4 px = tap(p);
    vec3 col = px.rgb;
    vec2 q = p - c;
    float oval = 1.0 - smoothstep(0.80, 1.04, blob(q, ax, ay, a));
    float eye = min(blob(p - e0, ax, ay, vec2(er * 1.2, er * 0.58)), blob(p - e1, ax, ay, vec2(er * 1.2, er * 0.58)));
    float lips = blob(p - m, ax, ay, vec2(mh.x * 1.15, mh.y + mh.x * 0.34));
    float skinArea = oval * smoothstep(0.75, 1.25, eye) * smoothstep(0.7, 1.2, lips);
    float skinLum = max(lum(skin), 0.08);
    if (oval > 0.0) {
        float need = max(look0.x, max(look0.y * 0.85, look0.z * 0.4));
        vec3 avg = col;
        if (skinArea > 0.0 && need > 0.0) {
            float n = 1.0;
            for (int ring = 1; ring <= 3; ring++) {
                float on = (light > 0.5 && ring != 2) ? 0.0 : 1.0;
                if (on > 0.5) {
                    float rr = a.x * (0.012 + 0.022 * float(ring));
                    for (int k = 0; k < 8; k++) {
                        float ang = float(k) * 0.7853982 + float(ring) * 0.39;
                        vec3 t = tap(p + vec2(cos(ang), sin(ang)) * rr).rgb;
                        float w = 1.0 - smoothstep(0.14 + 0.10 * look0.y, 0.36 + 0.16 * look0.y, distance(t, col));
                        avg += t * w;
                        n += w;
                    }
                }
            }
            avg /= n;
        }
        // hair, brows and beard are much darker than this person's own skin: they keep their detail
        float area = skinArea * smoothstep(0.42, 0.68, lum(avg) / skinLum);
        vec3 detail = col - avg;
        float keep = max(smoothstep(0.12 + 0.07 * look0.y, 0.28 + 0.10 * look0.y, abs(lum(detail))), 0.16 * (1.0 - 0.5 * look0.y));
        vec3 done = avg + detail * mix(1.0, keep, need);
        float under = 1.0 - smoothstep(0.45, 1.0, min(blob(p - e0 - ay * er * 1.25, ax, ay, vec2(er * 1.4, er * 0.8)), blob(p - e1 - ay * er * 1.25, ax, ay, vec2(er * 1.4, er * 0.8))));
        float lift = clamp(skinLum / max(lum(done), 0.05), 1.0, 1.4);
        done *= mix(1.0, lift, under * look0.y * 0.6);
        done = mix(done, skin * (lum(done) / skinLum), 0.2 * look0.y);
        done = 1.0 - (1.0 - done) * (1.0 - avg * 0.24 * look0.z);
        col = mix(col, clamp(done, 0.0, 1.0), area);

        float hi = max(col.r, max(col.g, col.b));
        float lo = min(col.r, min(col.g, col.b));
        float pale = 1.0 - smoothstep(0.14, 0.36, hi - lo);
        float ball = 1.0 - smoothstep(0.75, 1.05, min(blob(p - e0, ax, ay, vec2(er, er * 0.5)), blob(p - e1, ax, ay, vec2(er, er * 0.5))));
        col += vec3(0.15, 0.15, 0.17) * (ball * pale * smoothstep(0.25, 0.55, lum(col)) * look0.w);
        float inside = (1.0 - smoothstep(0.8, 1.05, blob(p - m, ax, ay, vec2(mh.x * 0.95, max(mh.y, 1.0))))) * step(er * 0.12, mh.y);
        float tooth = inside * smoothstep(0.45, 0.8, lum(col) / skinLum) * (1.0 - smoothstep(0.10, 0.28, col.r - col.g));
        float white = min(1.0, (col.r + col.g) * 0.5 + 0.05);
        col = mix(col, vec3(white, white, white * 0.98), tooth * face1.w * 0.7);
    }
    outColor = vec4(col, 1.0);
}"""
    }
}
