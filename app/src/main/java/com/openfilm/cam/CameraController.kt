package com.openfilm.cam

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.util.Range
import android.util.Rational
import android.util.Size
import android.view.Surface
import kotlin.math.roundToInt

/**
 * camera2 preview into a SurfaceTexture rendered by GlCameraView.
 * Stills are read from the GL framebuffer, so flash is a torch pulse.
 */
class CameraController(private val ctx: Context) {

    interface Listener {
        fun onReady(size: Size, sensorOrientation: Int)
        fun onError(message: String)
    }

    enum class Flash { OFF, AUTO, TORCH }

    enum class WhiteBalance(val requestMode: Int, val label: String) {
        AUTO(CaptureRequest.CONTROL_AWB_MODE_AUTO, "Auto"),
        DAYLIGHT(CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT, "Daylight"),
        CLOUDY(CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT, "Cloudy"),
        TUNGSTEN(CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT, "Tungsten"),
        FLUORESCENT(CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT, "Fluorescent"),
        SHADE(CaptureRequest.CONTROL_AWB_MODE_SHADE, "Shade")
    }

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val main = Handler(Looper.getMainLooper())

    private var manager: CameraManager? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var builder: CaptureRequest.Builder? = null
    private var texture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var listener: Listener? = null

    private var cameraId = "0"
    private var activeArray = Rect(0, 0, 1, 1)
    private var sensorOrientation = 90
    private var maxZoomValue = 1f
    private var previewSize = Size(1280, 960)
    private var aeCompensationRange = Range(0, 0)
    private var aeCompensationStep = Rational(1, 1)
    private var exposureCompensationIndex = 0
    private var availableAwbModes = setOf(CaptureRequest.CONTROL_AWB_MODE_AUTO)
    private var sensitivityRange: Range<Int>? = null
    private var exposureTimeRange: Range<Long>? = null
    private var manualSensorSupported = false

    var flash = Flash.OFF
        private set
    var useFront = false
        private set
    var zoom = 1f
        private set
    var hasFlash = false
        private set
    var whiteBalance = WhiteBalance.AUTO
        private set
    var exposureCompensation = 0f
        private set
    var manualIso: Int? = null
        private set
    var shutterTimeNs: Long? = null
        private set

    val maxZoom: Float get() = maxZoomValue
    val size: Size get() = previewSize
    val isoRange: Range<Int>? get() = sensitivityRange
    val shutterRangeNs: Range<Long>? get() = exposureTimeRange
    val supportsManualExposure: Boolean get() = manualSensorSupported
    val isManualExposure: Boolean get() = manualIso != null || shutterTimeNs != null
    val minExposureCompensationStops: Float
        get() = aeCompensationRange.lower * (aeCompensationStep.toFloat().takeIf { it > 0f } ?: 1f)
    val maxExposureCompensationStops: Float
        get() = aeCompensationRange.upper * (aeCompensationStep.toFloat().takeIf { it > 0f } ?: 1f)
    val supportedWhiteBalances: List<WhiteBalance>
        get() = WhiteBalance.values().filter { availableAwbModes.contains(it.requestMode) }

    fun start(st: SurfaceTexture, l: Listener) {
        listener = l
        texture = st
        if (thread == null) {
            val t = HandlerThread("openfilm-cam")
            t.start()
            thread = t
            handler = Handler(t.looper)
        }
        handler?.post { open() }
    }

    fun stop() {
        handler?.post { closeDevice() }
        thread?.quitSafely()
        thread = null
        handler = null
        texture = null
        listener = null
        session = null
        builder = null
    }

    fun setZoom(value: Float) {
        zoom = value.coerceIn(1f, maxZoomValue.coerceAtLeast(1f))
        refresh()
    }

    fun toggleFlash(): Flash {
        flash = when (flash) {
            Flash.OFF -> Flash.AUTO
            Flash.AUTO -> Flash.TORCH
            Flash.TORCH -> Flash.OFF
        }
        refresh()
        return flash
    }

    fun setExposureCompensation(stops: Float) {
        val step = aeCompensationStep.toFloat().takeIf { it > 0f } ?: 1f
        val index = (stops / step).roundToInt().coerceIn(
            aeCompensationRange.lower, aeCompensationRange.upper)
        exposureCompensationIndex = index
        exposureCompensation = index * step
        refresh()
    }

    fun setWhiteBalance(mode: WhiteBalance) {
        whiteBalance = if (availableAwbModes.contains(mode.requestMode)) mode else WhiteBalance.AUTO
        refresh()
    }

    fun setManualIso(value: Int?) {
        val range = sensitivityRange
        manualIso = if (value == null || range == null || !manualSensorSupported) null
        else value.coerceIn(range.lower, range.upper)
        refresh()
    }

    fun setShutterTimeNs(value: Long?) {
        val range = exposureTimeRange
        shutterTimeNs = if (value == null || range == null || !manualSensorSupported) null
        else value.coerceIn(range.lower, range.upper)
        refresh()
    }

