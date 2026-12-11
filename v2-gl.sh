#!/usr/bin/env bash
set -euo pipefail
D=app/src/main/java/com/openfilm/cam
mkdir -p "$D"

cat > "$D/Shaders.kt" <<'OF_SHADERS'
package com.openfilm.cam

/** GLSL ES 1.00 source (runs on an ES 3.0 context, links everywhere). */
object Shaders {

    const val QUAD_VS = """
precision highp float;
attribute vec2 aPos;
varying vec2 vTex;
void main() {
    vTex = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    const val OES_FS = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vTex;
uniform samplerExternalOES uExt;
uniform mat4 uST;
uniform mat3 uRot;
uniform vec2 uCover;
uniform sampler2D uLut;
uniform float uUseLut;
uniform float uLutIntensity;
uniform float uExposure;
uniform float uContrast;
uniform float uSaturation;
uniform float uWarmth;
uniform float uFade;

vec3 atlas(vec3 c) {
    float b = clamp(c.b, 0.0, 0.9999) * 64.0;
    float tile = floor(b);
    vec2 origin = vec2(mod(tile, 8.0), floor(tile / 8.0)) * 64.0;
    vec2 pq = clamp(c.rg, 0.0, 1.0) * 63.0;
    return texture2D(uLut, (origin + 0.5 + pq) / 512.0).rgb;
}

void main() {
    vec3 p = uRot * vec3(vTex, 1.0);
    vec2 q = (p.xy - 0.5) * uCover + 0.5;
    vec2 uv = (uST * vec4(q, 0.0, 1.0)).xy;

    vec3 c = texture2D(uExt, uv).rgb;

    c *= exp2(uExposure);
    c = (c - 0.5) * uContrast + 0.5;
    float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
    c = mix(vec3(l), c, uSaturation);
    c.r += uWarmth * 0.045;
    c.b -= uWarmth * 0.045;
    c = mix(c, c * 0.86 + 0.10, uFade);

    if (uUseLut > 0.5) {
        c = mix(c, atlas(clamp(c, 0.0, 1.0)), uLutIntensity);
    }

    gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""

    const val BRIGHT_FS = """
precision mediump float;
varying vec2 vTex;
uniform sampler2D uImage;
uniform float uThreshold;
uniform vec3 uTint;
void main() {
    vec3 c = texture2D(uImage, vTex).rgb;
    float l = max(c.r, max(c.g, c.b));
    float m = clamp((l - uThreshold) / max(1.0 - uThreshold, 0.001), 0.0, 1.0);
    gl_FragColor = vec4(c * m * uTint, 1.0);
}
"""

    const val BLUR_FS = """
precision mediump float;
varying vec2 vTex;
uniform sampler2D uImage;
uniform vec2 uDir;
void main() {
    vec3 s = texture2D(uImage, vTex).rgb * 0.2270270270;
    s += (texture2D(uImage, vTex + uDir * 1.3846153846).rgb
        + texture2D(uImage, vTex - uDir * 1.3846153846).rgb) * 0.3162162162;
    s += (texture2D(uImage, vTex + uDir * 3.2307692308).rgb
        + texture2D(uImage, vTex - uDir * 3.2307692308).rgb) * 0.0702702703;
    gl_FragColor = vec4(s, 1.0);
}
"""

    const val COMPOSITE_FS = """
precision mediump float;
varying vec2 vTex;
uniform sampler2D uSharp;
uniform sampler2D uHalo;
uniform vec2 uTexel;
uniform float uHalation;
uniform float uGrain;
uniform float uGrainSize;
uniform float uVigAmount;
uniform float uVigInner;
uniform float uVigOuter;
uniform float uDispersion;
uniform float uSoftness;
uniform float uTime;
uniform float uAspect;

float hash(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);
}

