#!/usr/bin/env bash
# Replaces MainActivity.kt: Material You shell + filter strip + full filter list.
set -euo pipefail
D=app/src/main/java/com/openfilm/cam
mkdir -p "$D"

cat > "$D/MainActivity.kt" <<'OF_MAIN'
package com.openfilm.cam

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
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

    private lateinit var root: FrameLayout
    private lateinit var lookName: TextView
    private lateinit var status: TextView
    private lateinit var strip: LinearLayout

    private var currentIndex = 0
    private var master = 1.0f

    private var accent = 0xFFD8B08C.toInt()
    private var surface = 0xFF171614.toInt()
    private var bg = 0xFF0B0A09.toInt()
    private var onSurface = 0xFFF3EFEA.toInt()
    private var muted = 0xFF918B84.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readDynamicColors()
        store.reload()
        buildUi()
        if (store.entries.isNotEmpty()) select(0) else pushLook()
        ensurePermissions()
    }

    // ------------------------------------------------------------ material you
    private fun readDynamicColors() {
        if (Build.VERSION.SDK_INT < 31) return
        accent = sysColor("system_accent1_100", accent)
        surface = sysColor("system_neutral1_900", surface)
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

    // ---------------------------------------------------------------- helpers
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

    private fun space(w: Int): View {
        val v = View(this)
        v.layoutParams = LinearLayout.LayoutParams(dp(w), 1)
        return v
    }

    private fun circleButton(label: String, size: Int): TextView {
        val v = TextView(this)
        v.text = label
        v.setTextColor(onSurface)
        v.textSize = 14f
        v.gravity = Gravity.CENTER
        v.background = oval(withAlpha(onSurface, 0.08f), dp(1), withAlpha(onSurface, 0.22f))
        v.layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        return v
    }

    // ----------------------------------------------------------------- layout
    private fun buildUi() {
        root = FrameLayout(this)
        root.setBackgroundColor(bg)

        glView = GlCameraView(this)
        glView.callbacks = object : GlCameraView.Callbacks {
            override fun onCameraTextureReady(st: SurfaceTexture) {
                camera.stop()
                camera.start(st, object : CameraController.Listener {
                    override fun onReady(size: android.util.Size, sensorOrientation: Int) {
                        glView.setSensorOrientation(sensorOrientation)
                        glView.setPreviewSize(size.width, size.height)
                        status.text = size.width.toString() + "x" + size.height
                    }

                    override fun onError(message: String) {
                        status.text = "camera: " + message
                    }
                })
            }

            override fun onCapture(bitmap: Bitmap) = save(bitmap)

            override fun onError(message: String) {
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(glView, FrameLayout.LayoutParams(-1, -1))

        val topScrim = View(this)
        topScrim.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x99000000.toInt(), 0x00000000)
        )
        root.addView(topScrim, FrameLayout.LayoutParams(-1, dp(200), Gravity.TOP))

        val top = LinearLayout(this)
        top.orientation = LinearLayout.VERTICAL
        top.setPadding(dp(24), dp(34), dp(24), 0)

        val brand = TextView(this)
        brand.text = "OPENFILM"
        brand.setTextColor(onSurface)
        brand.textSize = 13f
        brand.letterSpacing = 0.34f
        brand.setTypeface(brand.typeface, Typeface.BOLD)

        lookName = TextView(this)
        lookName.setTextColor(muted)
        lookName.textSize = 13f
        lookName.text = "neutral"

        status = TextView(this)
        status.setTextColor(muted)
        status.textSize = 10f
        status.alpha = 0.75f

        top.addView(brand)
        top.addView(lookName)
        top.addView(status)
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(
                dp(28).toFloat(), dp(28).toFloat(),
                dp(28).toFloat(), dp(28).toFloat(),
                0f, 0f, 0f, 0f
            )
            setColor(withAlpha(surface, 0.95f))
        }
        panel.setPadding(0, dp(16), 0, dp(22))

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(24), 0, dp(24), 0)

        val label = TextView(this)
        label.text = "INTENSITY"
        label.setTextColor(muted)
        label.textSize = 10f
        label.letterSpacing = 0.18f

        val value = TextView(this)
        value.setTextColor(accent)
        value.textSize = 12f
        value.text = "1.00x"

        row.addView(label)
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(value)
        panel.addView(row)

        val seek = SeekBar(this)
        seek.max = 200
        seek.setPadding(dp(20), 0, dp(20), 0)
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
        panel.addView(seek, LinearLayout.LayoutParams(-1, dp(38)))
        seek.progress = 100

        strip = LinearLayout(this)
        strip.orientation = LinearLayout.HORIZONTAL
        strip.setPadding(dp(16), dp(4), dp(16), dp(4))
        val scroll = HorizontalScrollView(this)
        scroll.isHorizontalScrollBarEnabled = false
        scroll.addView(strip, ViewGroup.LayoutParams(-2, -2))
        panel.addView(scroll, LinearLayout.LayoutParams(-1, dp(96)))
        buildStrip()

        val controls = LinearLayout(this)
        controls.orientation = LinearLayout.HORIZONTAL
        controls.gravity = Gravity.CENTER
        controls.setPadding(0, dp(8), 0, 0)

        val rotate = circleButton("R", 48)
        rotate.setOnClickListener { glView.cycleRotation() }

        val shutterRing = FrameLayout(this)
        shutterRing.background = oval(0x00000000, dp(3), withAlpha(accent, 0.85f))
        val shutter = View(this)
        shutter.background = oval(Color.WHITE)
        shutter.setOnClickListener {
            status.text = "developing"
            glView.requestStill()
        }
        shutterRing.addView(shutter, FrameLayout.LayoutParams(dp(66), dp(66), Gravity.CENTER))
        shutterRing.layoutParams = LinearLayout.LayoutParams(dp(80), dp(80))

        val listButton = circleButton("::", 48)
        listButton.setOnClickListener { openSheet() }

        controls.addView(rotate)
        controls.addView(space(26))
        controls.addView(shutterRing)
        controls.addView(space(26))
        controls.addView(listButton)
        panel.addView(controls)

        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
    }

    // ----------------------------------------------------------- filter strip
    private fun buildStrip() {
        strip.removeAllViews()
        if (store.entries.isEmpty()) {
            val card = TextView(this)
            card.text = "no looks yet - run  make extract"
            card.setTextColor(muted)
            card.textSize = 11f
            card.gravity = Gravity.CENTER
            card.background = roundRect(withAlpha(onSurface, 0.06f), dp(18))
            card.setOnClickListener { openSheet() }
            strip.addView(card, LinearLayout.LayoutParams(dp(240), dp(72)))
            return
        }

        store.entries.forEachIndexed { i, e ->
            val selected = i == currentIndex
            val cell = FrameLayout(this)
            cell.layoutParams = LinearLayout.LayoutParams(dp(78), dp(88))

            val ring = View(this)
            ring.background = oval(
                if (selected) withAlpha(accent, 0.18f) else 0x00000000,
                dp(2),
                if (selected) accent else withAlpha(onSurface, 0.10f)
            )
            cell.addView(ring, FrameLayout.LayoutParams(
                dp(68), dp(68), Gravity.TOP or Gravity.CENTER_HORIZONTAL))

            val cover = store.cover(e)
            val iv = ImageView(this)
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            iv.clipToOutline = true
            iv.background = oval(if (cover == null) withAlpha(onSurface, 0.12f) else Color.TRANSPARENT)
            if (cover != null) iv.setImageBitmap(cover)
            val ivLp = FrameLayout.LayoutParams(dp(58), dp(58), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            ivLp.topMargin = dp(5)
            cell.addView(iv, ivLp)

            val name = TextView(this)
            name.text = e.look.name.take(9)
            name.setTextColor(if (selected) onSurface else muted)
            name.textSize = 9f
            name.gravity = Gravity.CENTER
            name.maxLines = 1
            cell.addView(name, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

            cell.setOnClickListener { select(i) }
            strip.addView(cell)
        }
    }

    // ------------------------------------------------------------ filter list
    private fun openSheet() {
        val overlay = FrameLayout(this)
        overlay.setBackgroundColor(withAlpha(surface, 0.99f))

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(22), dp(32), dp(22), dp(32))

        val title = TextView(this)
        title.text = "Looks"
        title.setTextColor(onSurface)
        title.textSize = 24f
        title.setTypeface(title.typeface, Typeface.BOLD)

        val sub = TextView(this)
        sub.setTextColor(muted)
        sub.textSize = 12f
        sub.text = if (store.entries.isEmpty()) {
            "no packs installed"
        } else {
            store.entries.size.toString() + " film looks - tap to apply"
        }

        col.addView(title)
        col.addView(sub)

        if (store.entries.isEmpty()) {
            val hint = TextView(this)
            hint.text = "run  make extract PKG=../proccd/ProCCD.apkm\nthen  make bundle && make build"
            hint.setTextColor(muted)
            hint.textSize = 12f
            hint.setPadding(0, dp(26), 0, 0)
            col.addView(hint)
        }

        store.entries.forEachIndexed { i, e ->
            val rowView = LinearLayout(this)
            rowView.orientation = LinearLayout.HORIZONTAL
            rowView.gravity = Gravity.CENTER_VERTICAL
            rowView.setPadding(dp(10), dp(10), dp(10), dp(10))
            rowView.background = roundRect(
                if (i == currentIndex) withAlpha(accent, 0.14f) else 0x00000000, dp(18))
            val lp = LinearLayout.LayoutParams(-1, -2)
            lp.topMargin = dp(6)

            val cover = store.cover(e)
            val iv = ImageView(this)
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            iv.clipToOutline = true
            iv.background = roundRect(withAlpha(onSurface, 0.12f), dp(14))
            if (cover != null) iv.setImageBitmap(cover)
            rowView.addView(iv, LinearLayout.LayoutParams(dp(52), dp(52)))

            val texts = LinearLayout(this)
            texts.orientation = LinearLayout.VERTICAL
            texts.setPadding(dp(14), 0, 0, 0)

            val n = TextView(this)
            n.text = e.look.name
            n.setTextColor(if (i == currentIndex) accent else onSurface)
            n.textSize = 16f

            val meta = TextView(this)
            meta.text = if (e.look.usesLut) "cube LUT" else "parameter grade"
            meta.setTextColor(muted)
            meta.textSize = 11f

            texts.addView(n)
            texts.addView(meta)
            rowView.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

            rowView.setOnClickListener {
                select(i)
                root.removeView(overlay)
            }
            col.addView(rowView, lp)
        }

        val sv = ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(col, ViewGroup.LayoutParams(-1, -2))
        overlay.addView(sv, FrameLayout.LayoutParams(-1, -1))

        val close = TextView(this)
        close.text = "close"
        close.setTextColor(muted)
        close.textSize = 12f
        close.gravity = Gravity.CENTER
        close.background = oval(withAlpha(onSurface, 0.08f))
        close.setOnClickListener { root.removeView(overlay) }
        val closeLp = FrameLayout.LayoutParams(dp(74), dp(74), Gravity.BOTTOM or Gravity.END)
        closeLp.rightMargin = dp(20)
        closeLp.bottomMargin = dp(28)
        overlay.addView(close, closeLp)

        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    // -------------------------------------------------------------------- state
    private fun select(index: Int) {
        if (index !in store.entries.indices) return
        currentIndex = index
        val e = store.entries[index]
        lookName.text = if (e.look.usesLut) e.look.name + "  /  cube" else e.look.name
        pushLook()
        buildStrip()
    }

    private fun pushLook() {
        val e = store.entries.getOrNull(currentIndex)
        if (e == null) {
            glView.submitLook(Look.NEUTRAL, null, 1f)
        } else {
            glView.submitLook(e.look, store.lutBytes(e), master)
        }
    }

    // ----------------------------------------------------------------- capture
    private fun save(bitmap: Bitmap) {
        try {
            val name = "OpenFilm_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues()
                values.put(MediaStore.Images.Media.DISPLAY_NAME, name)
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/OpenFilm")
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                contentResolver.openOutputStream(uri!!)!!.use {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)
                }
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES), "OpenFilm")
                dir.mkdirs()
                FileOutputStream(File(dir, name)).use {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)
                }
            }
            status.text = "saved to Pictures/OpenFilm"
            Toast.makeText(this, "saved " + name, Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            status.text = "save failed: " + t.message
        } finally {
            bitmap.recycle()
        }
    }

    // --------------------------------------------------------------- lifecycle
    private fun ensurePermissions() {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT <= 28 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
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
    }

    override fun onPause() {
        camera.stop()
        glView.onPause()
        super.onPause()
    }
}
OF_MAIN

echo "wrote MainActivity.kt"
