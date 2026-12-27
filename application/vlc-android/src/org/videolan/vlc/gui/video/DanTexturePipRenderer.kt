/*
 * Dan player
 * Copyright (C) 2026 Daniel Iorga
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */

package org.videolan.vlc.gui.video

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Dan (2026-11-29): "TextureView HDR" - desenatorul PIP-ului.
 *
 * Decodorul (HW) nu scrie direct pe TextureView: un cadru 4K marcat HDR pus direct pe TextureView il face pe Android
 * sa-l converteasca HDR->SDR pe placa grafica - pe Nokia (Amlogic) ~0,7 s pe cadru = sacadare, pe Streamer (IMG)
 * refuzat = negru (log 29.11: "GrallocDataSpaceCoversion ... incompatible with YUV buffers").
 * Ca la calea clasica (gles2 din VLC, fluenta pe Nokia): decodorul scrie pe o textura a noastra, iar noi desenam
 * fiecare cadru pe TextureView la marimea PIP-ului, fara tratare HDR (decolorat), cu culoare mai vie
 * (saturatie x1.62, contrast x1.15).
 *
 * Totul pe firul propriu "DanTexPip". [start] da prin [onInput] (pe firul principal) suprafata pe care se muta
 * decodorul. [release] elibereaza tot, cu intarziere, ca decodorul sa apuce sa plece de pe suprafata noastra.
 */
class DanTexturePipRenderer(private val main: Handler,
                             // Dan (2026-12-01): culoarea ca parametru - "TextureView SDR" 1.62/1.15 (ca pana acum),
                             // "TextureView SDR separat" cu 20% mai mult (PopupManager.danTextureOn)
                             private val saturation: Float = 1.62f, private val contrast: Float = 1.15f,
                             private val onInput: (Surface) -> Unit) {

    private val thread = HandlerThread("DanTexPip").apply { start() }
    private val gl = Handler(thread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outSurface: Surface? = null
    private var inTexture: SurfaceTexture? = null
    private var inSurface: Surface? = null
    private var texId = 0
    private var program = 0
    private var width = 1
    private var height = 1
    private val texMatrix = FloatArray(16)
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)); position(0) }

    /** TextureView-ul are suprafata gata: pornim desenatorul pe ea. */
    fun start(out: SurfaceTexture, w: Int, h: Int) = gl.post {
        try {
            width = w; height = h
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            EGL14.eglInitialize(eglDisplay, v, 0, v, 1)
            val configs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            EGL14.eglChooseConfig(eglDisplay, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE), 0, configs, 0, 1, n, 0)
            eglConfig = configs[0]
            eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
                    intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            val s = Surface(out)
            outSurface = s
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, s, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            program = buildProgram()
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            texId = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val st = SurfaceTexture(texId)
            st.setOnFrameAvailableListener({ draw() }, gl)
            inTexture = st
            val input = Surface(st)
            inSurface = input
            // primul cadru negru, pana vine filmul
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            main.post { onInput(input) }
        } catch (e: Exception) {
            Log.e(TAG, "TextureView HDR: desenatorul nu a pornit", e)
        }
    }

    fun resize(w: Int, h: Int) = gl.post { width = w; height = h }

    /** TextureView-ul are iar suprafata (ex. trecere intre ecrane): desenatorul se leaga de ea, fara repornire. */
    fun setOutput(out: SurfaceTexture, w: Int, h: Int) = gl.post {
        try {
            releaseOutput()
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return@post
            width = w; height = h
            val s = Surface(out)
            outSurface = s
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, s, intArrayOf(EGL14.EGL_NONE), 0)
        } catch (e: Exception) {
            Log.w(TAG, "TextureView HDR: suprafata noua refuzata: ${e.message}")
        }
    }

    /**
     * TextureView-ul isi pierde suprafata: nu mai desenam pe ea. FARA asteptare pe firul principal (interfata nu se
     * mai blocheaza); suprafata o eliberam noi, dupa ce desenatorul a lasat-o (onSurfaceTextureDestroyed -> false).
     */
    fun outputDestroyed(out: SurfaceTexture) = gl.post {
        releaseOutput()
        try { out.release() } catch (_: Exception) {}
    }

    /** Eliberare totala, cu intarziere: decodorul se muta intai inapoi pe strat (la urmatorul cadru). */
    fun release() {
        gl.postDelayed({
            releaseOutput()
            inTexture?.setOnFrameAvailableListener(null)
            inSurface?.release(); inSurface = null
            inTexture?.release(); inTexture = null
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                // fara eglTerminate: ecranul EGL e comun in proces (si interfata Android deseneaza pe el)
            }
            eglContext = EGL14.EGL_NO_CONTEXT
            eglDisplay = EGL14.EGL_NO_DISPLAY
            thread.quitSafely()
        }, 1000)
    }

    private fun releaseOutput() {
        if (eglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            eglSurface = EGL14.EGL_NO_SURFACE
        }
        outSurface?.release(); outSurface = null
    }

    private fun draw() {
        val st = inTexture ?: return
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            // fara iesire: cadrul tot trebuie consumat, altfel decodorul ramane fara buffere
            try { if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, eglContext)
                st.updateTexImage() } } catch (_: Exception) {}
            return
        }
        try {
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTex"), 1, false, texMatrix, 0)
            val aPos = GLES20.glGetAttribLocation(program, "aPos")
            val aUv = GLES20.glGetAttribLocation(program, "aUv")
            quad.position(0)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(aPos)
            quad.position(2)
            GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(aUv)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        } catch (e: Exception) {
            Log.w(TAG, "TextureView HDR: cadru nedesenat: ${e.message}")
        }
    }

    private fun buildProgram(): Int {
        val vs = """
            attribute vec4 aPos;
            attribute vec4 aUv;
            uniform mat4 uTex;
            varying vec2 vUv;
            void main() { gl_Position = aPos; vUv = (uTex * aUv).xy; }
        """.trimIndent()
        // culoare mai vie: saturatie x1.62 (Dan 29.11: +20%) (luminanta BT.709) + contrast x1.15 centrat pe gri mediu
        val fs = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vUv;
            uniform samplerExternalOES uSampler;
            void main() {
                vec3 c = texture2D(uSampler, vUv).rgb;
                float y = dot(c, vec3(0.2126, 0.7152, 0.0722));
                c = mix(vec3(y), c, ${saturation});
                c = (c - 0.5) * ${contrast} + 0.5;
                gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
            }
        """.trimIndent()
        fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        return p
    }

    companion object { private const val TAG = "VLC/PopupManager" }
}