void main() {
    vec2 d = vTex - 0.5;
    float spread = uDispersion * 2.0;

    vec3 c;
    c.r = texture2D(uSharp, vTex + d * spread * 0.004).r;
    c.g = texture2D(uSharp, vTex).g;
    c.b = texture2D(uSharp, vTex - d * spread * 0.004).b;

    c += texture2D(uHalo, vTex).rgb * uHalation;

    if (uSoftness > 0.0) {
        vec3 s = texture2D(uSharp, vTex + vec2(uTexel.x, 0.0)).rgb
               + texture2D(uSharp, vTex - vec2(uTexel.x, 0.0)).rgb
               + texture2D(uSharp, vTex + vec2(0.0, uTexel.y)).rgb
               + texture2D(uSharp, vTex - vec2(0.0, uTexel.y)).rgb;
        c = mix(c, s * 0.25, uSoftness);
    }

    float g = hash(floor(vTex * 512.0 / max(uGrainSize, 0.25)) + uTime);
    c += (g - 0.5) * uGrain * 0.30;

    float r = length(d * vec2(uAspect, 1.0));
    c *= 1.0 - smoothstep(uVigInner, uVigOuter, r) * uVigAmount;

    gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
}
"""
}
OF_SHADERS

cat > "$D/GlCameraView.kt" <<'OF_GLV'
package com.openfilm.cam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Log
import android.view.SurfaceHolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Preview + effect chain + still capture.
 *
 * The render target is always exactly screen sized. Rotation and the aspect
 * crop happen while sampling, never by resizing targets, so the final
 * glBlitFramebuffer is a plain 1:1 copy.
 */
class GlCameraView(context: Context) : GLSurfaceView(context) {

    interface Callbacks {
        fun onCameraTextureReady(st: SurfaceTexture)
        fun onCapture(bitmap: Bitmap)
        fun onError(message: String)
    }

    var callbacks: Callbacks? = null
    private val renderer = ChainRenderer()

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        setRenderer(renderer)
        setRenderMode(RENDERMODE_WHEN_DIRTY)
        holder.setFormat(android.graphics.PixelFormat.OPAQUE)
    }

    fun submitLook(look: Look?, lutBytes: ByteArray?, master: Float) {
        queueEvent { renderer.setLook(look?.scaled(master), lutBytes) }
    }

    fun requestStill() {
        queueEvent { renderer.beginCapture() }
        requestRender()
    }

    fun setSensorOrientation(deg: Int) {
        queueEvent {
            renderer.sensorOrientation = deg
            renderer.dirtyMatrices = true
        }
        requestRender()
    }

    fun setPreviewSize(width: Int, height: Int) {
        queueEvent {
            renderer.texW = width
            renderer.texH = height
            renderer.dirtyMatrices = true
        }
        requestRender()
    }

    fun cycleRotation() {
        queueEvent {
            renderer.rotationStep = (renderer.rotationStep + 90) % 360
            renderer.dirtyMatrices = true
        }
        requestRender()
    }

    fun frameReady() = requestRender()

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        renderer.shutdown()
        super.surfaceDestroyed(holder)
    }

    // ---------------------------------------------------------------- renderer
    private inner class ChainRenderer : Renderer {

        private val stMatrix = FloatArray(16)
        private val rotMatrix = FloatArray(9)
        private val cover = floatArrayOf(1f, 1f)

        var texW = 1920
        var texH = 1440
        var sensorOrientation = 90
        var rotationStep = 0
        var dirtyMatrices = true

        private var w = 1
        private var h = 1

        private val pGrade = Program(Shaders.QUAD_VS, Shaders.OES_FS)
        private val pBright = Program(Shaders.QUAD_VS, Shaders.BRIGHT_FS)
        private val pBlur = Program(Shaders.QUAD_VS, Shaders.BLUR_FS)
        private val pComposite = Program(Shaders.QUAD_VS, Shaders.COMPOSITE_FS)

        private var vbo = 0
        private var oesTex = 0
        private var lutTex = 0
        private var hasLut = false

        private var surfaceTexture: SurfaceTexture? = null
        private var pendingLut: ByteArray? = null
        private var lookDirty = false

        private var look: Look? = null
        private var lutLoadedFor: String? = null
        private var captureRequested = false

        private val fboGrade = Target()
        private val fboBright = Target()
        private val fboHaloA = Target()
        private val fboHaloB = Target()
        private val fboOut = Target()

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glDisable(GLES30.GL_BLEND)

            pGrade.ensureBuilt()
            pBright.ensureBuilt()
            pBlur.ensureBuilt()
            pComposite.ensureBuilt()

            vbo = buildQuad()
            makeOesTexture()
            makeNeutralLut()
            dirtyMatrices = true
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            w = width
            h = height
            fboGrade.alloc(w, h)
            fboBright.alloc(w / 2, h / 2)
            fboHaloA.alloc(w / 2, h / 2)
            fboHaloB.alloc(w / 2, h / 2)
            fboOut.alloc(w, h)
            dirtyMatrices = true
        }

        fun shutdown() {
            surfaceTexture?.release()
            surfaceTexture = null
            fboGrade.free()
            fboBright.free()
            fboHaloA.free()
            fboHaloB.free()
            fboOut.free()
            if (vbo != 0) {
                GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
                vbo = 0
            }
            pGrade.free()
            pBright.free()
            pBlur.free()
            pComposite.free()
        }

        // ------------------------------------------------------------ look state
        fun setLook(newLook: Look?, lutBytes: ByteArray?) {
            look = newLook
            if (newLook?.lutPath != lutLoadedFor) {
                lutLoadedFor = newLook?.lutPath
                if (lutBytes != null) {
                    pendingLut = lutBytes
                    lookDirty = true
                } else {
                    pendingLut = null
                    hasLut = false
                }
            }
        }

        fun beginCapture() {
            captureRequested = true
        }

        private fun makeOesTexture() {
            val t = IntArray(1)
            GLES30.glGenTextures(1, t, 0)
            oesTex = t[0]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

            val st = SurfaceTexture(oesTex)
            st.setOnFrameAvailableListener { requestRender() }
            surfaceTexture = st
            post { callbacks?.onCameraTextureReady(st) }
        }

        private fun makeNeutralLut() {
            if (lutTex == 0) {
                val t = IntArray(1)
                GLES30.glGenTextures(1, t, 0)
                lutTex = t[0]
            }
            val px = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            px.eraseColor(0xFFFFFFFF.toInt())
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutTex)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, px, 0)
            px.recycle()
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            hasLut = false
            lookDirty = false
        }

        private fun uploadLut(bytes: ByteArray) {
            val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            if (bmp == null) {
                makeNeutralLut()
                return
            }
            if (lutTex == 0) {
                val t = IntArray(1)
                GLES30.glGenTextures(1, t, 0)
                lutTex = t[0]
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutTex)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            hasLut = bmp.width == 512 && bmp.height == 512
            if (!hasLut) Log.w(TAG, "LUT " + bmp.width + "x" + bmp.height + " is not a 512x512 atlas")
            bmp.recycle()
            lookDirty = false
        }

        // -------------------------------------------------------------- matrices
        private fun recomputeMatrices() {
            val deg = ((sensorOrientation + rotationStep) % 360 + 360) % 360
            val rad = Math.toRadians(deg.toDouble())
            val c = Math.cos(rad).toFloat()
            val s = Math.sin(rad).toFloat()
            val tx = 0.5f - 0.5f * c + 0.5f * s
            val ty = 0.5f - 0.5f * s - 0.5f * c
            rotMatrix[0] = c
            rotMatrix[1] = s
            rotMatrix[2] = 0f
            rotMatrix[3] = -s
            rotMatrix[4] = c
            rotMatrix[5] = 0f
            rotMatrix[6] = tx
            rotMatrix[7] = ty
            rotMatrix[8] = 1f

            val sideways = deg == 90 || deg == 270
            val spanW = (if (sideways) h else w).toFloat()
            val spanH = (if (sideways) w else h).toFloat()
            val kx = spanW / texW.toFloat()
            val ky = spanH / texH.toFloat()
            val k = maxOf(kx, ky, 0.0001f)
            cover[0] = kx / k
            cover[1] = ky / k
        }

        // ----------------------------------------------------------------- frame
        override fun onDrawFrame(gl: GL10?) {
            val st = surfaceTexture ?: return
            try {
                st.updateTexImage()
            } catch (t: Throwable) {
                return
            }
            st.getTransformMatrix(stMatrix)

            if (lookDirty && pendingLut != null) {
                uploadLut(pendingLut!!)
                pendingLut = null
            }
            if (dirtyMatrices) {
                recomputeMatrices()
                dirtyMatrices = false
            }
            if (w <= 1 || h <= 1) return

            val lk = look ?: Look.NEUTRAL

            // pass 1 - sensor + grade + LUT
            fboGrade.bind()
            GLES30.glViewport(0, 0, w, h)
            pGrade.use()
            pGrade.mat3("uRot", rotMatrix)
            pGrade.mat4("uST", stMatrix)
            pGrade.vec2("uCover", cover)
            pGrade.tex("uExt", oesTex, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
            pGrade.tex("uLut", lutTex, GLES30.GL_TEXTURE_2D, 1)
            pGrade.f("uUseLut", if (hasLut && lk.usesLut) 1f else 0f)
            pGrade.f("uLutIntensity", lk.lutIntensity)
            pGrade.f("uExposure", lk.exposure)
            pGrade.f("uContrast", lk.contrast)
            pGrade.f("uSaturation", lk.saturation)
            pGrade.f("uWarmth", lk.warmth)
            pGrade.f("uFade", lk.fade)
            drawQuad()

            // pass 2 - bright pass
            fboBright.bind()
            GLES30.glViewport(0, 0, w / 2, h / 2)
            pBright.use()
            pBright.tex("uImage", fboGrade.tex, GLES30.GL_TEXTURE_2D, 0)
            pBright.f("uThreshold", lk.halationThreshold)
            pBright.vec3("uTint", lk.halationTint)
            drawQuad()

            // pass 3/4 - separable gaussian
            val radius = (1.5f + lk.halationAmount * 6.0f) / (w / 2f)
            fboHaloA.bind()
            GLES30.glViewport(0, 0, w / 2, h / 2)
            pBlur.use()
            pBlur.tex("uImage", fboBright.tex, GLES30.GL_TEXTURE_2D, 0)
            pBlur.vec2("uDir", floatArrayOf(radius, 0f))
            drawQuad()

            fboHaloB.bind()
            GLES30.glViewport(0, 0, w / 2, h / 2)
            pBlur.use()
            pBlur.tex("uImage", fboHaloA.tex, GLES30.GL_TEXTURE_2D, 0)
            pBlur.vec2("uDir", floatArrayOf(0f, radius * (w.toFloat() / h.toFloat())))
            drawQuad()

            // pass 5 - composite
            fboOut.bind()
            GLES30.glViewport(0, 0, w, h)
            pComposite.use()
            pComposite.tex("uSharp", fboGrade.tex, GLES30.GL_TEXTURE_2D, 0)
            pComposite.tex("uHalo", fboHaloB.tex, GLES30.GL_TEXTURE_2D, 1)
            pComposite.vec2("uTexel", floatArrayOf(1f / w, 1f / h))
            pComposite.f("uHalation", lk.halationAmount)
            pComposite.f("uGrain", lk.grainAmount)
            pComposite.f("uGrainSize", lk.grainSize)
            pComposite.f("uVigAmount", lk.vigAmount)
            pComposite.f("uVigInner", lk.vigInner)
            pComposite.f("uVigOuter", lk.vigOuter)
            pComposite.f("uDispersion", lk.dispersion)
            pComposite.f("uSoftness", lk.softness)
            pComposite.f("uAspect", w.toFloat() / h.toFloat())
            pComposite.f("uTime", (System.nanoTime() % 1000000000L) / 55000000f)
            drawQuad()

            // present, 1:1
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fboOut.fbo)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
            GLES30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h,
                GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

            if (captureRequested) {
                captureRequested = false
                readStill()
            }
        }

        private fun readStill() {
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboOut.fbo)
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            buf.rewind()
            val px = IntArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val r = buf.get().toInt() and 0xFF
                    val g = buf.get().toInt() and 0xFF
                    val b = buf.get().toInt() and 0xFF
                    val a = buf.get().toInt() and 0xFF
                    px[(h - 1 - y) * w + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            post { callbacks?.onCapture(bmp) }
        }

        // ------------------------------------------------------------ gl helpers
        private fun buildQuad(): Int {
            val verts = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
            val b = IntArray(1)
            GLES30.glGenBuffers(1, b, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
            val fb = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            fb.put(verts).position(0)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, fb, GLES30.GL_STATIC_DRAW)
            return b[0]
        }

        private fun drawQuad() {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
    }

    private class Target {
        var fbo = 0
        var tex = 0
        var w = 0
        var h = 0

        fun alloc(nw: Int, nh: Int) {
            if (nw <= 0 || nh <= 0) return
            if (nw == w && nh == h && fbo != 0) return
            free()
            w = nw
            h = nh
            val t = IntArray(1)
            GLES30.glGenTextures(1, t, 0)
            tex = t[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            val f = IntArray(1)
            GLES30.glGenFramebuffers(1, f, 0)
            fbo = f[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, tex, 0)
            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) Log.w(TAG, "FBO incomplete: $status")
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }

        fun bind() {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        }

        fun free() {
            if (fbo != 0) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
                fbo = 0
            }
            if (tex != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
                tex = 0
            }
            w = 0
            h = 0
        }
    }

    private class Program(vsSrc: String, fsSrc: String) {
        private var id = 0
        private val vs = vsSrc
        private val fs = fsSrc
        private val locs = HashMap<String, Int>()

        fun ensureBuilt() {
            if (id != 0) return
            val v = compile(GLES30.GL_VERTEX_SHADER, vs)
            val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
            val p = GLES30.glCreateProgram()
            GLES30.glAttachShader(p, v)
            GLES30.glAttachShader(p, f)
            GLES30.glBindAttribLocation(p, 0, "aPos")
            GLES30.glLinkProgram(p)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) Log.e(TAG, "link failed: " + GLES30.glGetProgramInfoLog(p))
            GLES30.glDeleteShader(v)
            GLES30.glDeleteShader(f)
            id = p
            GLES30.glUseProgram(id)
            GLES30.glUniform1i(loc("uImage"), 0)
            GLES30.glUniform1i(loc("uSharp"), 0)
            GLES30.glUniform1i(loc("uLut"), 1)
            GLES30.glUniform1i(loc("uHalo"), 1)
            GLES30.glUniform1i(loc("uExt"), 0)
        }

        private fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) Log.e(TAG, "shader: " + GLES30.glGetShaderInfoLog(s))
            return s
        }

        fun use() {
            GLES30.glUseProgram(id)
        }

        fun free() {
            if (id != 0) {
                GLES30.glDeleteProgram(id)
                id = 0
            }
        }

        fun loc(name: String): Int = locs.getOrPut(name) {
            if (id == 0) -1 else GLES30.glGetUniformLocation(id, name)
        }

        fun f(name: String, v: Float) {
            val l = loc(name)
            if (l >= 0) GLES30.glUniform1f(l, v)
        }

        fun vec2(name: String, v: FloatArray) {
            val l = loc(name)
            if (l >= 0) GLES30.glUniform2f(l, v[0], v[1])
        }

        fun vec3(name: String, v: FloatArray) {
            val l = loc(name)
            if (l >= 0) GLES30.glUniform3f(l, v[0], v[1], v[2])
        }

        fun mat3(name: String, m: FloatArray) {
            val l = loc(name)
            if (l >= 0) GLES30.glUniformMatrix3fv(l, 1, false, m, 0)
        }

        fun mat4(name: String, m: FloatArray) {
            val l = loc(name)
            if (l >= 0) GLES30.glUniformMatrix4fv(l, 1, false, m, 0)
        }

        fun tex(name: String, texId: Int, target: Int, unit: Int) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(target, texId)
            val l = loc(name)
            if (l >= 0) GLES30.glUniform1i(l, unit)
        }
    }

    companion object {
        private const val TAG = "OpenFilm/GL"
    }
}
OF_GLV

echo "wrote Shaders.kt + GlCameraView.kt"
