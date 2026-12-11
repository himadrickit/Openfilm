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
 * Preview, effect chain, and still capture.
 *
 * The preview renders into a centred frame whose aspect is the one selected in
 * MainActivity; the screen is cleared to black around it. Capture re-renders the
 * same chain into the same data structure at a resolution taken from that
 * aspect, so the saved file has the chosen ratio and does not depend on the
 * screen size.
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

    fun submitLook(
        look: Look?,
        lutBytes: ByteArray?,
        master: Float,
        filter: CameraFilter = CameraFilters.all.first(),
        filterStrength: Float = 1f
    ) {
        queueEvent {
            renderer.setLook(look?.scaled(master), lutBytes, filter, filterStrength)
        }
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

    fun setDeviceRotation(deg: Int) {
        queueEvent {
            renderer.deviceRotation = deg
            renderer.dirtyMatrices = true
        }
        requestRender()
    }

    fun setPreviewAspect(ratio: Float) {
        queueEvent {
            renderer.previewAspect = ratio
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

    fun setFrontMirror(on: Boolean) {
        queueEvent {
            renderer.frontMirror = on
            renderer.dirtyMatrices = true
        }
        requestRender()
    }

    fun frameReady() = requestRender()

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        renderer.shutdown()
        super.surfaceDestroyed(holder)
    }

    private inner class ChainRenderer : Renderer {

        private val stMatrix = FloatArray(16)
        private val rotMatrix = FloatArray(9)
        private val cover = floatArrayOf(1f, 1f)

        var texW = 1920
        var texH = 1440
        var sensorOrientation = 90
        var deviceRotation = 0
        var previewAspect = 0f
        var frontMirror = false
        var dirtyMatrices = true

        private var w = 1
        private var h = 1
        private var frameX = 0
        private var frameY = 0
        private var frameW = 1
        private var frameH = 1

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
        private var filterMode = 0
        private var filterStrength = 1f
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

        fun setLook(
            newLook: Look?,
            lutBytes: ByteArray?,
            filter: CameraFilter,
            strength: Float
        ) {
            look = newLook?.withFilter(filter, strength)
            filterMode = filter.shaderMode
            filterStrength = strength.coerceIn(0f, 1f)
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
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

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
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            hasLut = false
            lookDirty = false
        }

        private fun uploadLut(bytes: ByteArray) {
            val bmp = runCatching {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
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
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            hasLut = bmp.width == 512 && bmp.height == 512
            if (!hasLut) Log.w(TAG, "LUT " + bmp.width + "x" + bmp.height + " not 512x512")
            bmp.recycle()
            lookDirty = false
        }

        private fun targetAspect(): Float =
            if (previewAspect > 0.05f) previewAspect else w.toFloat() / h.toFloat()

        private fun computeFrame() {
            val aspect = targetAspect()
            var fw = w
            var fh = (w / aspect).toInt()
            if (fh > h) {
                fh = h
                fw = (h * aspect).toInt()
            }
            if (fw < 2) fw = 2
            if (fh < 2) fh = 2
            frameW = fw
            frameH = fh
            frameX = (w - fw) / 2
            frameY = (h - fh) / 2
        }

        private var rotC = 1f
        private var rotS = 0f
        private var lastAspect = 0f

        private fun rotationDeg(): Int {
            val base = if (frontMirror) sensorOrientation + deviceRotation
            else sensorOrientation - deviceRotation
            return ((base + ROT_FIX) % 360 + 360) % 360
        }

        /**
         * Aspect of the picture as it comes out of the shader with the whole
         * texture visible. SurfaceTexture's own matrix may already rotate the
         * buffer by the sensor orientation, so guessing from the extra rotation
         * alone gives the wrong ratio (that was the stretch). Instead push the
         * two output axes through rotation and uST and measure them in pixels.
         */
        private fun sourceAspect(): Float {
            val tw = texW.toFloat()
            val th = texH.toFloat()
            val ax = axisLen(rotC, rotS, tw, th)
            val ay = axisLen(-rotS, rotC, tw, th)
            val a = if (ax > 1e-4f && ay > 1e-4f) ax / ay else tw / th
            if (Math.abs(a - lastAspect) > 0.001f) {
                lastAspect = a
                Log.i(TAG, "content aspect " + a + " tex " + texW + "x" + texH +
                    " rot " + rotationDeg())
            }
            return a
        }

        private fun axisLen(px: Float, py: Float, tw: Float, th: Float): Float {
            val u = (stMatrix[0] * px + stMatrix[4] * py) * tw
            val v = (stMatrix[1] * px + stMatrix[5] * py) * th
            return Math.sqrt((u * u + v * v).toDouble()).toFloat()
        }

        private fun recomputeMatrices() {
            val rad = Math.toRadians(rotationDeg().toDouble())
            val c = Math.cos(rad).toFloat()
            val sn = Math.sin(rad).toFloat()
            rotC = c
            rotS = sn
            // p = R * (m * v) + t, rotated about the centre; m flips x for the
            // front camera so the selfie preview is a mirror.
            val mx = if (frontMirror) -1f else 1f
            val a = c * mx
            val b = sn * mx
            val tx = 0.5f - 0.5f * (c - sn) + (if (frontMirror) c else 0f)
            val ty = 0.5f - 0.5f * (sn + c) + (if (frontMirror) sn else 0f)
            rotMatrix[0] = a
            rotMatrix[1] = b
            rotMatrix[2] = 0f
            rotMatrix[3] = -sn
            rotMatrix[4] = c
            rotMatrix[5] = 0f
            rotMatrix[6] = tx
            rotMatrix[7] = ty
            rotMatrix[8] = 1f
            cover[0] = 1f
            cover[1] = 1f
        }

        /** Renders grade, halation and composite into fboOut at vw x vh. */
        private fun drawChain(vw: Int, vh: Int, vx: Int, vy: Int, lk: Look) {
            fboGrade.alloc(vw, vh)
            fboBright.alloc(vw / 2, vh / 2)
            fboHaloA.alloc(vw / 2, vh / 2)
            fboHaloB.alloc(vw / 2, vh / 2)
            fboOut.alloc(vw, vh)

            fboGrade.bind()
            GLES30.glViewport(0, 0, vw, vh)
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
            pGrade.i("uFilterMode", filterMode)
            pGrade.f("uFilterStrength", filterStrength)
            drawQuad()

            fboBright.bind()
            GLES30.glViewport(0, 0, vw / 2, vh / 2)
            pBright.use()
            pBright.tex("uImage", fboGrade.tex, GLES30.GL_TEXTURE_2D, 0)
            pBright.f("uThreshold", lk.halationThreshold)
            pBright.vec3("uTint", lk.halationTint)
            drawQuad()

            val radius = (1.5f + lk.halationAmount * 6.0f) / (vw / 2f)
            fboHaloA.bind()
            GLES30.glViewport(0, 0, vw / 2, vh / 2)
            pBlur.use()
            pBlur.tex("uImage", fboBright.tex, GLES30.GL_TEXTURE_2D, 0)
            pBlur.vec2("uDir", floatArrayOf(radius, 0f))
            drawQuad()

            fboHaloB.bind()
            GLES30.glViewport(0, 0, vw / 2, vh / 2)
            pBlur.use()
            pBlur.tex("uImage", fboHaloA.tex, GLES30.GL_TEXTURE_2D, 0)
            pBlur.vec2("uDir", floatArrayOf(0f, radius * (vw.toFloat() / vh.toFloat())))
            drawQuad()

            fboOut.bind()
            GLES30.glViewport(0, 0, vw, vh)
            pComposite.use()
            pComposite.tex("uSharp", fboGrade.tex, GLES30.GL_TEXTURE_2D, 0)
            pComposite.tex("uHalo", fboHaloB.tex, GLES30.GL_TEXTURE_2D, 1)
            pComposite.vec2("uTexel", floatArrayOf(1f / vw, 1f / vh))
            pComposite.f("uHalation", lk.halationAmount)
            pComposite.f("uGrain", lk.grainAmount)
            pComposite.f("uGrainSize", lk.grainSize)
            pComposite.f("uVigAmount", lk.vigAmount)
            pComposite.f("uVigInner", lk.vigInner)
            pComposite.f("uVigOuter", lk.vigOuter)
            pComposite.f("uDispersion", lk.dispersion)
            pComposite.f("uSoftness", lk.softness)
            pComposite.f("uAspect", vw.toFloat() / vh.toFloat())
            pComposite.f("uTime", (System.nanoTime() % 1000000000L) / 55000000f)
            drawQuad()
        }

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
            if (w <= 1 || h <= 1) return

            recomputeMatrices()
            val srcA = sourceAspect()
            val vA = w.toFloat() / h.toFloat()
            var fw = w
            var fh = Math.round(w / srcA)
            if (fh < h) {
                fh = h
                fw = Math.round(h * srcA)
            }
            frameW = fw
            frameH = fh
            frameX = 0
            frameY = 0
            dirtyMatrices = false

            val lk = look ?: Look.NEUTRAL

            drawChain(frameW, frameH, frameX, frameY, lk)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, w, h)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            var cropW = frameW
            var cropH = frameH
            if (frameW.toFloat() / frameH < vA) {
                cropW = frameW
                cropH = Math.round(frameW / vA)
            } else {
                cropW = Math.round(frameH * vA)
                cropH = frameH
            }
            if (cropW < 8) cropW = 8
            if (cropH < 8) cropH = 8
            if (cropW > frameW) cropW = frameW
            if (cropH > frameH) cropH = frameH
            val cropX = (frameW - cropW) / 2
            val cropY = (frameH - cropH) / 2
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fboOut.fbo)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
            GLES30.glBlitFramebuffer(cropX, cropY, cropX + cropW, cropY + cropH,
                0, 0, w, h,
                GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

            if (captureRequested) {
                captureRequested = false
                captureStill(lk)
            }
        }

        /**
         * Re-renders the chain at a size taken from the selected aspect and reads
         * it back, so the file has the chosen ratio at full detail.
         */
        private fun captureStill(lk: Look) {
            val aspect = targetAspect()
            val longSide = 1920
            val srcA = sourceAspect()
            var sw: Int
            var sh: Int
            if (srcA <= 1f) {
                sh = longSide
                sw = Math.round(longSide * srcA)
            } else {
                sw = longSide
                sh = Math.round(longSide / srcA)
            }
            if (sw < 8) sw = 8
            if (sh < 8) sh = 8

            var cw = sw
            var ch = sh
            if (sw.toFloat() / sh < aspect) {
                cw = sw
                ch = Math.round(sw / aspect)
            } else {
                cw = Math.round(sh * aspect)
                ch = sh
            }
            if (cw < 8) cw = 8
            if (ch < 8) ch = 8
            if (cw > sw) cw = sw
            if (ch > sh) ch = sh
            val cropX = (sw - cw) / 2
            val cropY = (sh - ch) / 2

            drawChain(sw, sh, 0, 0, lk)

            val buf = ByteBuffer.allocateDirect(cw * ch * 4).order(ByteOrder.nativeOrder())
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboOut.fbo)
            GLES30.glReadPixels(cropX, cropY, cw, ch,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            buf.rewind()

            val px = IntArray(cw * ch)
            for (y in 0 until ch) {
                for (x in 0 until cw) {
                    val r = buf.get().toInt() and 0xFF
                    val g = buf.get().toInt() and 0xFF
                    val b = buf.get().toInt() and 0xFF
                    val a = buf.get().toInt() and 0xFF
                    px[(ch - 1 - y) * cw + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            val bmp = Bitmap.createBitmap(px, cw, ch, Bitmap.Config.ARGB_8888)
            post { callbacks?.onCapture(bmp) }
        }

        private fun buildQuad(): Int {
            val verts = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
            val b = IntArray(1)
            GLES30.glGenBuffers(1, b, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
            val fb = ByteBuffer.allocateDirect(verts.size * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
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
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            val f = IntArray(1)
            GLES30.glGenFramebuffers(1, f, 0)
            fbo = f[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) Log.w(TAG, "FBO incomplete: " + status)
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

        fun i(name: String, v: Int) {
            val l = loc(name)
            if (l >= 0) GLES30.glUniform1i(l, v)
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
        // Added to the computed angle. 270 is correct on this device; 0, 90 or
        // 180 if the preview ever comes out rotated elsewhere.
        private const val ROT_FIX = 270
    }
}
