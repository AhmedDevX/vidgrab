package com.vidgrab.app

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.app.WallpaperManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.GestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import java.util.concurrent.Executors

/** The Pictures section of the Player tab: every picture on the phone as a grid, a viewer with zoom and swipe, set as wallpaper,
 *  and a small editor (rotate, flip, crop to a ratio, brightness, contrast, saturation, filters) that saves an edited copy. */
object Pictures {
    class Pic(val uri: Uri, val name: String)

    fun permission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    fun granted(c: Context) = ContextCompat.checkSelfPermission(c, permission()) == PackageManager.PERMISSION_GRANTED

    fun query(c: Context): List<Pic> {
        val out = ArrayList<Pic>()
        val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
        c.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, null, null,
            MediaStore.Images.Media.DATE_ADDED + " DESC")?.use { cur ->
            val iId = cur.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val iName = cur.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            while (cur.moveToNext() && out.size < 3000) {
                val id = cur.getLong(iId)
                out += Pic(android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id), cur.getString(iName) ?: "")
            }
        }
        return out
    }

    private val pool = Executors.newFixedThreadPool(3)
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 12).toInt().coerceAtLeast(4 * 1024 * 1024)) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Decodes [uri] so that its longer side is about [maxDim] pixels, turned upright by its EXIF orientation. */
    fun decode(c: Context, uri: Uri, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / sample > maxDim * 2) sample *= 2
            val o = BitmapFactory.Options().apply { inSampleSize = sample }
            var bmp = c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } ?: return null
            val scale = maxDim.toFloat() / maxOf(bmp.width, bmp.height)
            if (scale < 1f) bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
            val deg = try {
                c.contentResolver.openInputStream(uri)?.use {
                    when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                        android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            } catch (_: Throwable) { 0f }
            if (deg != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
            bmp
        } catch (_: Throwable) { null }
    }

    private fun loadThumb(c: Context, uri: Uri, size: Int, into: ImageView) {
        val key = uri.toString()
        into.tag = key
        cache.get(key)?.let { into.setImageBitmap(it); return }
        into.setImageDrawable(null)
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        pool.execute {
            val b = try {
                if (Build.VERSION.SDK_INT >= 29) c.contentResolver.loadThumbnail(uri, android.util.Size(size, size), null)
                else decode(c, uri, size)
            } catch (_: Throwable) { null }
            if (b != null) { cache.put(key, b); h.post { if (into.tag == key) into.setImageBitmap(b) } }
        }
    }

    // ------------------------------------------------------------- small glass helpers
    fun pill(ctx: Context, text: String, gold: Boolean, onClick: () -> Unit) = TextView(ctx).apply {
        val dp = ctx.resources.displayMetrics.density
        this.text = text; textSize = 15f; gravity = Gravity.CENTER; maxLines = 1
        setTextColor(if (gold) Color.BLACK else Ui.primaryText(ctx)); paint.isFakeBoldText = gold
        background = GradientDrawable().apply {
            cornerRadius = 22 * dp
            if (gold) setColor(Ui.gold(ctx)) else { setColor(Ui.surfaceHigh(ctx)); setStroke(dp.toInt().coerceAtLeast(1), 0x66D9BC90) }
        }
        setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
        setOnClickListener { onClick() }
    }

    private fun glassDialog(ctx: Context, title: String, options: List<Pair<String, () -> Unit>>) {
        val dp = ctx.resources.displayMetrics.density
        val dlg = Dialog(ctx)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding((22 * dp).toInt(), (22 * dp).toInt(), (22 * dp).toInt(), (18 * dp).toInt())
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Ui.sheetTop(ctx), Ui.sheetBottom(ctx))).apply {
                cornerRadius = 28 * dp; setStroke(dp.toInt().coerceAtLeast(1), Ui.strokeStrong(ctx))
            }
        }
        card.addView(TextView(ctx).apply { text = title; textSize = 18f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx)) })
        options.forEach { (t, go) ->
            card.addView(pill(ctx, t, false) { dlg.dismiss(); go() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * dp).toInt() })
        }
        dlg.setContentView(card)
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dlg.show()
    }

    // ------------------------------------------------------------- the grid
    /** The section's page: permission button, or the grid of pictures. [askPermission] opens the system prompt. */
    fun panel(ctx: Context, dp: Float, askPermission: () -> Unit): View {
        fun px(n: Int) = (n * dp).toInt()
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(10), px(6), px(10), px(24)) }
        if (!granted(ctx)) {
            col.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.pics_need_access); textSize = 15f; gravity = Gravity.CENTER
                setTextColor(Ui.secondaryText(ctx)); setPadding(px(16), px(40), px(16), px(16))
            })
            col.addView(pill(ctx, ctx.getString(R.string.pics_allow), true) { askPermission() }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(30), 0, px(30), 0) })
            return col
        }
        val status = TextView(ctx).apply { text = ctx.getString(R.string.pics_loading); textSize = 14f; gravity = Gravity.CENTER; setTextColor(Ui.secondaryText(ctx)); setPadding(px(16), px(40), px(16), px(16)) }
        col.addView(status)
        val ui = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val pics = try { query(ctx) } catch (_: Throwable) { emptyList() }
            ui.post {
                col.removeAllViews()
                if (pics.isEmpty()) {
                    col.addView(TextView(ctx).apply { text = ctx.getString(R.string.pics_empty); textSize = 15f; gravity = Gravity.CENTER
                        setTextColor(Ui.secondaryText(ctx)); setPadding(px(16), px(40), px(16), px(16)) })
                    return@post
                }
                col.addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.pics_count, pics.size); textSize = 14f; setTextColor(Ui.secondaryText(ctx)); setPadding(px(8), px(2), px(8), px(8))
                })
                val cols = 3
                val side = ((ctx.resources.displayMetrics.widthPixels - px(20) - px(4) * (cols - 1)) / cols)
                var shown = 0
                val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                col.addView(grid)
                lateinit var more: View
                fun addChunk() {
                    val end = minOf(pics.size, shown + 90)
                    while (shown < end) {
                        val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                        for (k in 0 until cols) {
                            val idx = shown + k
                            if (idx >= pics.size) break
                            val iv = ImageView(ctx).apply {
                                scaleType = ImageView.ScaleType.CENTER_CROP
                                background = GradientDrawable().apply { cornerRadius = px(10).toFloat(); setColor(Ui.surface(ctx)) }
                                clipToOutline = true
                                setOnClickListener { viewer(ctx, pics, idx) }
                            }
                            loadThumb(ctx, pics[idx].uri, side, iv)
                            r.addView(iv, LinearLayout.LayoutParams(side, side).apply { setMargins(0, 0, if (k < cols - 1) px(4) else 0, px(4)) })
                        }
                        grid.addView(r)
                        shown += cols
                    }
                    if (shown > pics.size) shown = pics.size
                    more.visibility = if (shown < pics.size) View.VISIBLE else View.GONE
                }
                more = pill(ctx, ctx.getString(R.string.pics_more), false) { addChunk() }
                col.addView(more, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(30), px(10), px(30), 0) })
                addChunk()
            }
        }.start()
        return col
    }

    // ------------------------------------------------------------- viewer
    private class ZoomImageView(ctx: Context) : ImageView(ctx) {
        var onZoom: ((Boolean) -> Unit)? = null
        private val m = Matrix()
        private var base = 1f
        private var zoom = 1f
        private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { zoomBy(d.scaleFactor, d.focusX, d.focusY); return true }
        })
        private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (zoom > 1.05f) zoomBy(1f / zoom, e.x, e.y) else zoomBy(2.5f, e.x, e.y)
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (zoom <= 1.01f) return false
                m.postTranslate(-dx, -dy); clamp(); imageMatrix = m; return true
            }
        })
        init { scaleType = ScaleType.MATRIX }
        override fun setImageBitmap(bm: Bitmap?) { super.setImageBitmap(bm); fit() }
        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); fit() }
        private fun fit() {
            val d = drawable ?: return
            if (width == 0 || height == 0) return
            base = minOf(width.toFloat() / d.intrinsicWidth, height.toFloat() / d.intrinsicHeight)
            zoom = 1f
            m.reset(); m.postScale(base, base)
            m.postTranslate((width - d.intrinsicWidth * base) / 2f, (height - d.intrinsicHeight * base) / 2f)
            imageMatrix = m; onZoom?.invoke(false)
        }
        private fun zoomBy(f: Float, fx: Float, fy: Float) {
            val nz = (zoom * f).coerceIn(1f, 6f)
            val real = nz / zoom
            if (real == 1f) return
            m.postScale(real, real, fx, fy); zoom = nz
            clamp(); imageMatrix = m; onZoom?.invoke(zoom > 1.01f)
            if (zoom <= 1.01f) fit()
        }
        private fun clamp() {
            val d = drawable ?: return
            val v = FloatArray(9); m.getValues(v)
            val w = d.intrinsicWidth * v[Matrix.MSCALE_X]; val h = d.intrinsicHeight * v[Matrix.MSCALE_Y]
            var tx = v[Matrix.MTRANS_X]; var ty = v[Matrix.MTRANS_Y]
            tx = if (w <= width) (width - w) / 2f else tx.coerceIn(width - w, 0f)
            ty = if (h <= height) (height - h) / 2f else ty.coerceIn(height - h, 0f)
            v[Matrix.MTRANS_X] = tx; v[Matrix.MTRANS_Y] = ty; m.setValues(v)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            scaler.onTouchEvent(e); taps.onTouchEvent(e)
            if (zoom > 1.01f) parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
    }

    fun viewer(ctx: Context, pics: List<Pic>, start: Int) {
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val pager = ViewPager2(ctx)
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = pics.size
            override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
                val z = ZoomImageView(ctx).apply { layoutParams = ViewGroup.LayoutParams(-1, -1); onZoom = { zoomed -> pager.isUserInputEnabled = !zoomed } }
                return object : RecyclerView.ViewHolder(z) {}
            }
            override fun onBindViewHolder(vh: RecyclerView.ViewHolder, i: Int) {
                val z = vh.itemView as ZoomImageView
                val key = pics[i].uri.toString()
                z.tag = key; z.setImageDrawable(null)
                pool.execute {
                    val b = decode(ctx, pics[i].uri, 2200)
                    h.post { if (z.tag == key && b != null) z.setImageBitmap(b) }
                }
            }
        }
        pager.setCurrentItem(start, false)
        val title = TextView(ctx).apply { textSize = 15f; setTextColor(Color.WHITE); maxLines = 1; setPadding(px(10), 0, px(10), 0) }
        fun cur() = pics[pager.currentItem.coerceIn(0, pics.size - 1)]
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) { title.text = pics[position].name }
        })
        title.text = pics[start].name
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0x99000000.toInt())
            setPadding(px(6), px(8), px(10), px(8))
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_back); setColorFilter(Color.WHITE); setPadding(px(10), px(10), px(10), px(10))
                setOnClickListener { dlg.dismiss() }
            }, LinearLayout.LayoutParams(px(46), px(46)))
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(0x99000000.toInt()); setPadding(px(12), px(10), px(12), px(14))
            addView(pill(ctx, ctx.getString(R.string.pics_wallpaper), true) { chooseWallpaper(ctx, cur().uri) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = px(8) })
            addView(pill(ctx, ctx.getString(R.string.pics_edit), false) { editor(ctx, cur()) }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val frame = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            addView(pager, FrameLayout.LayoutParams(-1, -1))
            addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        dlg.setContentView(frame)
        dlg.window?.setLayout(-1, -1)
        dlg.show()
    }

    // ------------------------------------------------------------- wallpaper
    private fun chooseWallpaper(ctx: Context, uri: Uri) {
        glassDialog(ctx, ctx.getString(R.string.pics_wallpaper), listOf(
            ctx.getString(R.string.pics_wall_home) to { setWallpaper(ctx, uri, WallpaperManager.FLAG_SYSTEM) },
            ctx.getString(R.string.pics_wall_lock) to { setWallpaper(ctx, uri, WallpaperManager.FLAG_LOCK) },
            ctx.getString(R.string.pics_wall_both) to { setWallpaper(ctx, uri, WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK) },
        ))
    }

    private fun setWallpaper(ctx: Context, uri: Uri, flags: Int) {
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        Toast.makeText(ctx, ctx.getString(R.string.pics_wall_working), Toast.LENGTH_SHORT).show()
        Thread {
            val ok = try {
                val dm = ctx.resources.displayMetrics
                val b = decode(ctx, uri, maxOf(dm.widthPixels, dm.heightPixels) * 2) ?: throw IllegalStateException("decode")
                WallpaperManager.getInstance(ctx).setBitmap(b, null, true, flags)
                true
            } catch (_: Throwable) { false }
            h.post { Toast.makeText(ctx, ctx.getString(if (ok) R.string.pics_wall_ok else R.string.pics_wall_fail), Toast.LENGTH_LONG).show() }
        }.start()
    }

    // ------------------------------------------------------------- editor
    private class Edit {
        var rot = 0           // quarter turns clockwise
        var flip = false
        var ratio = 0f        // 0 = keep, else width / height
        var bright = 0        // -100..100
        var contrast = 0      // -50..100
        var sat = 100         // 0..200
        var filter = 0        // 0 none, 1 b&w, 2 sepia, 3 warm, 4 cool

        fun matrix(): ColorMatrix {
            val cm = ColorMatrix()
            cm.setSaturation(sat / 100f)
            val c = 1f + contrast / 100f
            val t = bright * 1.28f + 128f * (1f - c)
            cm.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f)))
            when (filter) {
                1 -> cm.postConcat(ColorMatrix().apply { setSaturation(0f) })
                2 -> cm.postConcat(ColorMatrix(floatArrayOf(0.393f, 0.769f, 0.189f, 0f, 0f, 0.349f, 0.686f, 0.168f, 0f, 0f, 0.272f, 0.534f, 0.131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
                3 -> cm.postConcat(ColorMatrix(floatArrayOf(1.1f, 0f, 0f, 0f, 8f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0.88f, 0f, -8f, 0f, 0f, 0f, 1f, 0f)))
                4 -> cm.postConcat(ColorMatrix(floatArrayOf(0.9f, 0f, 0f, 0f, -8f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1.12f, 0f, 8f, 0f, 0f, 0f, 1f, 0f)))
            }
            return cm
        }

        /** Rotation, flip and crop applied to [src]; colours are applied separately. */
        fun geometry(src: Bitmap): Bitmap {
            var b = src
            if (rot % 4 != 0 || flip) {
                val m = Matrix()
                if (flip) m.postScale(-1f, 1f)
                m.postRotate(rot * 90f)
                b = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
            }
            if (ratio > 0f) {
                val cur = b.width.toFloat() / b.height
                var w = b.width; var h = b.height
                if (cur > ratio) w = (b.height * ratio).toInt().coerceAtLeast(1) else h = (b.width / ratio).toInt().coerceAtLeast(1)
                b = Bitmap.createBitmap(b, (b.width - w) / 2, (b.height - h) / 2, w, h)
            }
            return b
        }

        fun render(src: Bitmap): Bitmap {
            val g = geometry(src)
            val out = Bitmap.createBitmap(g.width, g.height, Bitmap.Config.ARGB_8888)
            Canvas(out).drawBitmap(g, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(matrix()) })
            return out
        }
    }

    fun editor(ctx: Context, pic: Pic) {
        val dp = ctx.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        val dlg = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val e = Edit()
        var base: Bitmap? = null
        val preview = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.BLACK) }
        fun refreshPreview() {
            val b = base ?: return
            val g = e.geometry(b)
            preview.setImageBitmap(g)
            preview.colorFilter = ColorMatrixColorFilter(e.matrix())
        }
        pool.execute {
            val b = decode(ctx, pic.uri, 1600)
            h.post { base = b; if (b == null) { Toast.makeText(ctx, ctx.getString(R.string.pics_edit_fail), Toast.LENGTH_LONG).show(); dlg.dismiss() } else refreshPreview() }
        }

        fun section(t: String) = TextView(ctx).apply {
            text = t; textSize = 14f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx)); setPadding(px(4), px(12), px(4), px(6))
        }
        fun chipRow(items: List<Pair<String, () -> Unit>>) = android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                items.forEach { (t, go) -> addView(pill(ctx, t, false) { go() }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = px(8) }) }
            })
        }
        fun slider(label: String, min: Int, max: Int, value: Int, set: (Int) -> Unit): View {
            val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            box.addView(section(label))
            box.addView(SeekBar(ctx).apply {
                this.max = max - min; progress = value - min
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { if (fromUser) { set(p + min); preview.colorFilter = ColorMatrixColorFilter(e.matrix()) } }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            })
            return box
        }
        val tools = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12), px(2), px(12), px(20)) }
        tools.addView(section(ctx.getString(R.string.pics_rotate)))
        tools.addView(chipRow(listOf(
            ctx.getString(R.string.pics_rot_l) to { e.rot = (e.rot + 3) % 4; refreshPreview() },
            ctx.getString(R.string.pics_rot_r) to { e.rot = (e.rot + 1) % 4; refreshPreview() },
            ctx.getString(R.string.pics_flip) to { e.flip = !e.flip; refreshPreview() })))
        tools.addView(section(ctx.getString(R.string.pics_crop)))
        tools.addView(chipRow(listOf(
            ctx.getString(R.string.pics_ratio_orig) to { e.ratio = 0f; refreshPreview() },
            "1:1" to { e.ratio = 1f; refreshPreview() }, "4:3" to { e.ratio = 4f / 3f; refreshPreview() },
            "3:4" to { e.ratio = 3f / 4f; refreshPreview() }, "16:9" to { e.ratio = 16f / 9f; refreshPreview() },
            "9:16" to { e.ratio = 9f / 16f; refreshPreview() })))
        tools.addView(section(ctx.getString(R.string.pics_filters)))
        tools.addView(chipRow(listOf(
            ctx.getString(R.string.pics_f_none) to { e.filter = 0; refreshPreview() },
            ctx.getString(R.string.pics_f_bw) to { e.filter = 1; refreshPreview() },
            ctx.getString(R.string.pics_f_sepia) to { e.filter = 2; refreshPreview() },
            ctx.getString(R.string.pics_f_warm) to { e.filter = 3; refreshPreview() },
            ctx.getString(R.string.pics_f_cool) to { e.filter = 4; refreshPreview() })))
        tools.addView(slider(ctx.getString(R.string.pics_bright), -100, 100, 0) { e.bright = it })
        tools.addView(slider(ctx.getString(R.string.pics_contrast), -50, 100, 0) { e.contrast = it })
        tools.addView(slider(ctx.getString(R.string.pics_sat), 0, 200, 100) { e.sat = it })

        var saving = false
        val save = pill(ctx, ctx.getString(R.string.pics_save), true) {
            if (saving) return@pill
            saving = true
            Toast.makeText(ctx, ctx.getString(R.string.pics_saving), Toast.LENGTH_SHORT).show()
            Thread {
                val uri = try {
                    val full = decode(ctx, pic.uri, 4096) ?: throw IllegalStateException("decode")
                    saveJpeg(ctx, e.render(full), "Sama Grab_" + System.currentTimeMillis() + ".jpg")
                } catch (_: Throwable) { null }
                h.post {
                    saving = false
                    Toast.makeText(ctx, ctx.getString(if (uri != null) R.string.pics_saved else R.string.pics_save_fail), Toast.LENGTH_LONG).show()
                    if (uri != null) dlg.dismiss()
                }
            }.start()
        }
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(6), px(8), px(12), px(8))
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_close); setColorFilter(Ui.primaryText(ctx)); setPadding(px(10), px(10), px(10), px(10))
                setOnClickListener { dlg.dismiss() }
            }, LinearLayout.LayoutParams(px(46), px(46)))
            addView(TextView(ctx).apply { text = ctx.getString(R.string.pics_edit); textSize = 18f; paint.isFakeBoldText = true; setTextColor(Ui.primaryText(ctx)); setPadding(px(8), 0, 0, 0) },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(save, LinearLayout.LayoutParams(-2, -2))
        }
        val page = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; background = Ui.background(ctx); fitsSystemWindows = true
            addView(top)
            addView(preview, LinearLayout.LayoutParams(-1, 0, 1.15f))
            addView(ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(tools) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        dlg.setContentView(page)
        dlg.window?.setLayout(-1, -1)
        dlg.show()
    }

    private fun saveJpeg(c: Context, bmp: Bitmap, name: String): Uri? {
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) { put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/SamaGrab"); put(MediaStore.Images.Media.IS_PENDING, 1) }
        }
        val uri = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        val ok = c.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) } ?: false
        if (!ok) { try { c.contentResolver.delete(uri, null, null) } catch (_: Throwable) {}; return null }
        if (Build.VERSION.SDK_INT >= 29) {
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            c.contentResolver.update(uri, done, null, null)
        }
        return uri
    }
}
