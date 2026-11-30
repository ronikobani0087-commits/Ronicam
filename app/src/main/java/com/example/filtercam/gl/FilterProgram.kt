package com.example.filtercam.gl

import android.opengl.GLES11Ext
import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** One shader program: camera OES texture -> sharpen -> LUT grade -> vignette. Create it in the GL context you draw in. */
class FilterProgram {
    private val prog = GlUtil.createProgram(VS, FS)
    private val aPos = GLES20.glGetAttribLocation(prog, "aPos")
    private val uMvp = GLES20.glGetUniformLocation(prog, "uMvp")
    private val uTexMatrix = GLES20.glGetUniformLocation(prog, "uTexMatrix")
    private val uCam = GLES20.glGetUniformLocation(prog, "uCam")
    private val uLut = GLES20.glGetUniformLocation(prog, "uLut")
    private val uTexel = GLES20.glGetUniformLocation(prog, "uTexel")
    private val uSharp = GLES20.glGetUniformLocation(prog, "uSharp")
    private val uVignette = GLES20.glGetUniformLocation(prog, "uVignette")

    private val quad: FloatBuffer = ByteBuffer.allocateDirect(32)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
        }

    fun draw(
        oesTex: Int, lutTex: Int, mvp: FloatArray, texMatrix: FloatArray,
        texW: Int, texH: Int, preset: FilterPreset
    ) {
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTex)
        GLES20.glUniform1i(uCam, 0)
        GLES20.glUniform1i(uLut, 1)
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniform2f(uTexel, 1f / texW, 1f / texH)
        GLES20.glUniform1f(uSharp, preset.sharpen)
        GLES20.glUniform1f(uVignette, preset.vignette)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 8, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
    }

    companion object {
        private const val VS = """
            attribute vec2 aPos;
            uniform mat4 uMvp;
            uniform mat4 uTexMatrix;
            varying vec2 vTex;
            varying vec2 vNdc;
            void main() {
                gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
                vTex = (uTexMatrix * vec4(aPos * 0.5 + 0.5, 0.0, 1.0)).xy;
                vNdc = gl_Position.xy;
            }
        """

        private const val FS = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            varying vec2 vTex;
            varying vec2 vNdc;
            uniform samplerExternalOES uCam;
            uniform sampler2D uLut;
            uniform vec2 uTexel;
            uniform float uSharp;
            uniform float uVignette;

            vec3 applyLut(vec3 c) {
                float b = c.b * 15.0;
                float b0 = floor(b);
                float b1 = min(b0 + 1.0, 15.0);
                float f = b - b0;
                float y = (c.g * 15.0 + 0.5) / 16.0;
                float x0 = (b0 * 16.0 + c.r * 15.0 + 0.5) / 256.0;
                float x1 = (b1 * 16.0 + c.r * 15.0 + 0.5) / 256.0;
                return mix(texture2D(uLut, vec2(x0, y)).rgb, texture2D(uLut, vec2(x1, y)).rgb, f);
            }

            void main() {
                vec3 c = texture2D(uCam, vTex).rgb;
                vec3 n = texture2D(uCam, vTex + vec2(uTexel.x, 0.0)).rgb
                       + texture2D(uCam, vTex - vec2(uTexel.x, 0.0)).rgb
                       + texture2D(uCam, vTex + vec2(0.0, uTexel.y)).rgb
                       + texture2D(uCam, vTex - vec2(0.0, uTexel.y)).rgb;
                c = clamp(c * (1.0 + 4.0 * uSharp) - n * uSharp, 0.0, 1.0);
                c = applyLut(c);
                float d = length(vNdc * vec2(0.85, 0.65));
                c *= 1.0 - uVignette * smoothstep(0.45, 1.25, d);
                gl_FragColor = vec4(c, 1.0);
            }
        """
    }
}
