package com.openfilm.cam

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var glView: GlCameraView
    private val store by lazy { LookStore(this) }
    private val camera by lazy { CameraController(this) }
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("openfilm", Context.MODE_PRIVATE) }

    private lateinit var root: FrameLayout
    private lateinit var previewBox: PreviewBox
    private lateinit var lookName: TextView
    private lateinit var status: TextView
    private lateinit var carousel: FilterCarousel
    private lateinit var filterHeader: TextView
    private lateinit var filterStrengthLabel: TextView
    private lateinit var filterStrengthSeek: SeekBar
    private lateinit var filterChipRow: LinearLayout
    private lateinit var filterChipScroll: HorizontalScrollView
    private val filterButtons = ArrayList<TextView>()
    private var filterButtonsForCamera: String? = null
    private var frameStudioPreview: FramePreviewView? = null
    private var frameStudioName: TextView? = null
    private val frameOptionRows = ArrayList<LinearLayout>()
    private lateinit var shutterRing: View
    private lateinit var nameToast: TextView
    private lateinit var chipBar: TextView
    private lateinit var flashChip: TextView
    private lateinit var gridOverlay: GridOverlay
    private lateinit var focusRing: FocusRing
    private lateinit var thumb: ImageView
    private lateinit var countdown: TextView
    private lateinit var modeRow: LinearLayout
    private var sheetOverlay: FrameLayout? = null

    private var currentIndex = 0
    private var selectedFilterIndex = 0
    private var selectedFrameIndex = 0
    private var filterStrength = 1.0f
    private var master = 1.0f
    private var boothMode = false
    private var timerSeconds = 0
    private var aspectIndex = 0
    private var dateStampEnabled = false
    private var dateFormatIndex = 0
    private var restoredCameraControls = false

    private val isoChoices: List<Int?> = listOf(null, 100, 200, 400, 800)
    private val shutterChoices: List<Pair<String, Long?>> = listOf(
        "Auto" to null,
        "1/30" to (1_000_000_000L / 30L),
        "1/60" to (1_000_000_000L / 60L),
        "1/125" to (1_000_000_000L / 125L),
        "1/250" to (1_000_000_000L / 250L),
        "1/500" to (1_000_000_000L / 500L)
    )
    private val dateFormats = arrayOf("yyyy.MM.dd HH:mm", "MM/dd/yyyy", "dd.MM.yyyy")
    private var gridOn = false
    private var busy = false
    private var megapixels = ""
    private var lastRotation = -1
    private var latestUri: Uri? = null
    private val boothFrames = ArrayList<Bitmap>()

    private val aspects = arrayOf("4:3", "1:1", "16:9")

    private var accent = 0xFFD8B08C.toInt()
    private var surface = 0xFF171614.toInt()
    private var bg = 0xFF0D0C0B.toInt()
    private var body = 0xFF1B1A18.toInt()
    private var onSurface = 0xFFF3EFEA.toInt()
    private var muted = 0xFF918B84.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readDynamicColors()
        store.reload()
        restoreSelection()
        restoreFilterSelection()
        buildUi()
        if (store.entries.isNotEmpty()) select(currentIndex) else pushLook()
        ensurePermissions()
        refreshGalleryThumb()
    }

    private fun restoreSelection() {
        master = prefs.getFloat("master", 1f)
        aspectIndex = prefs.getInt("aspect", 0)
        if (aspectIndex !in aspects.indices) aspectIndex = 0
        dateStampEnabled = prefs.getBoolean("dateStamp", false)
        dateFormatIndex = prefs.getInt("dateFormat", 0).coerceIn(dateFormats.indices)
        selectedFrameIndex = prefs.getInt("frameIndex", 0).coerceIn(PhotoFrames.all.indices)
        val saved = prefs.getString("look", null)
        if (saved != null && saved.isNotEmpty()) {
            val idx = store.entries.indexOfFirst { it.look.name == saved }
            if (idx >= 0) currentIndex = idx
        }
    }

    private fun restoreFilterSelection() {
        val id = store.entries.getOrNull(currentIndex)?.look?.id ?: return
        loadFilterSelection(id)
    }

    private fun loadFilterSelection(id: String) {
        val choices = CameraFilters.forCamera(id)
        val savedId = prefs.getString("cameraFilter_" + id, "original")
        selectedFilterIndex = choices.indexOfFirst { it.id == savedId }.coerceAtLeast(0)
        val filter = choices[selectedFilterIndex]
        filterStrength = prefs.getFloat("filterStrength_" + id + "_" + filter.id, 1f)
            .coerceIn(0f, 1f)
    }

    private fun readDynamicColors() {
        if (Build.VERSION.SDK_INT < 31) return
        accent = sysColor("system_accent1_100", accent)
        body = sysColor("system_neutral1_900", body)
        bg = sysColor("system_neutral1_1000", bg)
        onSurface = sysColor("system_neutral1_50", onSurface)
        muted = sysColor("system_neutral2_300", muted)
    }

    private fun sysColor(name: String, fallback: Int): Int {
        val id = resources.getIdentifier(name, "color", "android")
        if (id == 0) return fallback
        return try {
            getColor(id)
        } catch (t: Throwable) {
            fallback
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha * 255f).toInt().coerceIn(0, 255)
        return (a shl 24) or (color and 0x00FFFFFF)
    }

    private fun oval(color: Int, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.OVAL
        d.setColor(color)
        if (stroke > 0) d.setStroke(stroke, strokeColor)
        return d
    }

    private fun roundRect(color: Int, radius: Int): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = radius.toFloat()
        d.setColor(color)
        return d
    }

    private fun frameRing(): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = dp(18).toFloat()
        d.setColor(Color.TRANSPARENT)
        d.setStroke(dp(1), withAlpha(onSurface, 0.16f))
        return d
    }

    private fun space(w: Int): View {
        val v = View(this)
        v.layoutParams = LinearLayout.LayoutParams(dp(w), 1)
        return v
    }

    private fun pill(label: String, textSize: Float = 10f): TextView {
        val v = TextView(this)
        v.text = label
        v.setTextColor(onSurface)
        v.textSize = textSize
        v.letterSpacing = 0.06f
        v.gravity = Gravity.CENTER
        v.setPadding(dp(10), dp(6), dp(10), dp(6))
        v.background = roundRect(withAlpha(onSurface, 0.10f), dp(14))
        return v
    }

    private fun buildUi() {
        root = FrameLayout(this)
        root.setBackgroundColor(bg)

        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL

        column.addView(buildHeader())
        column.addView(buildStage(), LinearLayout.LayoutParams(-1, 0, 1f))
        column.addView(buildIntensityRow())
        column.addView(buildCarousel(), LinearLayout.LayoutParams(-1, dp(108)))
        column.addView(buildFilterStrip(), LinearLayout.LayoutParams(-1, dp(86)))
        column.addView(buildBottomBar())

        root.addView(column, FrameLayout.LayoutParams(-1, -1))

        countdown = TextView(this)
        countdown.setTextColor(Color.WHITE)
        countdown.textSize = 60f
        countdown.gravity = Gravity.CENTER
        countdown.visibility = View.GONE
        root.addView(countdown, FrameLayout.LayoutParams(-1, dp(200), Gravity.CENTER))

        setContentView(root)
        updateChipBar()
        updateFlashChip()
        applyAspect()
    }

    private fun buildHeader(): View {
        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(16), dp(12), dp(16), dp(6))

        val titles = LinearLayout(this)
        titles.orientation = LinearLayout.VERTICAL

        val brand = TextView(this)
        brand.text = "OPENFILM"
        brand.setTextColor(onSurface)
        brand.textSize = 12f
        brand.letterSpacing = 0.30f
        brand.setTypeface(brand.typeface, Typeface.BOLD)

        lookName = TextView(this)
        lookName.setTextColor(muted)
        lookName.textSize = 12f
        lookName.text = "neutral"

        status = TextView(this)
        status.setTextColor(muted)
        status.textSize = 9f
        status.alpha = 0.7f

        titles.addView(brand)
        titles.addView(lookName)
        titles.addView(status)

        chipBar = pill("... | 4:3 | JPG", 10f)
        chipBar.setOnClickListener { cycleAspect() }

        flashChip = pill("FLASH", 9f)
        flashChip.setOnClickListener {
            camera.toggleFlash()
            updateFlashChip()
        }

        val gridBtn = pill("#", 14f)
        gridBtn.setOnClickListener {
            gridOn = !gridOn
            gridBtn.setTextColor(if (gridOn) accent else onSurface)
            applyAspect()
        }

        top.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(chipBar)
        top.addView(space(5))
        top.addView(flashChip)
        top.addView(space(5))
        top.addView(gridBtn)
        return top
    }

    private fun buildStage(): View {
        val stage = FrameLayout(this)
        stage.setPadding(dp(14), dp(4), dp(14), dp(2))

        previewBox = PreviewBox(this)
        previewBox.ratio = 0.75f

        glView = GlCameraView(this)
        glView.callbacks = object : GlCameraView.Callbacks {
            override fun onCameraTextureReady(st: SurfaceTexture) {
                camera.stop()
                camera.start(st, object : CameraController.Listener {
                    override fun onReady(size: android.util.Size, sensorOrientation: Int) {
                        glView.setSensorOrientation(sensorOrientation)
                        glView.setPreviewSize(size.width, size.height)
                        glView.setFrontMirror(camera.useFront)
                        applyAspect()
                        updateRotation()
                        if (!restoredCameraControls) {
                            restoreCameraControls()
                            restoredCameraControls = true
                        }
                        megapixels = ((size.width * size.height) / 1000000).toString() + "MP"
                        updateChipBar()
                        status.text = size.width.toString() + "x" + size.height +
                            "  S" + sensorOrientation + " D" + lastRotation
                    }

                    override fun onError(message: String) {
                        status.text = "camera: " + message
                    }
                })
            }

            override fun onCapture(bitmap: Bitmap) = handleCapture(bitmap)

            override fun onError(message: String) {
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
        }
        var didPinch = false
        val zoomGesture = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    didPinch = true
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    camera.setZoom(camera.zoom * detector.scaleFactor)
                    status.text = "zoom " + String.format(Locale.US, "%.1fx", camera.zoom)
                    return true
                }
            })
        glView.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) didPinch = false
            zoomGesture.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                if (!didPinch) {
                    camera.focusAt(e.x / v.width.toFloat(), e.y / v.height.toFloat())
                    focusRing.show(e.x, e.y)
                }
                didPinch = false
            }
            true
        }
        previewBox.addView(glView, FrameLayout.LayoutParams(-1, -1))

        gridOverlay = GridOverlay(this)
        gridOverlay.visibility = View.GONE
        previewBox.addView(gridOverlay, FrameLayout.LayoutParams(-1, -1))

        focusRing = FocusRing(this)
        previewBox.addView(focusRing, FrameLayout.LayoutParams(-1, -1))

        val ring = View(this)
        ring.background = frameRing()
        ring.isClickable = false
        previewBox.addView(ring, FrameLayout.LayoutParams(-1, -1))

        stage.addView(previewBox, FrameLayout.LayoutParams(-1, -1))

        nameToast = TextView(this)
        nameToast.setTextColor(Color.WHITE)
        nameToast.textSize = 12f
        nameToast.letterSpacing = 0.14f
        nameToast.setPadding(dp(14), dp(7), dp(14), dp(7))
        nameToast.background = roundRect(0x99000000.toInt(), dp(18))
        nameToast.alpha = 0f
        val toastLp = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        toastLp.bottomMargin = dp(16)
        stage.addView(nameToast, toastLp)
        return stage
    }

    private fun buildIntensityRow(): View {
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.setPadding(dp(22), dp(2), dp(22), dp(0))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL

        val label = TextView(this)
        label.text = "INTENSITY"
        label.setTextColor(muted)
        label.textSize = 9f
        label.letterSpacing = 0.16f

        val value = TextView(this)
        value.setTextColor(accent)
        value.textSize = 10f
        value.text = String.format(Locale.US, "%.2f", master) + "x"

        row.addView(label)
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(value)
        wrap.addView(row)

        val seek = SeekBar(this)
        seek.max = 200
        seek.setPadding(0, 0, 0, 0)
        seek.progressTintList = ColorStateList.valueOf(accent)
        seek.thumbTintList = ColorStateList.valueOf(accent)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                master = p / 100f
                value.text = String.format(Locale.US, "%.2f", master) + "x"
                pushLook()
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        wrap.addView(seek, LinearLayout.LayoutParams(-1, dp(26)))
        seek.progress = (master * 100f).toInt().coerceIn(0, 200)
        return wrap
    }

    private fun buildCarousel(): View {
        val wrap = FrameLayout(this)
        carousel = FilterCarousel(this)
        carousel.onCenter = { select(it, true) }
        carousel.onTapCenter = { shoot() }
        carousel.setItems(store.entries, currentIndex)
        wrap.addView(carousel, FrameLayout.LayoutParams(-1, -1))

        // the shutter: a fixed ring over the centre of the slider
        shutterRing = View(this)
        shutterRing.background = oval(Color.TRANSPARENT, dp(4), Color.WHITE)
        shutterRing.isClickable = store.entries.isEmpty()
        shutterRing.setOnClickListener { shoot() }
        wrap.addView(shutterRing, FrameLayout.LayoutParams(dp(86), dp(86), Gravity.CENTER))
        return wrap
    }

    private fun buildFilterStrip(): View {
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.setPadding(dp(18), dp(2), dp(18), 0)

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        filterHeader = TextView(this)
        filterHeader.setTextColor(muted)
        filterHeader.textSize = 9f
        filterHeader.letterSpacing = 0.15f
        filterStrengthLabel = TextView(this)
        filterStrengthLabel.setTextColor(accent)
        filterStrengthLabel.textSize = 9f
        filterStrengthLabel.gravity = Gravity.END
        header.addView(filterHeader, LinearLayout.LayoutParams(0, dp(18), 1f))
        header.addView(filterStrengthLabel, LinearLayout.LayoutParams(-2, dp(18)))
        wrap.addView(header)

        filterChipScroll = HorizontalScrollView(this)
        filterChipScroll.isHorizontalScrollBarEnabled = false
        filterChipScroll.overScrollMode = View.OVER_SCROLL_NEVER
        filterChipRow = LinearLayout(this)
        filterChipRow.orientation = LinearLayout.HORIZONTAL
        filterChipRow.gravity = Gravity.CENTER_VERTICAL
        filterChipScroll.addView(filterChipRow, ViewGroup.LayoutParams(-2, -1))
        wrap.addView(filterChipScroll, LinearLayout.LayoutParams(-1, dp(34)))
        rebuildFilterButtons()

        filterStrengthSeek = SeekBar(this)
        filterStrengthSeek.max = 100
        filterStrengthSeek.setPadding(0, 0, 0, 0)
        filterStrengthSeek.progressTintList = ColorStateList.valueOf(accent)
        filterStrengthSeek.thumbTintList = ColorStateList.valueOf(accent)
        filterStrengthSeek.progress = (filterStrength * 100f).toInt().coerceIn(0, 100)
        filterStrengthSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                filterStrength = progress / 100f
                saveFilterSelection()
                updateFilterStrip()
                pushLook()
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        wrap.addView(filterStrengthSeek, LinearLayout.LayoutParams(-1, dp(22)))
        updateFilterStrip()
        return wrap
    }

    private fun currentCameraId(): String =
        store.entries.getOrNull(currentIndex)?.look?.id ?: "ORIGINAL"

    private fun currentCameraFilters(): List<CameraFilter> =
        CameraFilters.forCamera(currentCameraId())

    private fun currentFilter(): CameraFilter =
        currentCameraFilters().getOrElse(selectedFilterIndex) { currentCameraFilters().first() }

    private fun currentFrame(): PhotoFrame =
        PhotoFrames.all.getOrElse(selectedFrameIndex) { PhotoFrames.all.first() }

    private fun rebuildFilterButtons() {
        if (!::filterChipRow.isInitialized) return
        val cameraId = currentCameraId()
        if (filterButtonsForCamera == cameraId && filterChipRow.childCount > 0) return
        filterButtonsForCamera = cameraId
        filterButtons.clear()
        filterChipRow.removeAllViews()
        currentCameraFilters().forEachIndexed { i, filter ->
            val chip = TextView(this)
            chip.text = filter.name.uppercase(Locale.US)
            chip.textSize = 9f
            chip.letterSpacing = 0.04f
            chip.gravity = Gravity.CENTER
            chip.setPadding(dp(11), dp(5), dp(11), dp(5))
            chip.background = roundRect(withAlpha(onSurface, 0.07f), dp(14))
            chip.setOnClickListener { selectFilter(i) }
            val lp = LinearLayout.LayoutParams(-2, dp(30))
            if (i > 0) lp.leftMargin = dp(6)
            filterChipRow.addView(chip, lp)
            filterButtons.add(chip)
        }
        filterChipScroll.post {
            filterButtons.getOrNull(selectedFilterIndex)?.let {
                filterChipScroll.smoothScrollTo(it.left, 0)
            }
        }
    }

    private fun updateFilterStrip() {
        if (!::filterHeader.isInitialized) return
        rebuildFilterButtons()
        val filter = currentFilter()
        filterHeader.text = "SUBFILTER · " + filter.name.uppercase(Locale.US) + " · FRAME " +
            currentFrame().name.uppercase(Locale.US)
        filterStrengthLabel.text = String.format(Locale.US, "%.0f%%", filterStrength * 100f)
        filterButtons.forEachIndexed { i, chip ->
            val selected = i == selectedFilterIndex
            chip.setTextColor(if (selected) bg else muted)
            chip.background = roundRect(
                if (selected) accent else withAlpha(onSurface, 0.07f), dp(14))
        }
    }

    private fun selectFilter(index: Int) {
        val choices = currentCameraFilters()
        if (index !in choices.indices) return
        selectedFilterIndex = index
        val id = currentCameraId()
        val filter = choices[index]
        filterStrength = prefs.getFloat("filterStrength_" + id + "_" + filter.id, 1f)
            .coerceIn(0f, 1f)
        if (::filterStrengthSeek.isInitialized) {
            filterStrengthSeek.progress = (filterStrength * 100f).toInt()
        }
        saveFilterSelection()
        updateFilterStrip()
        pushLook()
    }

    private fun saveFilterSelection() {
        val id = currentCameraId()
        val filter = currentFilter()
        prefs.edit()
            .putString("cameraFilter_" + id, filter.id)
            .putFloat("filterStrength_" + id + "_" + filter.id, filterStrength)
            .apply()
    }

    private fun buildBottomBar(): View {
        val row = FrameLayout(this)
        row.setPadding(0, dp(2), 0, dp(10))

        // gallery corner: latest OpenFilm shot, tap to open it
        thumb = ImageView(this)
        thumb.scaleType = ImageView.ScaleType.CENTER_CROP
        thumb.clipToOutline = true
        val thumbBg = GradientDrawable()
        thumbBg.shape = GradientDrawable.RECTANGLE
        thumbBg.cornerRadius = dp(12).toFloat()
        thumbBg.setColor(withAlpha(onSurface, 0.10f))
        thumbBg.setStroke(dp(2), withAlpha(onSurface, 0.55f))
        thumb.background = thumbBg
        thumb.setOnClickListener { openGallery() }
        val thumbLp = FrameLayout.LayoutParams(dp(46), dp(46),
            Gravity.START or Gravity.CENTER_VERTICAL)
        thumbLp.leftMargin = dp(20)
        row.addView(thumb, thumbLp)

        row.addView(buildModeTabs(), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        val flip = pill("FLIP", 9f)
        flip.background = oval(withAlpha(onSurface, 0.10f), dp(1), withAlpha(onSurface, 0.22f))
        flip.setOnClickListener {
            camera.switchCamera()
            glView.setFrontMirror(camera.useFront)
            Toast.makeText(this, "switching camera", Toast.LENGTH_SHORT).show()
        }
        val flipLp = FrameLayout.LayoutParams(dp(46), dp(46),
            Gravity.END or Gravity.CENTER_VERTICAL)
        flipLp.rightMargin = dp(20)
        row.addView(flip, flipLp)

        val lp = LinearLayout.LayoutParams(-1, dp(66))
        row.layoutParams = lp
        return row
    }

    private fun buildModeTabs(): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        val photo = tabLabel("PHOTO")
        val booth = tabLabel("BOOTH")
        val frames = tabLabel("FRAMES")
        val setupTab = tabLabel("SETUP")

        photo.setOnClickListener { setMode(false) }
        booth.setOnClickListener { setMode(true) }
        frames.setOnClickListener {
            highlightMode(modeRow, 2)
            openFrameStudio()
        }
        setupTab.setOnClickListener {
            highlightMode(modeRow, 3)
            openSettings()
        }

        row.addView(photo)
        row.addView(booth)
        row.addView(frames)
        row.addView(setupTab)
        modeRow = row
        highlightMode(row, if (boothMode) 1 else 0)
        return row
    }

    private fun tabLabel(label: String): TextView {
        val v = TextView(this)
        v.text = label
        v.setTextColor(muted)
        v.textSize = 9.5f
        v.letterSpacing = 0.08f
        v.gravity = Gravity.CENTER
        v.setPadding(dp(6), dp(6), dp(6), dp(6))
        return v
    }

    private fun highlightMode(row: LinearLayout, active: Int) {
        var index = 0
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i)
            if (c is TextView) {
                val on = index == active
                c.setTextColor(if (on) onSurface else muted)
                c.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
                index++
            }
        }
    }

    private fun setMode(isBooth: Boolean) {
        boothMode = isBooth
        highlightMode(modeRow, if (isBooth) 1 else 0)
        Toast.makeText(this,
            if (isBooth) "booth: 4 frames" else "single frame",
            Toast.LENGTH_SHORT).show()
    }

    private fun cycleAspect() {
        aspectIndex = (aspectIndex + 1) % aspects.size
        updateChipBar()
        applyAspect()
    }

    private fun updateChipBar() {
        val mp = if (megapixels.isEmpty()) "..." else megapixels
        chipBar.text = mp + " | " + aspects[aspectIndex] + " | JPG"
    }

    private fun aspectRatio(): Float = when (aspects[aspectIndex]) {
        "1:1" -> 1f
        "16:9" -> 9f / 16f
        else -> 3f / 4f
    }

    private fun applyAspect() {
        val ratio = aspectRatio()
        previewBox.ratio = ratio
        previewBox.requestLayout()
        glView.setPreviewAspect(ratio)
        gridOverlay.cropRatio = ratio
        gridOverlay.gridOn = gridOn
        gridOverlay.visibility = if (gridOn) View.VISIBLE else View.GONE
        gridOverlay.invalidate()
    }

    private fun updateFlashChip() {
        flashChip.text = when (camera.flash) {
            CameraController.Flash.OFF -> "FLASH"
            CameraController.Flash.AUTO -> "AUTO"
            CameraController.Flash.TORCH -> "TORCH"
        }
    }

    private fun restoreCameraControls() {
        camera.setExposureCompensation(prefs.getFloat("cameraEv", 0f))
        val wb = CameraController.WhiteBalance.values()
            .getOrNull(prefs.getInt("cameraWb", 0)) ?: CameraController.WhiteBalance.AUTO
        camera.setWhiteBalance(wb)
        camera.setManualIso(prefs.getInt("cameraIso", -1).takeIf { it > 0 })
        camera.setShutterTimeNs(prefs.getLong("cameraShutterNs", -1L).takeIf { it > 0L })
        camera.setZoom(prefs.getFloat("cameraZoom", 1f))
    }

    private fun shoot() {
        if (busy) return
        busy = true
        shutterRing.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).withEndAction {
            shutterRing.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
        }.start()
        val delay = if (boothMode) 3 else timerSeconds
        countdownTo(delay) {
            camera.flashPulse()
            status.text = if (boothMode) "booth 1/4" else "developing"
            val wait = if (camera.flash == CameraController.Flash.OFF) 0L else 420L
            main.postDelayed({ glView.requestStill() }, wait)
        }
    }

    private fun countdownTo(seconds: Int, then: () -> Unit) {
        if (seconds <= 0) {
            then()
            return
        }
        var left = seconds
        countdown.visibility = View.VISIBLE
        countdown.text = left.toString()
        val tick = object : Runnable {
            override fun run() {
                left--
                if (left <= 0) {
                    countdown.visibility = View.GONE
                    then()
                } else {
                    countdown.text = left.toString()
                    main.postDelayed(this, 1000L)
                }
            }
        }
        main.postDelayed(tick, 1000L)
    }

    private fun handleCapture(bitmap: Bitmap) {
        val cropped = cropToRatio(bitmap, aspectRatio())
        val stamped = if (dateStampEnabled) addDateStamp(cropped) else cropped
        if (boothMode) {
            boothFrames.add(stamped)
            if (boothFrames.size < 4) {
                status.text = "booth " + boothFrames.size + "/4"
                countdownTo(3) {
                    camera.flashPulse()
                    main.postDelayed({ glView.requestStill() }, 420L)
                }
            } else {
                val made = composeStrip(boothFrames)
                boothFrames.clear()
                save(applyPhotoFrame(made))
                busy = false
            }
            return
        }
        save(applyPhotoFrame(stamped))
        busy = false
    }

    private fun addDateStamp(src: Bitmap): Bitmap {
        val stamp = SimpleDateFormat(dateFormats[dateFormatIndex], Locale.US).format(Date())
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val pad = (src.width * 0.018f).coerceAtLeast(8f)
        val margin = (src.width * 0.035f).coerceAtLeast(14f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFF3D7.toInt()
            textSize = (src.width * 0.035f).coerceIn(20f, 62f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        val textWidth = paint.measureText(stamp)
        val baseline = src.height - margin
        val box = RectF(
            src.width - margin - textWidth - pad * 2f,
            baseline - paint.textSize - pad,
            src.width - margin,
            baseline + pad * 0.35f
        )
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x88000000.toInt() }
        canvas.drawRoundRect(box, pad, pad, boxPaint)
        canvas.drawText(stamp, box.left + pad, baseline, paint)
        return out
    }

    private fun applyPhotoFrame(src: Bitmap): Bitmap {
        val frame = currentFrame()
        if (frame.kind == PhotoFrame.Kind.NONE) return src

        val side = (src.width * frame.sideInset).toInt().coerceAtLeast(8)
        val top = (src.width * frame.topInset).toInt().coerceAtLeast(8)
        val extraBottom = (src.width * frame.extraBottomInset).toInt().coerceAtLeast(0)
        val outWidth = src.width + side * 2
        val outHeight = src.height + top * 2 + extraBottom
        val out = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(frame.backgroundColor)
        val photo = RectF(side.toFloat(), top.toFloat(),
            (side + src.width).toFloat(), (top + src.height).toFloat())
        val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
        canvas.drawBitmap(src, null, photo, imagePaint)

        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when (frame.kind) {
                PhotoFrame.Kind.NOIR, PhotoFrame.Kind.FILM -> 0x99FFFFFF.toInt()
                else -> 0x665D4B38
            }
            style = Paint.Style.STROKE
            strokeWidth = (src.width * 0.0025f).coerceAtLeast(2f)
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when (frame.kind) {
                PhotoFrame.Kind.NOIR, PhotoFrame.Kind.FILM -> 0xFFEDE6D7.toInt()
                else -> 0xFF493A2B.toInt()
            }
            textSize = (src.width * 0.03f).coerceIn(18f, 56f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        val stamp = SimpleDateFormat(dateFormats[dateFormatIndex], Locale.US).format(Date())

        when (frame.kind) {
            PhotoFrame.Kind.INSTANT -> {
                val baseline = photo.bottom + top + extraBottom * 0.58f
                val brand = "OPENFILM"
                val brandWidth = text.measureText(brand)
                canvas.drawText(brand, (outWidth - brandWidth) / 2f, baseline, text)
                text.textSize *= 0.68f
                canvas.drawText(stamp, photo.left, baseline + text.textSize * 1.15f, text)
            }
            PhotoFrame.Kind.FILM -> {
                val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE7D8B8.toInt() }
                val holeW = side * 0.42f
                val holeH = (top * 0.34f).coerceAtLeast(8f)
                val count = (src.height / (src.width * 0.11f)).toInt().coerceIn(5, 24)
                for (i in 0 until count) {
                    val cy = photo.top + (photo.height() * (i + 0.5f) / count)
                    val l = RectF(side * 0.29f, cy - holeH / 2f, side * 0.29f + holeW, cy + holeH / 2f)
                    val r = RectF(outWidth - side * 0.29f - holeW, cy - holeH / 2f,
                        outWidth - side * 0.29f, cy + holeH / 2f)
                    canvas.drawRoundRect(l, holeH * 0.22f, holeH * 0.22f, holePaint)
                    canvas.drawRoundRect(r, holeH * 0.22f, holeH * 0.22f, holePaint)
                }
                text.textSize *= 0.72f
                canvas.drawText("35 MM", side.toFloat(), top * 0.72f, text)
                val label = "OPENFILM  ·  " + stamp
                val labelWidth = text.measureText(label)
                canvas.drawText(label, outWidth - side - labelWidth, top * 0.72f, text)
            }
            PhotoFrame.Kind.CREAM, PhotoFrame.Kind.NOIR -> {
                val inset = (src.width * 0.012f).coerceAtLeast(3f)
                canvas.drawRect(RectF(photo.left - inset, photo.top - inset,
                    photo.right + inset, photo.bottom + inset), stroke)
            }
            PhotoFrame.Kind.DATE -> {
                val baseline = photo.bottom + top + extraBottom * 0.58f
                val label = stamp
                canvas.drawText("OPENFILM", photo.left, baseline, text)
                val dateWidth = text.measureText(label)
                canvas.drawText(label, outWidth - photo.left - dateWidth, baseline, text)
            }
            PhotoFrame.Kind.NONE -> Unit
        }
        return out
    }

    private fun cropToRatio(src: Bitmap, ratio: Float): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return src
        val current = w.toFloat() / h.toFloat()
        if (current > ratio - 0.008f && current < ratio + 0.008f) return src
        return try {
            if (current > ratio) {
                val cw = (h * ratio).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(src, (w - cw) / 2, 0, cw, h)
            } else {
                val ch = (w / ratio).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(src, 0, (h - ch) / 2, w, ch)
            }
        } catch (t: Throwable) {
            src
        }
    }

    private fun composeStrip(frames: List<Bitmap>): Bitmap {
        if (frames.isEmpty()) return Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val fw = frames[0].width
        val fh = frames[0].height
        val margin = (fw * 0.035f).toInt().coerceAtLeast(6)
        val footer = (fh * 0.10f).toInt().coerceAtLeast(40)
        val outW = fw + margin * 2
        val outH = fh * frames.size + margin * (frames.size + 1) + footer
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(0xFFF6F1E7.toInt())
        var y = margin
        for (f in frames) {
            canvas.drawBitmap(f, margin.toFloat(), y.toFloat(), null)
            y += fh + margin
        }
        val paint = Paint()
        paint.isAntiAlias = true
        paint.color = 0xFF3A332B.toInt()
        paint.textSize = footer * 0.34f
        paint.letterSpacing = 0.12f
        canvas.drawText("OPENFILM", margin.toFloat(), y + footer * 0.55f, paint)
        paint.textSize = footer * 0.28f
        val stamp = SimpleDateFormat("yyyy.MM.dd", Locale.US).format(Date())
        val tw = paint.measureText(stamp)
        canvas.drawText(stamp, outW - margin - tw, y + footer * 0.55f, paint)
        return out
    }

    private fun save(bitmap: Bitmap) {
        try {
            val name = "OpenFilm_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(Date()) + ".jpg"
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues()
                values.put(MediaStore.Images.Media.DISPLAY_NAME, name)
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/OpenFilm")
                val uri = contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                contentResolver.openOutputStream(uri!!)!!.use {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)
                }
                latestUri = uri
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES), "OpenFilm")
                dir.mkdirs()
                val file = File(dir, name)
                FileOutputStream(file).use {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)
                }
                MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath),
                    arrayOf("image/jpeg")) { _, u -> if (u != null) latestUri = u }
            }
            thumb.setImageBitmap(thumbOf(bitmap))
            status.text = "saved " + bitmap.width + "x" + bitmap.height
            Toast.makeText(this, "saved " + name, Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            status.text = "save failed: " + t.message
        }
    }

    /** Keeps the aspect; the ImageView centre-crops it, so nothing is squashed. */
    private fun thumbOf(src: Bitmap): Bitmap {
        val k = dp(96).toFloat() / minOf(src.width, src.height).coerceAtLeast(1)
        if (k >= 1f) return src
        return Bitmap.createScaledBitmap(src,
            (src.width * k).toInt().coerceAtLeast(1),
            (src.height * k).toInt().coerceAtLeast(1), true)
    }

    private fun refreshGalleryThumb() {
        Thread {
            var found: Uri? = null
            var bmp: Bitmap? = null
            try {
                val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val sel: String
                val args: Array<String>
                if (Build.VERSION.SDK_INT >= 29) {
                    sel = MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?"
                    args = arrayOf("Pictures/OpenFilm%")
                } else {
                    sel = MediaStore.Images.Media.DATA + " LIKE ?"
                    args = arrayOf("%/OpenFilm/%")
                }
                contentResolver.query(base, arrayOf(MediaStore.Images.Media._ID), sel, args,
                    MediaStore.Images.Media.DATE_ADDED + " DESC")?.use { c ->
                    if (c.moveToFirst()) found = ContentUris.withAppendedId(base, c.getLong(0))
                }
                val u = found
                if (u != null) bmp = decodeThumb(u)
            } catch (t: Throwable) {
                // no permission or no shots yet: the corner just stays empty
            }
            val u2 = found
            val b2 = bmp
            main.post {
                if (u2 != null && latestUri == null) latestUri = u2
                if (b2 != null) thumb.setImageBitmap(b2)
            }
        }.start()
    }

    private fun decodeThumb(u: Uri): Bitmap? {
        val target = dp(96)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= target &&
            bounds.outHeight / (sample * 2) >= target) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun openGallery() {
        val u = latestUri
        try {
            val i = if (u != null) {
                Intent(Intent.ACTION_VIEW).setDataAndType(u, "image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            }
            startActivity(i)
        } catch (t: Throwable) {
            Toast.makeText(this, "no gallery app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openLooks() {
        if (store.entries.isEmpty()) {
            val col = sheet("Looks", "no packs installed")
            val hint = TextView(this)
            hint.text = "run  make extract PKG=../proccd/ProCCD.apkm\nthen  make bundle && make build"
            hint.setTextColor(muted)
            hint.textSize = 12f
            hint.setPadding(0, dp(22), 0, dp(10))
            col.addView(hint)
            return
        }
        val col = sheet("Looks", store.entries.size.toString() + " film looks - tap to apply")
        store.entries.forEachIndexed { i, e ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(10), dp(9), dp(10), dp(9))
            row.background = roundRect(
                if (i == currentIndex) withAlpha(accent, 0.14f) else Color.TRANSPARENT, dp(16))
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.topMargin = dp(4)

            val cover = store.cover(e)
            val iv = ImageView(this)
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            iv.clipToOutline = true
            iv.background = roundRect(withAlpha(onSurface, 0.12f), dp(12))
            if (cover != null) iv.setImageBitmap(cover)
            row.addView(iv, LinearLayout.LayoutParams(dp(46), dp(46)))

            val texts = LinearLayout(this)
            texts.orientation = LinearLayout.VERTICAL
            texts.setPadding(dp(14), 0, 0, 0)

            val n = TextView(this)
            n.text = e.look.name
            n.setTextColor(if (i == currentIndex) accent else onSurface)
            n.textSize = 15f

            val meta = TextView(this)
            meta.text = if (e.look.usesLut) "cube LUT" else "parameter grade"
            meta.setTextColor(muted)
            meta.textSize = 10f

            texts.addView(n)
            texts.addView(meta)
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

            row.setOnClickListener {
                select(i)
                closeSheet()
            }
            col.addView(row, lp)
        }
    }

    private fun openFrameStudio() {
        closeSheet()
        frameOptionRows.clear()
        val col = sheet("Frames", "Choose a border for upcoming captures")

        val mainPreview = FramePreviewView(this, currentFrame())
        frameStudioPreview = mainPreview
        val previewLp = LinearLayout.LayoutParams(-1, dp(190))
        previewLp.topMargin = dp(18)
        previewLp.bottomMargin = dp(10)
        col.addView(mainPreview, previewLp)

        val nameLabel = TextView(this)
        frameStudioName = nameLabel
        nameLabel.setTextColor(onSurface)
        nameLabel.textSize = 16f
        nameLabel.setTypeface(null, Typeface.BOLD)
        col.addView(nameLabel)

        val hint = TextView(this)
        hint.text = "Frame is applied after capture and saved with the photo."
        hint.setTextColor(muted)
        hint.textSize = 11f
        hint.setPadding(0, dp(4), 0, dp(12))
        col.addView(hint)

        PhotoFrames.all.forEachIndexed { i, frame ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(10), dp(8), dp(12), dp(8))
            row.background = roundRect(withAlpha(onSurface, 0.05f), dp(16))
            val rowLp = LinearLayout.LayoutParams(-1, -2)
            rowLp.topMargin = dp(6)

            row.addView(FramePreviewView(this, frame), LinearLayout.LayoutParams(dp(86), dp(62)))
            val copy = LinearLayout(this)
            copy.orientation = LinearLayout.VERTICAL
            copy.setPadding(dp(12), 0, 0, 0)
            val title = TextView(this)
            title.text = frame.name
            title.setTextColor(onSurface)
            title.textSize = 14f
            val detail = TextView(this)
            detail.text = frame.description
            detail.setTextColor(muted)
            detail.textSize = 10f
            copy.addView(title)
            copy.addView(detail)
            row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            row.setOnClickListener { selectFrame(i) }
            col.addView(row, rowLp)
            frameOptionRows.add(row)
        }

        val apply = TextView(this)
        apply.text = "USE THIS FRAME"
        apply.textSize = 12f
        apply.letterSpacing = 0.12f
        apply.gravity = Gravity.CENTER
        apply.setTextColor(bg)
        apply.setPadding(dp(16), dp(13), dp(16), dp(13))
        apply.background = roundRect(accent, dp(18))
        val applyLp = LinearLayout.LayoutParams(-1, -2)
        applyLp.topMargin = dp(16)
        apply.setOnClickListener {
            prefs.edit().putInt("frameIndex", selectedFrameIndex).apply()
            closeSheet()
            status.text = "frame: " + currentFrame().name
        }
        col.addView(apply, applyLp)
        updateFrameStudio()
    }

    private fun selectFrame(index: Int) {
        if (index !in PhotoFrames.all.indices) return
        selectedFrameIndex = index
        prefs.edit().putInt("frameIndex", selectedFrameIndex).apply()
        updateFrameStudio()
        updateFilterStrip()
    }

    private fun updateFrameStudio() {
        val frame = currentFrame()
        frameStudioPreview?.frame = frame
        frameStudioPreview?.invalidate()
        frameStudioName?.text = frame.name
        frameOptionRows.forEachIndexed { i, row ->
            row.background = roundRect(
                if (i == selectedFrameIndex) withAlpha(accent, 0.16f)
                else withAlpha(onSurface, 0.05f), dp(16))
        }
    }

    private fun openSettings() {
        val col = sheet("Setup / Pro", "tap a row to cycle; pinch the viewfinder to zoom")

        val flashRow = settingsRow("Flash", flashLabel(), col)
        flashRow.setOnClickListener {
            camera.toggleFlash()
            updateFlashChip()
            updateSettingValue(flashRow, flashLabel())
        }

        val timerRow = settingsRow("Self timer", timerLabel(), col)
        timerRow.setOnClickListener {
            timerSeconds = when (timerSeconds) {
                0 -> 3
                3 -> 10
                else -> 0
            }
            updateSettingValue(timerRow, timerLabel())
        }

        val gridRow = settingsRow("Grid", if (gridOn) "on" else "off", col)
        gridRow.setOnClickListener {
            gridOn = !gridOn
            applyAspect()
            updateSettingValue(gridRow, if (gridOn) "on" else "off")
        }

        val aspectRow = settingsRow("Crop", aspects[aspectIndex], col)
        aspectRow.setOnClickListener {
            cycleAspect()
            updateSettingValue(aspectRow, aspects[aspectIndex])
        }

        val exposureRow = settingsRow("Exposure", exposureLabel(), col)
        exposureRow.setOnClickListener {
            val next = if (camera.exposureCompensation + 0.49f >= camera.maxExposureCompensationStops) {
                camera.minExposureCompensationStops
            } else {
                (camera.exposureCompensation + 0.5f).coerceAtMost(camera.maxExposureCompensationStops)
            }
            camera.setExposureCompensation(next)
            updateSettingValue(exposureRow, exposureLabel())
        }

        val isoRow = settingsRow("ISO", isoLabel(), col)
        isoRow.setOnClickListener {
            if (!camera.supportsManualExposure) {
                Toast.makeText(this, "manual ISO is not supported by this camera", Toast.LENGTH_SHORT).show()
            } else {
                val range = camera.isoRange
                val choices = isoChoices.filter { requested ->
                    if (requested == null) true
                    else range == null || (requested >= range.lower && requested <= range.upper)
                }
                val current = choices.indexOf(camera.manualIso).coerceAtLeast(0)
                camera.setManualIso(choices[(current + 1) % choices.size])
                updateSettingValue(isoRow, isoLabel())
            }
        }

        val shutterRow = settingsRow("Shutter", shutterLabel(), col)
        shutterRow.setOnClickListener {
            if (!camera.supportsManualExposure) {
                Toast.makeText(this, "manual shutter is not supported by this camera", Toast.LENGTH_SHORT).show()
            } else {
                val range = camera.shutterRangeNs
                val choices = shutterChoices.filter { choice ->
                    val requested = choice.second
                    if (requested == null) true
                    else range == null || (requested >= range.lower && requested <= range.upper)
                }
                val current = choices.indexOfFirst { it.second == camera.shutterTimeNs }.coerceAtLeast(0)
                val next = choices[(current + 1) % choices.size]
                camera.setShutterTimeNs(next.second)
                updateSettingValue(shutterRow, shutterLabel())
            }
        }

        val wbRow = settingsRow("White balance", camera.whiteBalance.label, col)
        wbRow.setOnClickListener {
            val modes = camera.supportedWhiteBalances.ifEmpty { listOf(CameraController.WhiteBalance.AUTO) }
            val current = modes.indexOf(camera.whiteBalance).coerceAtLeast(0)
            camera.setWhiteBalance(modes[(current + 1) % modes.size])
            updateSettingValue(wbRow, camera.whiteBalance.label)
        }

        val zoomRow = settingsRow("Zoom", zoomLabel(), col)
        zoomRow.setOnClickListener {
            val choices = listOf(1f, 1.5f, 2f, 3f, 4f).filter { it <= camera.maxZoom + 0.01f }
                .ifEmpty { listOf(1f) }
            val current = choices.indexOfFirst { kotlin.math.abs(it - camera.zoom) < 0.03f }
                .coerceAtLeast(0)
            camera.setZoom(choices[(current + 1) % choices.size])
            updateSettingValue(zoomRow, zoomLabel())
        }

        val stampRow = settingsRow("Date stamp", if (dateStampEnabled) "on" else "off", col)
        stampRow.setOnClickListener {
            dateStampEnabled = !dateStampEnabled
            updateSettingValue(stampRow, if (dateStampEnabled) "on" else "off")
        }

        val dateFormatRow = settingsRow("Stamp format", dateFormats[dateFormatIndex], col)
        dateFormatRow.setOnClickListener {
            dateFormatIndex = (dateFormatIndex + 1) % dateFormats.size
            updateSettingValue(dateFormatRow, dateFormats[dateFormatIndex])
        }

        val cameraRow = settingsRow("Lens", if (camera.useFront) "front" else "back", col)
        cameraRow.setOnClickListener {
            camera.switchCamera()
            glView.setFrontMirror(camera.useFront)
            updateSettingValue(cameraRow, if (camera.useFront) "front" else "back")
        }
    }

    private fun updateSettingValue(row: LinearLayout, value: String) {
        (row.getChildAt(2) as? TextView)?.text = value
    }

    private fun exposureLabel(): String =
        String.format(Locale.US, "%+.1f EV", camera.exposureCompensation)

    private fun isoLabel(): String = when {
        !camera.supportsManualExposure -> "not supported"
        camera.manualIso == null -> "auto"
        else -> "ISO " + camera.manualIso
    }

    private fun shutterLabel(): String {
        if (!camera.supportsManualExposure) return "not supported"
        val ns = camera.shutterTimeNs ?: return "auto"
        return shutterChoices.firstOrNull { it.second == ns }?.first
            ?: String.format(Locale.US, "1/%d", (1_000_000_000L / ns).coerceAtLeast(1L))
    }

    private fun zoomLabel(): String = String.format(Locale.US, "%.1fx", camera.zoom)

    private fun flashLabel(): String = when (camera.flash) {
        CameraController.Flash.OFF -> "off"
        CameraController.Flash.AUTO -> "auto (torch on shot)"
        CameraController.Flash.TORCH -> "torch"
    }

    private fun timerLabel(): String =
        if (timerSeconds == 0) "off" else timerSeconds.toString() + "s"

    private fun closeSheet() {
        val o = sheetOverlay
        if (o != null) root.removeView(o)
        sheetOverlay = null
    }

    private fun sheet(title: String, subtitle: String): LinearLayout {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(22), dp(32), dp(22), dp(32))

        val t = TextView(this)
        t.text = title
        t.setTextColor(onSurface)
        t.textSize = 24f
        t.setTypeface(t.typeface, Typeface.BOLD)

        val s = TextView(this)
        s.text = subtitle
        s.setTextColor(muted)
        s.textSize = 12f

        col.addView(t)
        col.addView(s)

        val overlay = FrameLayout(this)
        overlay.setBackgroundColor(withAlpha(body, 0.99f))
        sheetOverlay = overlay

        val scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(col, ViewGroup.LayoutParams(-1, -2))
        overlay.addView(scroll, FrameLayout.LayoutParams(-1, -1))

        val close = TextView(this)
        close.text = "x"
        close.setTextColor(onSurface)
        close.textSize = 16f
        close.gravity = Gravity.CENTER
        close.background = oval(withAlpha(onSurface, 0.10f))
        close.setOnClickListener { closeSheet() }
        val clp = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END)
        clp.topMargin = dp(28)
        clp.rightMargin = dp(22)
        overlay.addView(close, clp)

        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        return col
    }

    private fun settingsRow(label: String, value: String, parent: LinearLayout): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(14), dp(16), dp(14), dp(16))
        row.background = roundRect(withAlpha(onSurface, 0.05f), dp(16))
        val lp = LinearLayout.LayoutParams(-1, -2)
        lp.topMargin = dp(8)

        val l = TextView(this)
        l.text = label
        l.setTextColor(onSurface)
        l.textSize = 15f

        val v = TextView(this)
        v.text = value
        v.setTextColor(accent)
        v.textSize = 13f

        row.addView(l)
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(v)
        parent.addView(row, lp)
        return row
    }

    private fun select(index: Int, announce: Boolean = false) {
        if (index !in store.entries.indices) return
        currentIndex = index
        val e = store.entries[index]
        loadFilterSelection(e.look.id)
        if (::filterStrengthSeek.isInitialized) {
            filterStrengthSeek.progress = (filterStrength * 100f).toInt()
        }
        updateFilterStrip()
        lookName.text = if (e.look.usesLut) e.look.name + " / cube" else e.look.name
        pushLook()
        if (carousel.centerIndex() != index) carousel.scrollToIndex(index, announce.not())
        if (announce) {
            nameToast.text = e.look.name.uppercase(Locale.US)
            nameToast.animate().cancel()
            nameToast.alpha = 1f
            nameToast.animate().alpha(0f).setStartDelay(900L).setDuration(350L).start()
        }
    }

    private fun pushLook() {
        val e = store.entries.getOrNull(currentIndex)
        if (e == null) {
            glView.submitLook(Look.NEUTRAL, null, 1f, CameraFilters.all.first(), filterStrength)
        } else {
            glView.submitLook(e.look, store.lutBytes(e), master, currentFilter(), filterStrength)
        }
    }

    private inner class PreviewBox(context: Context) : FrameLayout(context) {
        var ratio = 0.75f
        private val box = android.graphics.Rect()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val availW = MeasureSpec.getSize(widthMeasureSpec)
            val availH = MeasureSpec.getSize(heightMeasureSpec)
            var w = availW
            var h = (w / ratio).toInt()
            if (h > availH) {
                h = availH
                w = (h * ratio).toInt()
            }
            val left = (availW - w) / 2
            val top = (availH - h) / 2
            box.set(left, top, left + w, top + h)
            val wex = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
            val hex = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            for (i in 0 until childCount) getChildAt(i).measure(wex, hex)
            setMeasuredDimension(availW, availH)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            for (i in 0 until childCount) {
                getChildAt(i).layout(box.left, box.top, box.right, box.bottom)
            }
        }
    }

    /**
     * Instagram-style filter slider. The item under the fixed shutter ring is
     * the active look and changes live while swiping; tap it to shoot, tap a
     * neighbour to bring it to the centre.
     */
    private inner class FilterCarousel(context: Context) : HorizontalScrollView(context) {
        var onCenter: ((Int) -> Unit)? = null
        var onTapCenter: (() -> Unit)? = null

        private val row = LinearLayout(context)
        private val itemW = dp(72)
        private val circle = dp(64)
        private var touching = false
        private var lastCenter = 0
        private var wantIndex = 0
        private var pendingScroll = true
        private val settle = Runnable { snap() }

        init {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            addView(row, ViewGroup.LayoutParams(-2, -1))
        }

        fun setItems(entries: List<LookStore.Entry>, start: Int) {
            row.removeAllViews()
            wantIndex = start.coerceIn(0, maxOf(entries.size - 1, 0))
            lastCenter = wantIndex
            pendingScroll = true
            if (entries.isEmpty()) {
                val card = TextView(context)
                card.text = "no looks yet - run  make extract"
                card.setTextColor(muted)
                card.textSize = 11f
                card.gravity = Gravity.CENTER
                card.background = roundRect(withAlpha(onSurface, 0.08f), dp(14))
                card.setOnClickListener { openLooks() }
                row.addView(card, LinearLayout.LayoutParams(dp(220), dp(52)))
                return
            }
            entries.forEachIndexed { i, e ->
                val cell = FrameLayout(context)
                cell.tag = "item"
                val cover = store.cover(e)
                val iv = ImageView(context)
                iv.scaleType = ImageView.ScaleType.CENTER_CROP
                iv.clipToOutline = true
                iv.background = oval(
                    if (cover == null) withAlpha(onSurface, 0.18f) else Color.TRANSPARENT)
                if (cover != null) iv.setImageBitmap(cover)
                cell.addView(iv, FrameLayout.LayoutParams(circle, circle, Gravity.CENTER))
                if (cover == null) {
                    val t = TextView(context)
                    t.text = e.look.name.take(3)
                    t.setTextColor(onSurface)
                    t.textSize = 12f
                    t.gravity = Gravity.CENTER
                    cell.addView(t, FrameLayout.LayoutParams(circle, circle, Gravity.CENTER))
                }
                cell.setOnClickListener {
                    if (i == centerIndex()) onTapCenter?.invoke() else scrollToIndex(i, true)
                }
                row.addView(cell, LinearLayout.LayoutParams(itemW, -1))
            }
        }

        fun centerIndex(): Int {
            val n = row.childCount
            if (n == 0) return 0
            return ((scrollX + itemW / 2) / itemW).coerceIn(0, n - 1)
        }

        fun scrollToIndex(i: Int, animate: Boolean) {
            if (row.childCount == 0) return
            val idx = i.coerceIn(0, row.childCount - 1)
            wantIndex = idx
            if (width == 0 || row.width < width) {
                pendingScroll = true
                return
            }
            if (animate) smoothScrollTo(idx * itemW, 0) else scrollTo(idx * itemW, 0)
        }

        private fun snap() {
            if (touching || row.childCount == 0) return
            val target = centerIndex() * itemW
            if (scrollX != target) smoothScrollTo(target, 0)
        }

        private fun updateVisuals() {
            val mid = scrollX + width / 2f
            for (i in 0 until row.childCount) {
                val c = row.getChildAt(i)
                if (c.tag != "item") continue
                val d = Math.min(Math.abs((c.left + c.width / 2f) - mid) / itemW, 1f)
                val s = 1f - 0.38f * d
                val cell = c as FrameLayout
                for (k in 0 until cell.childCount) {
                    val v = cell.getChildAt(k)
                    v.scaleX = s
                    v.scaleY = s
                    v.alpha = 1f - 0.45f * d
                }
            }
        }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            super.onSizeChanged(w, h, ow, oh)
            val pad = ((w - itemW) / 2).coerceAtLeast(0)
            if (row.childCount > 0 && row.getChildAt(0).tag == "item" && row.paddingLeft != pad) {
                row.setPadding(pad, 0, pad, 0)
                pendingScroll = true
            }
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (pendingScroll && width > 0 && row.width >= width && row.childCount > 0) {
                pendingScroll = false
                lastCenter = wantIndex
                scrollTo(wantIndex * itemW, 0)
            }
            updateVisuals()
        }

        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            updateVisuals()
            if (row.childCount == 0) return
            val c = centerIndex()
            if (c != lastCenter) {
                lastCenter = c
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onCenter?.invoke(c)
            }
            removeCallbacks(settle)
            if (!touching) postDelayed(settle, 80L)
        }

        override fun fling(velocityX: Int) {
            super.fling(velocityX / 3)
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touching = true
                    removeCallbacks(settle)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    removeCallbacks(settle)
                    postDelayed(settle, 80L)
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    private inner class FramePreviewView(
        context: Context,
        var frame: PhotoFrame
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return
            val outer = RectF(dp(4).toFloat(), dp(4).toFloat(),
                width - dp(4).toFloat(), height - dp(4).toFloat())
            val fill = if (frame.kind == PhotoFrame.Kind.NONE) 0xFF26231F.toInt()
                else frame.backgroundColor
            paint.color = fill
            paint.style = Paint.Style.FILL
            canvas.drawRoundRect(outer, dp(7).toFloat(), dp(7).toFloat(), paint)

            val side = outer.width() * frame.sideInset
            val top = outer.width() * frame.topInset
            val extra = outer.width() * frame.extraBottomInset
            val photo = if (frame.kind == PhotoFrame.Kind.NONE) RectF(outer)
                else RectF(outer.left + side, outer.top + top,
                    outer.right - side, outer.bottom - top - extra)
            drawSamplePhoto(canvas, photo)

            when (frame.kind) {
                PhotoFrame.Kind.INSTANT -> {
                    paint.color = 0xFF493A2B.toInt()
                    paint.textSize = (outer.width() * 0.07f).coerceAtLeast(dp(8).toFloat())
                    paint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    val label = "OPENFILM"
                    canvas.drawText(label, outer.centerX() - paint.measureText(label) / 2f,
                        photo.bottom + (outer.bottom - photo.bottom) * 0.72f, paint)
                }
                PhotoFrame.Kind.FILM -> {
                    paint.color = 0xFFE7D8B8.toInt()
                    val holeW = side * 0.42f
                    val holeH = top * 0.38f
                    for (i in 1..3) {
                        val cy = photo.top + photo.height() * i / 4f
                        canvas.drawRoundRect(RectF(outer.left + side * 0.29f, cy - holeH / 2f,
                            outer.left + side * 0.29f + holeW, cy + holeH / 2f),
                            holeH * 0.2f, holeH * 0.2f, paint)
                        canvas.drawRoundRect(RectF(outer.right - side * 0.29f - holeW, cy - holeH / 2f,
                            outer.right - side * 0.29f, cy + holeH / 2f),
                            holeH * 0.2f, holeH * 0.2f, paint)
                    }
                    paint.textSize = (outer.width() * 0.045f).coerceAtLeast(dp(6).toFloat())
                    canvas.drawText("35 MM", outer.left + side * 0.22f,
                        outer.top + top * 0.72f, paint)
                }
                PhotoFrame.Kind.CREAM, PhotoFrame.Kind.NOIR -> {
                    paint.color = if (frame.kind == PhotoFrame.Kind.NOIR) 0xBBFFFFFF.toInt()
                        else 0x88644F38.toInt()
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = dp(1).toFloat()
                    canvas.drawRect(photo, paint)
                    paint.style = Paint.Style.FILL
                }
                PhotoFrame.Kind.DATE -> {
                    paint.color = 0xFF493A2B.toInt()
                    paint.textSize = (outer.width() * 0.055f).coerceAtLeast(dp(7).toFloat())
                    paint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    canvas.drawText("'98  ·  FILM", photo.left,
                        photo.bottom + (outer.bottom - photo.bottom) * 0.72f, paint)
                }
                PhotoFrame.Kind.NONE -> Unit
            }
        }

        private fun drawSamplePhoto(canvas: Canvas, rect: RectF) {
            if (rect.width() <= 0f || rect.height() <= 0f) return
            val save = canvas.save()
            canvas.clipRect(rect)
            paint.style = Paint.Style.FILL
            paint.color = 0xFFB8DDE5.toInt()
            canvas.drawRect(rect, paint)
            paint.color = 0xFFFFD181.toInt()
            canvas.drawCircle(rect.left + rect.width() * 0.74f,
                rect.top + rect.height() * 0.28f, rect.height() * 0.11f, paint)
            val farHill = Path().apply {
                moveTo(rect.left, rect.top + rect.height() * 0.72f)
                lineTo(rect.left + rect.width() * 0.28f, rect.top + rect.height() * 0.48f)
                lineTo(rect.left + rect.width() * 0.54f, rect.top + rect.height() * 0.71f)
                lineTo(rect.right, rect.top + rect.height() * 0.52f)
                lineTo(rect.right, rect.bottom)
                lineTo(rect.left, rect.bottom)
                close()
            }
            paint.color = 0xFF7B9B76.toInt()
            canvas.drawPath(farHill, paint)
            val nearHill = Path().apply {
                moveTo(rect.left, rect.top + rect.height() * 0.82f)
                lineTo(rect.left + rect.width() * 0.34f, rect.top + rect.height() * 0.68f)
                lineTo(rect.left + rect.width() * 0.66f, rect.top + rect.height() * 0.86f)
                lineTo(rect.right, rect.top + rect.height() * 0.67f)
                lineTo(rect.right, rect.bottom)
                lineTo(rect.left, rect.bottom)
                close()
            }
            paint.color = 0xFF465F4B.toInt()
            canvas.drawPath(nearHill, paint)
            canvas.restoreToCount(save)
        }
    }

    private inner class GridOverlay(context: Context) : View(context) {
        var gridOn = false
        var cropRatio = 0.75f

        private val linePaint = Paint().apply {
            color = 0x40FFFFFF
            strokeWidth = resources.displayMetrics.density
            isAntiAlias = true
            style = Paint.Style.STROKE
        }
        private val cropPaint = Paint().apply {
            color = 0xCCFFFFFF.toInt()
            strokeWidth = 2f * resources.displayMetrics.density
            isAntiAlias = true
            style = Paint.Style.STROKE
        }
        private val dimPaint = Paint().apply { color = 0x7A000000 }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            if (gridOn) {
                for (i in 1..2) {
                    canvas.drawLine(w * i / 3f, 0f, w * i / 3f, h, linePaint)
                    canvas.drawLine(0f, h * i / 3f, w, h * i / 3f, linePaint)
                }
            }

            val viewRatio = w / h
            if (cropRatio > viewRatio - 0.01f && cropRatio < viewRatio + 0.01f) return

            val crop = RectF()
            if (cropRatio < viewRatio) {
                val cw = h * cropRatio
                crop.set((w - cw) / 2f, 0f, (w + cw) / 2f, h)
            } else {
                val ch = w / cropRatio
                crop.set(0f, (h - ch) / 2f, w, (h + ch) / 2f)
            }

            canvas.drawRect(0f, 0f, w, crop.top, dimPaint)
            canvas.drawRect(0f, crop.bottom, w, h, dimPaint)
            canvas.drawRect(0f, crop.top, crop.left, crop.bottom, dimPaint)
            canvas.drawRect(crop.right, crop.top, w, crop.bottom, dimPaint)
            canvas.drawRect(crop, cropPaint)
            canvas.drawCircle(crop.left, crop.top, 3f * resources.displayMetrics.density, cropPaint)
            canvas.drawCircle(crop.right, crop.top, 3f * resources.displayMetrics.density, cropPaint)
            canvas.drawCircle(crop.left, crop.bottom, 3f * resources.displayMetrics.density, cropPaint)
            canvas.drawCircle(crop.right, crop.bottom, 3f * resources.displayMetrics.density, cropPaint)
        }
    }

    private inner class FocusRing(context: Context) : View(context) {
        private val paint = Paint().apply {
            color = 0xCCFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2f * resources.displayMetrics.density
            isAntiAlias = true
        }
        private var cx = -1f
        private var cy = -1f
        private val hide = Runnable {
            cx = -1f
            cy = -1f
            invalidate()
        }

        fun show(x: Float, y: Float) {
            cx = x
            cy = y
            invalidate()
            main.removeCallbacks(hide)
            main.postDelayed(hide, 900L)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (cx < 0f) return
            canvas.drawCircle(cx, cy, 34f * resources.displayMetrics.density, paint)
        }
    }

    private fun updateRotation() {
        val rot = try {
            windowManager.defaultDisplay.rotation
        } catch (t: Throwable) {
            Surface.ROTATION_0
        }
        val deg = when (rot) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        if (deg != lastRotation) {
            lastRotation = deg
            glView.setDeviceRotation(deg)
        }
    }

    private val orientationListener: OrientationEventListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(angle: Int) {
                updateRotation()
            }
        }
    }

    private fun ensurePermissions() {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT <= 28 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 7)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
            status.text = "camera permission denied"
        }
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
        if (orientationListener.canDetectOrientation()) orientationListener.enable()
        updateRotation()
    }

    override fun onPause() {
        orientationListener.disable()
        saveFilterSelection()
        prefs.edit()
            .putString("look", store.entries.getOrNull(currentIndex)?.look?.name ?: "")
            .putFloat("master", master)
            .putInt("aspect", aspectIndex)
            .putBoolean("dateStamp", dateStampEnabled)
            .putInt("dateFormat", dateFormatIndex)
            .putInt("frameIndex", selectedFrameIndex)
            .putFloat("cameraEv", camera.exposureCompensation)
            .putInt("cameraIso", camera.manualIso ?: -1)
            .putLong("cameraShutterNs", camera.shutterTimeNs ?: -1L)
            .putInt("cameraWb", camera.whiteBalance.ordinal)
            .putFloat("cameraZoom", camera.zoom)
            .apply()
        camera.stop()
        glView.onPause()
        super.onPause()
    }
}
