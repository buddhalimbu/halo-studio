package app.halostudio.compositor

import android.opengl.GLES11Ext
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Draws one textured quad with an antialiased shape mask (rectangle, rounded, circle), an
 * optional border and opacity. Output is premultiplied alpha.
 * One instance for live video textures (OES), one for bitmaps (2D).
 */
class LayerProgram(private val external: Boolean) {

    private val program: Int
    private val uCanvas: Int
    private val uQuad: Int
    private val uUv: Int
    private val uRot: Int
    private val uTexMatrix: Int
    private val uFlipY: Int
    private val uRadius: Int
    private val uBorder: Int
    private val uBorderColor: Int
    private val uOpacity: Int
    private val vao: Int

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
out vec2 vTex;
out vec2 vLocal;
void main() {
    vec2 p = mix(uQuad.xy, uQuad.zw, aCorner);
    gl_Position = vec4(p.x / uCanvas.x * 2.0 - 1.0, 1.0 - p.y / uCanvas.y * 2.0, 0.0, 1.0);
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
precision highp float;   // pixel sizes; must also match uQuad's precision in the vertex stage
in vec2 vTex;
in vec2 vLocal;
uniform $sampler sTex;
uniform highp vec4 uQuad;
uniform float uRadius;
uniform float uBorder;
uniform vec4 uBorderColor;   // premultiplied
uniform float uOpacity;
out vec4 outColor;
void main() {
    vec2 size = uQuad.zw - uQuad.xy;
    vec2 p = (vLocal - 0.5) * size;
    float r = min(uRadius, 0.5 * min(size.x, size.y));
    vec2 q = abs(p) - (0.5 * size - vec2(r));
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;   // signed distance, <0 inside
    float mask = clamp(0.5 - d, 0.0, 1.0);
    vec4 c = texture(sTex, vTex);                                   // premultiplied (bitmaps) or opaque (video)
    if (uBorder > 0.0) c = mix(c, uBorderColor, clamp(d + uBorder + 0.5, 0.0, 1.0));
    outColor = c * (mask * uOpacity);
}"""
        program = link(vs, fs)
        uCanvas = GLES30.glGetUniformLocation(program, "uCanvas")
        uQuad = GLES30.glGetUniformLocation(program, "uQuad")
        uUv = GLES30.glGetUniformLocation(program, "uUv")
        uRot = GLES30.glGetUniformLocation(program, "uRot")
        uTexMatrix = GLES30.glGetUniformLocation(program, "uTexMatrix")
        uFlipY = GLES30.glGetUniformLocation(program, "uFlipY")
        uRadius = GLES30.glGetUniformLocation(program, "uRadius")
        uBorder = GLES30.glGetUniformLocation(program, "uBorder")
        uBorderColor = GLES30.glGetUniformLocation(program, "uBorderColor")
        uOpacity = GLES30.glGetUniformLocation(program, "uOpacity")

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
    ) {
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(if (external) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform2f(uCanvas, canvasW.toFloat(), canvasH.toFloat())
        GLES30.glUniform4f(uQuad, plan.x0, plan.y0, plan.x1, plan.y1)
        GLES30.glUniform4f(uUv, plan.u0, plan.v0, plan.u1, plan.v1)
        GLES30.glUniform1i(uRot, ((rotation / 90) % 4 + 4) % 4)
        GLES30.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES30.glUniform1f(uFlipY, if (external) 1f else 0f)
        GLES30.glUniform1f(uRadius, radiusPx)
        GLES30.glUniform1f(uBorder, borderPx)
        val a = ((borderArgb ushr 24) and 0xFF) / 255f
        GLES30.glUniform4f(uBorderColor,
            ((borderArgb shr 16) and 0xFF) / 255f * a, ((borderArgb shr 8) and 0xFF) / 255f * a,
            (borderArgb and 0xFF) / 255f * a, a)
        GLES30.glUniform1f(uOpacity, opacity)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    fun release() = GLES30.glDeleteProgram(program)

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
