package app.halostudio.compositor

import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Draws one textured quad with an antialiased shape mask (rectangle, rounded, circle),
 * optional border and opacity. One instance for camera/video textures (OES), one for bitmaps (2D).
 */
class LayerProgram(private val external: Boolean) {

    private val program: Int
    private val uCanvas: Int
    private val uQuad: Int
    private val uUv: Int
    private val uTexMatrix: Int
    private val uFlipY: Int
    private val uRot: Int
    private val uRadius: Int
    private val uBorder: Int
    private val uBorderColor: Int
    private val uOpacity: Int
    private val vao: Int

    init {
        val sampler = if (external) "samplerExternalOES" else "sampler2D"
        val ext = if (external) "#extension GL_OES_EGL_image_external_essl3 : require\n" else ""
        val vs = """#version 300 es
            layout(location = 0) in vec2 aCorner;          // 0..1
            uniform vec2 uCanvas;                           // output size, px
            uniform vec4 uQuad;                             // x0,y0,x1,y1 px, top-left origin
            uniform vec4 uUv;                               // u0,v0,u1,v1 source window, top-left origin
            uniform mat4 uTexMatrix;
            uniform float uFlipY;
            uniform int uRot;                               // quarter turns clockwise that make the buffer upright
            out vec2 vTex;
            out vec2 vLocal;
            void main() {
                vec2 p = mix(uQuad.xy, uQuad.zw, aCorner);
                gl_Position = vec4(p.x / uCanvas.x * 2.0 - 1.0, 1.0 - p.y / uCanvas.y * 2.0, 0.0, 1.0);
                vec2 uv = mix(uUv.xy, uUv.zw, aCorner);      // upright picture coords, top-left origin
                if (uRot == 1) uv = vec2(uv.y, 1.0 - uv.x);
                else if (uRot == 2) uv = vec2(1.0 - uv.x, 1.0 - uv.y);
                else if (uRot == 3) uv = vec2(1.0 - uv.y, uv.x);
                if (uFlipY > 0.5) uv.y = 1.0 - uv.y;
                vTex = (uTexMatrix * vec4(uv, 0.0, 1.0)).xy;
                vLocal = aCorner;
            }"""
        val fs = """#version 300 es
            $ext
            precision highp float;   // uQuad is shared with the vertex shader: precisions must match (Mali refuses to link otherwise)
            in vec2 vTex;
            in vec2 vLocal;
            uniform $sampler sTex;
            uniform vec4 uQuad;
            uniform float uRadius;
            uniform float uBorder;
            uniform vec4 uBorderColor;
            uniform float uOpacity;
            out vec4 outColor;
            void main() {
                vec2 size = uQuad.zw - uQuad.xy;
                vec2 p = (vLocal - 0.5) * size;
                float r = min(uRadius, 0.5 * min(size.x, size.y));
                vec2 q = abs(p) - (0.5 * size - vec2(r));
                float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;   // <0 inside
                float mask = clamp(0.5 - d, 0.0, 1.0);
                vec4 c = texture(sTex, vTex);
                if (uBorder > 0.0) {
                    float edge = clamp(d + uBorder + 0.5, 0.0, 1.0);
                    c = mix(c, uBorderColor, edge);
                }
                float a = c.a * mask * uOpacity;
                outColor = vec4(c.rgb * a, a);   // premultiplied
            }"""
        program = link(vs, fs)
        uCanvas = GLES30.glGetUniformLocation(program, "uCanvas")
        uQuad = GLES30.glGetUniformLocation(program, "uQuad")
        uUv = GLES30.glGetUniformLocation(program, "uUv")
        uTexMatrix = GLES30.glGetUniformLocation(program, "uTexMatrix")
        uFlipY = GLES30.glGetUniformLocation(program, "uFlipY")
        uRot = GLES30.glGetUniformLocation(program, "uRot")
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
        texture: Int, texMatrix: FloatArray, plan: DrawPlan, canvasW: Int, canvasH: Int, quarterTurns: Int,
        radiusPx: Float, borderPx: Float, borderArgb: Int, opacity: Float,
    ) {
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(if (external) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform2f(uCanvas, canvasW.toFloat(), canvasH.toFloat())
        GLES30.glUniform4f(uQuad, plan.x0, plan.y0, plan.x1, plan.y1)
        GLES30.glUniform4f(uUv, plan.u0, plan.v0, plan.u1, plan.v1)
        GLES30.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        // SurfaceTexture coordinates have a bottom-left origin; bitmaps uploaded with GLUtils are top-left
        GLES30.glUniform1f(uFlipY, if (external) 1f else 0f)
        GLES30.glUniform1i(uRot, quarterTurns)
        GLES30.glUniform1f(uRadius, radiusPx)
        GLES30.glUniform1f(uBorder, borderPx)
        GLES30.glUniform4f(uBorderColor,
            ((borderArgb shr 16) and 0xFF) / 255f, ((borderArgb shr 8) and 0xFF) / 255f,
            (borderArgb and 0xFF) / 255f, ((borderArgb ushr 24) and 0xFF) / 255f)
        GLES30.glUniform1f(uOpacity, opacity)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
    }

    private fun link(vsSrc: String, fsSrc: String): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vsSrc)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fsSrc)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, vs); GLES30.glAttachShader(p, fs)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link failed: ${GLES30.glGetProgramInfoLog(p)}" }
        GLES30.glDeleteShader(vs); GLES30.glDeleteShader(fs)
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src.trimIndent())
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(s)
            Log.e("LayerProgram", "shader error: $log")
            error("shader compile failed: $log")
        }
        return s
    }
}