    fun switchCamera() {
        if (useFront && !hasFacing(CameraCharacteristics.LENS_FACING_BACK)) return
        if (!useFront && !hasFacing(CameraCharacteristics.LENS_FACING_FRONT)) return
        useFront = !useFront
        zoom = 1f
        flash = Flash.OFF
        handler?.post {
            closeDevice()
            open()
        }
    }

    fun focusAt(nx: Float, ny: Float) {
        val b = builder ?: return
        val s = session ?: return
        val h = handler ?: return
        val aw = activeArray.width().toFloat() / zoom
        val ah = activeArray.height().toFloat() / zoom
        val cx = (activeArray.left + aw / 2f + (nx - 0.5f) * aw).toInt()
        val cy = (activeArray.top + ah / 2f + (ny - 0.5f) * ah).toInt()
        val half = (minOf(aw, ah) * 0.09f).toInt().coerceAtLeast(40)
        val rect = Rect(
            (cx - half).coerceAtLeast(activeArray.left),
            (cy - half).coerceAtLeast(activeArray.top),
            (cx + half).coerceAtMost(activeArray.right),
            (cy + half).coerceAtMost(activeArray.bottom)
        )
        val m = arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX))
        try {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AF_REGIONS, m)
            b.set(CaptureRequest.CONTROL_AE_REGIONS, m)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            s.setRepeatingRequest(b.build(), null, h)
        } catch (t: Throwable) {
            Log.w(TAG, "focus failed: " + t.message)
        }
        h.postDelayed({
            val bb = builder
            val ss = session
            if (bb != null && ss != null) {
                try {
                    bb.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                    bb.set(CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    ss.setRepeatingRequest(bb.build(), null, h)
                } catch (t: Throwable) {
                    Log.w(TAG, "focus restore failed: " + t.message)
                }
            }
        }, 1500L)
    }

    fun flashPulse() {
        if (!hasFlash || flash == Flash.OFF) return
        val b = builder ?: return
        val s = session ?: return
        val h = handler ?: return
        try {
            b.set(CaptureRequest.CONTROL_AE_MODE,
                if (isManualExposure) CaptureRequest.CONTROL_AE_MODE_OFF
                else CaptureRequest.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
            s.setRepeatingRequest(b.build(), null, h)
        } catch (t: Throwable) {
            Log.w(TAG, "torch failed: " + t.message)
        }
        h.postDelayed({ refresh() }, 650L)
    }

    private fun hasFacing(facing: Int): Boolean = idsByFacing(facing).isNotEmpty()

    private fun idsByFacing(facing: Int): List<String> {
        val mgr = manager ?: return emptyList()
        val out = ArrayList<String>()
        try {
            for (id in mgr.cameraIdList) {
                val f = mgr.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
                if (f == facing) out.add(id)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "camera list failed: " + t.message)
        }
        return out
    }

    private fun open() {
        val h = handler ?: return
        try {
            if (manager == null) {
                manager = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            }
            val mgr = manager ?: return
            if (mgr.cameraIdList.isEmpty()) {
                fail("no camera")
                return
            }
            val want = if (useFront) CameraCharacteristics.LENS_FACING_FRONT
            else CameraCharacteristics.LENS_FACING_BACK
            cameraId = idsByFacing(want).firstOrNull() ?: mgr.cameraIdList[0]

            val ch = mgr.getCameraCharacteristics(cameraId)
            activeArray = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                ?: Rect(0, 0, 1, 1)
            sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            maxZoomValue = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
            hasFlash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) ?: false
            aeCompensationRange = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
                ?: Range(0, 0)
            aeCompensationStep = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
                ?: Rational(1, 1)
            exposureCompensationIndex = exposureCompensationIndex.coerceIn(
                aeCompensationRange.lower, aeCompensationRange.upper)
            val compensationStep = aeCompensationStep.toFloat().takeIf { it > 0f } ?: 1f
            exposureCompensation = exposureCompensationIndex * compensationStep
            availableAwbModes = ch.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
                ?.toSet() ?: setOf(CaptureRequest.CONTROL_AWB_MODE_AUTO)
            if (!availableAwbModes.contains(whiteBalance.requestMode)) whiteBalance = WhiteBalance.AUTO
            val capabilities = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?: intArrayOf()
            manualSensorSupported = capabilities.contains(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
            sensitivityRange = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            exposureTimeRange = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            if (!manualSensorSupported) {
                manualIso = null
                shutterTimeNs = null
            } else {
                manualIso = manualIso?.let { v -> sensitivityRange?.let { v.coerceIn(it.lower, it.upper) } }
                shutterTimeNs = shutterTimeNs?.let { v -> exposureTimeRange?.let { v.coerceIn(it.lower, it.upper) } }
            }
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            previewSize = chooseSize(map?.getOutputSizes(SurfaceTexture::class.java))

            texture?.setDefaultBufferSize(previewSize.width, previewSize.height)
            surface?.release()
            surface = Surface(texture)

            mgr.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(cam: CameraDevice) {
                    device = cam
                    createSession()
                }

                override fun onDisconnected(cam: CameraDevice) {
                    cam.close()
                    device = null
                }

                override fun onError(cam: CameraDevice, error: Int) {
                    cam.close()
                    device = null
                    fail("camera error " + error)
                }
            }, h)
        } catch (t: Throwable) {
            fail(t.message ?: "camera open failed")
        }
    }

    private fun chooseSize(sizes: Array<Size>?): Size {
        if (sizes == null || sizes.isEmpty()) return Size(1280, 960)
        val usable = sizes.filter { it.width <= 1920 && it.height <= 1920 }
            .sortedByDescending { it.width * it.height }
        if (usable.isEmpty()) return sizes[0]
        val target = 4.0 / 3.0
        for (s in usable) {
            val a = s.width.toDouble() / s.height
            if (Math.abs(a - target) < 0.02) return s
        }
        return usable[0]
    }

    private fun createSession() {
        val dev = device ?: return
        val surf = surface ?: return
        val h = handler ?: return
        try {
            @Suppress("DEPRECATION")
            dev.createCaptureSession(listOf(surf),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        startPreview()
                        val sz = previewSize
                        val rot = sensorOrientation
                        main.post { listener?.onReady(sz, rot) }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        fail("preview configure failed")
                    }
                }, h)
        } catch (t: Throwable) {
            fail(t.message ?: "session failed")
        }
    }

    private fun startPreview() {
        val dev = device ?: return
        val s = session ?: return
        val surf = surface ?: return
        val h = handler ?: return
        try {
            val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(surf)
            b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            applyFlash(b)
            applyZoom(b)
            builder = b
            s.setRepeatingRequest(b.build(), null, h)
        } catch (t: Throwable) {
            fail(t.message ?: "preview failed")
        }
    }

    private fun refresh() {
        val s = session ?: return
        val b = builder ?: return
        val h = handler ?: return
        try {
            applyFlash(b)
            applyZoom(b)
            s.setRepeatingRequest(b.build(), null, h)
        } catch (t: Throwable) {
            Log.w(TAG, "refresh failed: " + t.message)
        }
    }

    private fun applyFlash(b: CaptureRequest.Builder) {
        val activeFlash = if (hasFlash) flash else Flash.OFF
        if (isManualExposure) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.FLASH_MODE,
                if (activeFlash == Flash.TORCH) CaptureRequest.FLASH_MODE_TORCH
                else CaptureRequest.FLASH_MODE_OFF)
            val isoRange = sensitivityRange
            val iso = manualIso ?: (isoRange?.lower ?: 100)
            val isoSafe = if (isoRange != null) iso.coerceIn(isoRange.lower, isoRange.upper) else iso
            val timeRange = exposureTimeRange
            val exposureNs = shutterTimeNs ?: 16_666_667L
            val exposureSafe = if (timeRange != null) {
                exposureNs.coerceIn(timeRange.lower, timeRange.upper)
            } else exposureNs
            b.set(CaptureRequest.SENSOR_SENSITIVITY, isoSafe)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureSafe)
        } else {
            val aeMode = when (activeFlash) {
                Flash.AUTO -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                else -> CaptureRequest.CONTROL_AE_MODE_ON
            }
            b.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposureCompensationIndex)
            b.set(CaptureRequest.FLASH_MODE,
                if (activeFlash == Flash.TORCH) CaptureRequest.FLASH_MODE_TORCH
                else CaptureRequest.FLASH_MODE_OFF)
        }
        val awbMode = if (availableAwbModes.contains(whiteBalance.requestMode)) {
            whiteBalance.requestMode
        } else CaptureRequest.CONTROL_AWB_MODE_AUTO
        b.set(CaptureRequest.CONTROL_AWB_MODE, awbMode)
    }

    private fun applyZoom(b: CaptureRequest.Builder) {
        val z = zoom.coerceIn(1f, maxZoomValue.coerceAtLeast(1f))
        val w = (activeArray.width() / z).toInt().coerceAtLeast(1)
        val h = (activeArray.height() / z).toInt().coerceAtLeast(1)
        val left = (activeArray.centerX() - w / 2).coerceIn(activeArray.left,
            (activeArray.right - w).coerceAtLeast(activeArray.left))
        val top = (activeArray.centerY() - h / 2).coerceIn(activeArray.top,
            (activeArray.bottom - h).coerceAtLeast(activeArray.top))
        b.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + w, top + h))
    }

    private fun closeDevice() {
        try {
            session?.close()
        } catch (t: Throwable) {
            Log.w(TAG, "session close: " + t.message)
        }
        session = null
        builder = null
        try {
            device?.close()
        } catch (t: Throwable) {
            Log.w(TAG, "device close: " + t.message)
        }
        device = null
        surface?.release()
        surface = null
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        main.post { listener?.onError(message) }
    }

    companion object {
        private const val TAG = "OpenFilm/CAM"
    }
}
