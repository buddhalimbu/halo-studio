package app.halostudio.compositor

import android.opengl.GLES11Ext
import android.opengl.GLES30
import app.halostudio.core.ClothLine
import app.halostudio.core.GreenCloth
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Draws one textured quad with an antialiased shape mask (rectangle, rounded, circle), an
 * optional border and opacity. Output is premultiplied alpha.
 * One instance for live video textures (OES), one for bitmaps (2D).
 */
class LayerProgram(private val external: Boolean) {

    private val vao: Int
    /** Everything, and a short version without the extras: most layers need only that, and it is much less work. */
    private val whole: Gl
    private val plain: Gl?

    private class Gl(val program: Int) {

        val uCanvas = GLES30.glGetUniformLocation(program, "uCanvas")
        val uQuad = GLES30.glGetUniformLocation(program, "uQuad")
        val uUv = GLES30.glGetUniformLocation(program, "uUv")
        val uRot = GLES30.glGetUniformLocation(program, "uRot")
        val uTexMatrix = GLES30.glGetUniformLocation(program, "uTexMatrix")
        val uFlipY = GLES30.glGetUniformLocation(program, "uFlipY")
        val uRadius = GLES30.glGetUniformLocation(program, "uRadius")
        val uBorder = GLES30.glGetUniformLocation(program, "uBorder")
        val uBorderColor = GLES30.glGetUniformLocation(program, "uBorderColor")
        val uOpacity = GLES30.glGetUniformLocation(program, "uOpacity")
        val uBlur = GLES30.glGetUniformLocation(program, "uBlur")
        val uDim = GLES30.glGetUniformLocation(program, "uDim")
        val uFold = GLES30.glGetUniformLocation(program, "uFold")
        val uWipe = GLES30.glGetUniformLocation(program, "uWipe")
        val uCloth = GLES30.glGetUniformLocation(program, "uCloth")
        val uLine = GLES30.glGetUniformLocation(program, "uLine")
    }

