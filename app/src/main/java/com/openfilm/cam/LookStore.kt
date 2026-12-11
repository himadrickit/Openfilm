package com.openfilm.cam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File

/**
 * Look pack sources, in priority order:
 *   1. <externalFilesDir>/looks/   - make push-looks, editable on device
 *   2. app private files/looks/    - same, via run-as / adb
 *   3. bundled assets/looks/       - what "make build" baked in
 */
class LookStore(private val ctx: Context) {

    data class Entry(val look: Look, val root: Root)

    enum class Root { EXTERNAL, PRIVATE, ASSET }

    var entries: List<Entry> = emptyList()
        private set

    fun reload() {
        val found = LinkedHashMap<String, Entry>()
        readAssets(found)
        readDir(File(ctx.filesDir, "looks"), Root.PRIVATE, found)
        ctx.getExternalFilesDir(null)?.let { readDir(File(it, "looks"), Root.EXTERNAL, found) }
        entries = found.values.sortedBy { it.look.name }
    }

    private fun indexOf(root: String): List<String> {
        return try {
            val txt = open(root + "index.json")?.bufferedReader()?.use { it.readText() }
            if (txt == null) emptyList() else {
                val arr = JSONObject(txt).optJSONArray("looks") ?: return emptyList()
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id") }
            }
        } catch (t: Throwable) {
            emptyList()
        }
    }

    private fun open(rel: String): java.io.InputStream? = try {
        ctx.assets.open("looks/" + rel)
    } catch (t: Throwable) {
        null
    }

    private fun readAssets(into: MutableMap<String, Entry>) {
        for (id in indexOf("")) {
            val txt = (open("looks/" + id + ".json") ?: open(id + ".json"))?.bufferedReader()?.use { it.readText() } ?: continue
            runCatching {
                into[id] = Entry(Look.fromJson(JSONObject(txt)), Root.ASSET)
            }
        }
    }

    private fun readDir(dir: File, root: Root, into: MutableMap<String, Entry>) {
        val index = File(dir, "index.json")
        if (!index.isFile) return
        runCatching {
            val arr = JSONObject(index.readText()).optJSONArray("looks") ?: return
            for (i in 0 until arr.length()) {
                val id = arr.optJSONObject(i)?.optString("id") ?: continue
                val f = File(dir, "looks/" + id + ".json")
                if (!f.isFile) continue
                into[id] = Entry(Look.fromJson(JSONObject(f.readText())), root)
            }
        }
    }

    /** Resolve a look-relative asset (cover / lut) against the root it came from. */
    fun assetStream(e: Entry, rel: String?): java.io.InputStream? {
        if (rel == null) return null
        return when (e.root) {
            Root.ASSET -> open(rel)
            Root.PRIVATE -> File(ctx.filesDir, "looks/" + rel).takeIf { it.isFile }?.inputStream()
            Root.EXTERNAL -> ctx.getExternalFilesDir(null)?.let {
                File(it, "looks/" + rel).takeIf { f -> f.isFile }?.inputStream()
            }
        }
    }

    private val coverCache = HashMap<String, Bitmap?>()

    /** Small, cached thumbnail: chips are 58dp, so never decode the full art. */
    fun cover(e: Entry): Bitmap? {
        val key = e.look.cover ?: return null
        if (coverCache.containsKey(key)) return coverCache[key]
        val bmp = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            assetStream(e, key)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 160) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            assetStream(e, key)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (t: Throwable) {
            null
        }
        coverCache[key] = bmp
        return bmp
    }

    fun lutBytes(e: Entry): ByteArray? = try {
        assetStream(e, e.look.lutPath)?.use { it.readBytes() }
    } catch (t: Throwable) {
        null
    }
}
