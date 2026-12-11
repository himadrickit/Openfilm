package com.openfilm.cam

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface

/**
 * Minimal Camera2 owner: one output surface (the GL preview SurfaceTexture).
 * No JPEG ImageReader - the photo is what the shader chain produced (see GlCameraView).
 */
class CameraController(private val ctx: Context) {

    interface Listener {
        fun onReady(size: Size, sensorOrientation: Int)
        fun onError(message: String)
    }

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var surface: Surface? = null

    var previewSize: Size = Size(1280, 720)
        private set
    var sensorOrientation: Int = 90
        private set
    private var lensFacing = CameraCharacteristics.LENS_FACING_BACK

    fun start(st: SurfaceTexture, listener: Listener) {
        stop()
        thread = HandlerThread("camera-gl").also { it.start() }
        handler = Handler(thread!!.looper)
        val mgr = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        try {
            val id = pickCamera(mgr)
            val chars = mgr.getCameraCharacteristics(id)
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

            @Suppress("UNCHECKED_CAST")
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray()
            previewSize = chooseSize(sizes)
            st.setDefaultBufferSize(previewSize.width, previewSize.height)
            surface = Surface(st)

            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    device = cam
                    createSession(cam, surface!!, listener)
                }

                override fun onDisconnected(cam: CameraDevice) {
                    cam.close(); device = null
                }

                override fun onError(cam: CameraDevice, error: Int) {
                    cam.close(); device = null
                    listener.onError("camera error " + error)
                }
            }, handler)
        } catch (t: Throwable) {
            Log.w(TAG, "start failed", t)
            listener.onError(t.message ?: "camera unavailable")
        }
    }

    private fun createSession(cam: CameraDevice, surf: Surface, listener: Listener) {
        try {
            @Suppress("DEPRECATION")
            cam.createCaptureSession(listOf(surf), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    session = s
                    val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(surf)
                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        set(CaptureRequest.CONTROL_AF_MODE,
                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    }
                    s.setRepeatingRequest(req.build(), null, handler)
                    listener.onReady(previewSize, sensorOrientation)
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    listener.onError("capture session failed")
                }
            }, handler)
        } catch (t: Throwable) {
            listener.onError(t.message ?: "session error")
        }
    }

    private fun pickCamera(mgr: CameraManager): String {
        val ids = mgr.cameraIdList
        for (id in ids) {
            val c = mgr.getCameraCharacteristics(id)
            val facing = c.get(CameraCharacteristics.LENS_FACING)
            if (facing != null && facing == lensFacing) return id
        }
        return ids.firstOrNull() ?: throw IllegalStateException("no camera")
    }

    /** Largest preview-ish size with a sane long edge, preferring 4:3 like a compact camera. */
    private fun chooseSize(sizes: Array<Size>): Size {
        if (sizes.isEmpty()) return Size(1280, 720)
        val capped = sizes.filter { maxOf(it.width, it.height) <= 2048 }
            .ifEmpty { sizes.toList() }
        val fourThree = capped.filter {
            val a = it.width.toFloat() / it.height
            a in 1.28f..1.40f
        }
        val pool = fourThree.ifEmpty { capped }
        return pool.maxByOrNull { it.width.toLong() * it.height } ?: pool.first()
    }

    fun stop() {
        try { session?.close() } catch (_: Throwable) {}
        try { device?.close() } catch (_: Throwable) {}
        try { surface?.release() } catch (_: Throwable) {}
        session = null; device = null; surface = null
        thread?.quitSafely(); thread = null; handler = null
    }

    companion object { private const val TAG = "OpenFilm/Camera" }
}