    init {
        val sampler = if (external) "samplerExternalOES" else "sampler2D"
        val ext = if (external) "#extension GL_OES_EGL_image_external_essl3 : require" else ""
        val vs = """#version 300 es
layout(location = 0) in vec2 aCorner;   // 0..1
uniform vec2 uCanvas;                    // output size, px
uniform highp vec4 uQuad;                // x0,y0,x1,y1 px, top-left origin (same precision in both stages)
uniform vec4 uUv;                        // u0,v0,u1,v1 window in the upright picture, top-left origin
uniform int uRot;                        // clockwise picture rotation: 0,1,2,3 quarter turns
uniform mat4 uTexMatrix;
uniform float uFlipY;
uniform vec3 uFold;                      // angle (0 = off), 1 = hinge at the top, eye distance in px
out vec2 vTex;
out vec2 vLocal;
void main() {
    vec2 p = mix(uQuad.xy, uQuad.zw, aCorner);
    float w = 1.0;
    if (uFold.x != 0.0) {                            // turned back around its lower (or upper) edge
        float hinge = uFold.y > 0.5 ? uQuad.y : uQuad.w;
        float mid = 0.5 * (uQuad.x + uQuad.z);
        float away = p.y - hinge;
        w = 1.0 + abs(away) * sin(uFold.x) / uFold.z;
        p = vec2(mid + (p.x - mid) / w, hinge + away * cos(uFold.x) / w);
    }
    gl_Position = vec4((p.x / uCanvas.x * 2.0 - 1.0) * w, (1.0 - p.y / uCanvas.y * 2.0) * w, 0.0, w);
    vec2 d = mix(uUv.xy, uUv.zw, aCorner);          // displayed (upright) coordinates
    vec2 s = d;                                      // -> stored picture coordinates
    if (uRot == 1) s = vec2(d.y, 1.0 - d.x);
    else if (uRot == 2) s = vec2(1.0 - d.x, 1.0 - d.y);
    else if (uRot == 3) s = vec2(1.0 - d.y, d.x);
    if (uFlipY > 0.5) s.y = 1.0 - s.y;               // SurfaceTexture space is bottom-left origin
    vTex = (uTexMatrix * vec4(s, 0.0, 1.0)).xy;
    vLocal = aCorner;
}"""
        val fs = """#version 300 es
$ext
#define EXTRAS
precision highp float;   // pixel sizes; must also match uQuad's precision in the vertex stage
in vec2 vTex;
in vec2 vLocal;
uniform $sampler sTex;
uniform highp vec4 uQuad;
uniform float uRadius;
uniform float uBorder;
uniform vec4 uBorderColor;   // premultiplied
uniform float uOpacity;
uniform float uBlur;         // blur radius in texture units, 0 = off (the bars beside a fitted picture)
uniform float uDim;          // 0..1 darkening, used with the blur
uniform vec2 uWipe;          // light wipe: 0 = off, how far; darkening while folded
uniform vec3 uCloth;         // green cloth: 0 = off, 1 = green, 2 = blue; colours below y stay, above z go
uniform vec2 uLine;          // line around the person: width in canvas px, 1 = with a glow
out vec4 outColor;
float stays(vec3 c) {
    float m = uCloth.x > 1.5 ? c.b : c.g;
    float o = max(c.r, uCloth.x > 1.5 ? c.g : c.b);
    return 1.0 - smoothstep(uCloth.y, uCloth.z, (m - o) / max(m, 0.12));
}
void main() {
    vec2 size = uQuad.zw - uQuad.xy;
    vec2 p = (vLocal - 0.5) * size;
    float r = min(uRadius, 0.5 * min(size.x, size.y));
    vec2 q = abs(p) - (0.5 * size - vec2(r));
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;   // signed distance, <0 inside
    float mask = clamp(0.5 - d, 0.0, 1.0);
    vec4 c = texture(sTex, vTex);                                   // premultiplied (bitmaps) or opaque (video)
#ifdef EXTRAS
    float keep = 1.0;
    vec4 around = vec4(0.0);
    if (uCloth.x > 0.0) {
        keep = stays(c.rgb);
        if (uLine.x > 0.0) {
            vec2 px = dFdx(vTex) / dFdx(p.x);                       // one canvas pixel to the right, and down
            vec2 py = dFdy(vTex) / dFdy(p.y);
            if (keep < 0.99) {
                float ring = 0.0;
                for (int k = 0; k < 12; k++) {
                    float a = float(k) * 0.5235988;
                    ring += stays(textureLod(sTex, vTex + (px * cos(a) + py * sin(a)) * uLine.x, 0.0).rgb);
                }
                // two points of the ring must be on the person, so a single wrong pixel in the cloth gets no line
                float line = smoothstep(1.1, 2.4, ring);
                around = vec4(line);
                if (uLine.y > 0.5 && line < 1.0) {
                    float wider = ring;
                    for (int k = 0; k < 16; k++) {
                        float a = float(k) * 0.7853982 + (k < 8 ? 0.2 : 0.55);
                        wider += stays(textureLod(sTex, vTex + (px * cos(a) + py * sin(a)) * uLine.x * (k < 8 ? 2.0 : 3.4), 0.0).rgb);
                    }
                    float glow = clamp((wider - 1.0) / 12.0, 0.0, 1.0) * 0.9;
                    around += vec4(vec3(0.145, 0.85, 1.0) * glow, glow) * (1.0 - line);
                }
            }
        }
    }
    if (uBlur > 0.0) {
        // 25-tap disc with a per-pixel turn, so a few taps read as a soft blur instead of copies
        float a = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453) * 6.2831853;
        vec4 sum = c;
        float n = 1.0;
        for (int ring = 1; ring <= 3; ring++) {
            float rr = uBlur * float(ring) / 3.0;
            for (int k = 0; k < 8; k++) {
                float ang = a + float(k) * 0.7853982 + float(ring) * 0.39;
                sum += texture(sTex, vTex + vec2(cos(ang), sin(ang)) * rr);
                n += 1.0;
            }
        }
        c = sum / n;
        c.rgb *= (1.0 - uDim);
    }
    if (uCloth.x > 1.5) c.b = min(c.b, max(c.r, c.g));             // the cloth's light on hair and shoulders
    else if (uCloth.x > 0.5) c.g = min(c.g, max(c.r, c.b));
    if (uCloth.x > 0.0) c = c * keep + around * (1.0 - keep);
#endif
    if (uBorder > 0.0) c = mix(c, uBorderColor, clamp(d + uBorder + 0.5, 0.0, 1.0));
#ifdef EXTRAS
    if (uWipe.y > 0.0) c.rgb *= 1.0 - uWipe.y;
#endif
    outColor = c * (mask * uOpacity);
#ifdef EXTRAS
    if (uWipe.x > 0.0) {
        // everything left of a slanted line of light that runs over the picture
        float slant = 0.54 * size.y;
        float u = size.y / 222.0;                                   // sizes as in a 222 px high banner
        float edge = (size.x + slant + 60.0 * u) * uWipe.x - slant * vLocal.y;
        float to = vLocal.x * size.x - edge;                        // px, negative = already there
        float light = exp(-abs(to) / (16.0 * u)) * 0.6;
        float core = clamp(1.5 - abs(to) / (5.0 * u), 0.0, 1.0);
        outColor *= clamp(0.5 - to, 0.0, 1.0);
        float a = max(light, core) * uOpacity * mask;
        outColor = outColor * (1.0 - a) + vec4(mix(vec3(0.62, 0.86, 1.0), vec3(1.0), core), 1.0) * a;
    }
#endif
}"""
        whole = Gl(link(vs, fs))
        plain = runCatching { Gl(link(vs, fs.replace("#define EXTRAS", ""))) }.getOrNull()

        val corners = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        val buf = ByteBuffer.allocateDirect(corners.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(corners)
        buf.position(0)
        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0); vao = ids[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glGenBuffers(1, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, corners.size * 4, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)
    }

    fun draw(
        texture: Int, texMatrix: FloatArray, plan: DrawPlan, rotation: Int, canvasW: Int, canvasH: Int,
        radiusPx: Float, borderPx: Float, borderArgb: Int, opacity: Float,
        blur: Float = 0f, dim: Float = 0f,
        /** Texture rows start at the bottom (video frames, and pictures drawn into the studio's own buffers). */
        flipY: Boolean = external,
        /** The banner's light wipe: how far, 0..1; 0 = off. */
        wipe: Float = 0f,
        /** The banner's flip: how far it lies down, 0 = off .. 1 = flat; [foldTop] = around its upper edge. */
        fold: Float = 0f, foldTop: Boolean = false,
        /** Cuts the person out of a green cloth; [linePx] = how wide the line around them is. */
        cloth: GreenCloth? = null, linePx: Float = 0f,
    ) {
        val g = if (blur == 0f && dim == 0f && wipe == 0f && fold == 0f && cloth == null) plain ?: whole else whole
        GLES30.glUseProgram(g.program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(if (external) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform2f(g.uCanvas, canvasW.toFloat(), canvasH.toFloat())
        GLES30.glUniform4f(g.uQuad, plan.x0, plan.y0, plan.x1, plan.y1)
        GLES30.glUniform4f(g.uUv, plan.u0, plan.v0, plan.u1, plan.v1)
        GLES30.glUniform1i(g.uRot, ((rotation / 90) % 4 + 4) % 4)
        GLES30.glUniformMatrix4fv(g.uTexMatrix, 1, false, texMatrix, 0)
        GLES30.glUniform1f(g.uFlipY, if (flipY) 1f else 0f)

        GLES30.glUniform1f(g.uRadius, radiusPx)
        GLES30.glUniform1f(g.uBorder, borderPx)
        val a = ((borderArgb ushr 24) and 0xFF) / 255f
        GLES30.glUniform4f(g.uBorderColor,
            ((borderArgb shr 16) and 0xFF) / 255f * a, ((borderArgb shr 8) and 0xFF) / 255f * a,
            (borderArgb and 0xFF) / 255f * a, a)
        GLES30.glUniform1f(g.uOpacity, opacity)
        GLES30.glUniform1f(g.uBlur, blur)
        GLES30.glUniform1f(g.uDim, dim)
        GLES30.glUniform3f(g.uFold, fold * 1.5707964f, if (foldTop) 1f else 0f, minOf(canvasW, canvasH) * 1.11f)
        GLES30.glUniform2f(g.uWipe, wipe, fold * 0.55f)
        GLES30.glUniform3f(g.uCloth, cloth?.channel?.toFloat() ?: 0f, cloth?.from ?: 0f, cloth?.to ?: 1f)
        GLES30.glUniform2f(g.uLine, if (cloth == null || cloth.line == ClothLine.NONE) 0f else linePx, if (cloth?.line == ClothLine.GLOW) 1f else 0f)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    fun release() { GLES30.glDeleteProgram(whole.program); plain?.let { GLES30.glDeleteProgram(it.program) } }

    private fun link(vsSrc: String, fsSrc: String): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vsSrc)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fsSrc)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, vs); GLES30.glAttachShader(p, fs)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(p)
            GLES30.glDeleteProgram(p); GLES30.glDeleteShader(vs); GLES30.glDeleteShader(fs)
            error("program link failed: $log")
        }
        GLES30.glDeleteShader(vs); GLES30.glDeleteShader(fs)
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "shader compile failed: ${GLES30.glGetShaderInfoLog(s)}" }
        return s
    }
}
