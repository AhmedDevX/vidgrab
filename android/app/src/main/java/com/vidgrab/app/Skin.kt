package com.vidgrab.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The player's colour and shape layer.
 *
 * Every colour a player surface uses comes from [Pal], which is derived from the song's own cover:
 * dark mode pulls the cover colour down to a deep shade of itself, light mode lifts it to a pale wash,
 * and the accent is the cover colour at a fixed lightness. Nothing here reads the theme directly, so a
 * shape cannot be right in the theme colour and wrong in a cover colour.
 */
object Skin {

    const val PREFS = "vidgrab_settings"
    const val SHAPE_KEY = "player_shape"

    /** Shape 0 is the player and bar the app already had; 1 to 7 are the shapes in [PlayerFace] and [MiniBar]. */
    const val SHAPE_COUNT = 7

    fun shape(ctx: Context): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(SHAPE_KEY, 0).coerceIn(0, SHAPE_COUNT)

    fun setShape(ctx: Context, n: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(SHAPE_KEY, n.coerceIn(0, SHAPE_COUNT)).apply()
    }

    fun dark(ctx: Context): Boolean {
        val t = Ui.themeName(ctx)
        return t != "light"
    }

    /** Four values a shape is allowed to use, plus the pair it puts glyphs on. */
    data class Pal(
        val top: Int, val bottom: Int, val ink: Int, val sub: Int,
        val accent: Int, val accentDeep: Int, val onAccent: Int, val dark: Boolean,
        val card: Int, val cardStroke: Int, val track: Int, val glow: Int
    )

    /** No cover art yet: the theme's own colours, so the first frame is never a flash of nothing. */
    fun themeFallback(ctx: Context): Pal {
        val d = dark(ctx)
        return if (d) Pal(0xFF14110F.toInt(), 0xFF271F1A.toInt(), 0xFFF1E3CC.toInt(), 0x9EFFFFFF.toInt(),
            Ui.gold(ctx), Ui.goldDeep(ctx), 0xFF2A1F14.toInt(), true,
            0x12FFFFFF, 0x21FFFFFF, 0x33FFFFFF, 0x44C9A97A)
        else Pal(0xFFFAF6EF.toInt(), 0xFFEDE3D3.toInt(), 0xFF2B221B.toInt(), 0x9E2B221B.toInt(),
            Ui.gold(ctx), Ui.goldDeep(ctx), 0xFFFFF9F0.toInt(), false,
            0xD1FFFFFF.toInt(), 0x2E8A6D4F, 0x388A6D4F, 0x40C9A97A)
    }

    /** The cover's dominant colour, pulled down or lifted into a full surface palette. */
    fun fromCover(cover: Int, dark: Boolean): Pal {
        val hsv = FloatArray(3)
        Color.colorToHSV(cover, hsv)
        val h = hsv[0]
        val s = max(hsv[1], 0.35f)
        return if (dark) {
            val top = Color.HSVToColor(floatArrayOf(h, min(max(s, 0.50f), 0.80f), 0.21f))
            val bottom = Color.HSVToColor(floatArrayOf(h, min(max(s, 0.35f), 0.65f), 0.07f))
            val accent = Color.HSVToColor(floatArrayOf(h, min(max(s, 0.55f), 0.85f), 0.72f))
            Pal(top, bottom,
                Color.HSVToColor(floatArrayOf(h, 0.20f, 0.96f)),
                ColorUtils.setAlphaComponent(Color.HSVToColor(floatArrayOf(h, 0.16f, 0.97f)), 0xA0),
                accent,
                Color.HSVToColor(floatArrayOf(h, min(max(s, 0.50f), 0.80f), 0.57f)),
                Color.HSVToColor(floatArrayOf(h, 0.25f, 0.13f)),
                true,
                ColorUtils.setAlphaComponent(Color.WHITE, 0x12),
                ColorUtils.setAlphaComponent(Color.WHITE, 0x21),
                ColorUtils.setAlphaComponent(Color.WHITE, 0x33),
                ColorUtils.setAlphaComponent(cover, 0x42))
        } else {
            val accent = Color.HSVToColor(floatArrayOf(h, min(max(s, 0.45f), 0.80f), 0.31f))
            Pal(Color.HSVToColor(floatArrayOf(h, min(max(s * 0.50f, 0.20f), 0.45f), 0.955f)),
                Color.HSVToColor(floatArrayOf(h, min(max(s * 0.70f, 0.30f), 0.58f), 0.865f)),
                Color.HSVToColor(floatArrayOf(h, min(max(s * 0.55f, 0.22f), 0.40f), 0.145f)),
                ColorUtils.setAlphaComponent(Color.HSVToColor(floatArrayOf(h, min(max(s * 0.55f, 0.22f), 0.40f), 0.15f)), 0xD9),
                accent,
                Color.HSVToColor(floatArrayOf(h, min(max(s, 0.50f), 0.85f), 0.22f)),
                0xFFFFF9F0.toInt(),
                false,
                ColorUtils.setAlphaComponent(Color.WHITE, 0xD1),
                ColorUtils.setAlphaComponent(accent, 0x2E),
                ColorUtils.setAlphaComponent(accent, 0x38),
                ColorUtils.setAlphaComponent(cover, 0x66))
        }
    }

    /** The average of a small downscale: no palette library, and it survives a mostly-black cover. */
    fun dominant(bmp: Bitmap?): Int? {
        if (bmp == null || bmp.width < 2 || bmp.height < 2) return null
        val w = 16; val h = 16
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        var r = 0L; var g = 0L; var b = 0L; var n = 0L
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        for (c in px) {
            val rr = Color.red(c); val gg = Color.green(c); val bb = Color.blue(c)
            // Weight by saturation so a bright corner does not win over the actual colour.
            val mx = max(rr, max(gg, bb)); val mn = min(rr, min(gg, bb))
            val wgt = 1L + (mx - mn)
            r += rr * wgt; g += gg * wgt; b += bb * wgt; n += wgt
        }
        if (n == 0L) return null
        if (small != bmp) small.recycle()
        return Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    /** The screen behind the player: the song's colour at the top fading into itself, darker. */
    fun background(p: Pal): Drawable {
        val base = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(p.top, p.bottom))
        val glow = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = 560f
            colors = intArrayOf(p.glow, p.glow and 0x00FFFFFF)
            shape = GradientDrawable.RECTANGLE
        }
        glow.setGradientCenter(0.5f, 0.06f)
        return LayerDrawable(arrayOf(base, glow))
    }

    // ------------------------------------------------------------------ waveform
    /** Buckets of RMS for one file, cached next to the app's own data. */
    fun waveFile(ctx: Context, uri: String): File {
        val dir = File(ctx.filesDir, "waves").apply { mkdirs() }
        return File(dir, Integer.toHexString(uri.hashCode()) + ".wv")
    }

    fun cachedWave(ctx: Context, uri: String): FloatArray? {
        val f = waveFile(ctx, uri)
        if (!f.exists() || f.length() < 8) return null
        return try {
            val bytes = f.readBytes()
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val n = bb.int
            if (n <= 0 || n > 4096) return null
            FloatArray(n) { bb.float }
        } catch (_: Exception) { null }
    }

    private fun saveWave(ctx: Context, uri: String, v: FloatArray) {
        try {
            val bb = ByteBuffer.allocate(4 + v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(v.size); v.forEach { bb.putFloat(it) }
            waveFile(ctx, uri).writeBytes(bb.array())
        } catch (_: Exception) { }
    }

    /** Decode the audio and reduce it to [buckets] RMS values. Off the main thread, cached on first run. */
    fun waveAsync(ctx: Context, uri: String, buckets: Int, done: (FloatArray) -> Unit) {
        cachedWave(ctx, uri)?.let { done(it); return }
        val app = ctx.applicationContext
        Thread {
            val v = try { extract(app, uri, buckets) } catch (_: Throwable) { null }
            if (v != null && v.isNotEmpty()) {
                saveWave(app, uri, v)
                Handler(Looper.getMainLooper()).post { done(v) }
            }
        }.start()
    }

    private fun extract(ctx: Context, uriStr: String, buckets: Int): FloatArray? {
        val uri = Uri.parse(uriStr)
        val ex = MediaExtractor()
        try {
            if (uriStr.startsWith("content:") || uriStr.startsWith("file:")) ex.setDataSource(ctx, uri, null)
            else ex.setDataSource(uriStr)
        } catch (e: Exception) { ex.release(); return null }

        var track = -1
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; fmt = f; break }
        }
        if (track < 0 || fmt == null) { ex.release(); return null }
        ex.selectTrack(track)

        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(fmt, null, null, 0)
        codec.start()

        val rms = DoubleArray(buckets)
        val cnt = LongArray(buckets)
        val durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        val info = MediaCodec.BufferInfo()
        var sawInputEnd = false
        var sawOutputEnd = false
        var guard = 0

        while (!sawOutputEnd && guard < 40000) {
            guard++
            if (!sawInputEnd) {
                val inIdx = codec.dequeueInputBuffer(2000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sawInputEnd = true
                    } else {
                        val t = ex.sampleTime
                        codec.queueInputBuffer(inIdx, 0, n, t, 0)
                        ex.advance()
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(info, 2000)
            if (outIdx >= 0) {
                if (info.size > 0) {
                    val out = codec.getOutputBuffer(outIdx)!!
                    out.position(info.offset); out.limit(info.offset + info.size)
                    val shorts = ByteBuffer.allocateDirect(info.size).order(ByteOrder.nativeOrder())
                    shorts.put(out).rewind()
                    val sb = shorts.asShortBuffer()
                    val frames = sb.remaining()
                    val frac = if (durationUs > 0) info.presentationTimeUs.toDouble() / durationUs else 0.0
                    val b = (frac * buckets).toInt().coerceIn(0, buckets - 1)
                    var acc = 0.0
                    while (sb.hasRemaining()) { val s = sb.get() / 32768.0; acc += s * s }
                    rms[b] = rms[b] + acc / max(1, frames)
                    cnt[b] = cnt[b] + 1
                }
                codec.releaseOutputBuffer(outIdx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOutputEnd = true
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                // nothing to do, the samples are already normalised
            }
        }
        try { codec.stop() } catch (_: Exception) { }
        codec.release(); ex.release()

        val out = FloatArray(buckets)
        var peak = 0.0
        for (i in 0 until buckets) {
            val v = if (cnt[i] > 0) Math.sqrt(rms[i] / cnt[i].toDouble()) else 0.0
            out[i] = v.toFloat()
            if (v > peak) peak = v
        }
        if (peak <= 0.0001) return null
        // Normalise to the file's own peak so quiet songs still read as a shape.
        for (i in 0 until buckets) out[i] = (out[i] / peak).toFloat().coerceIn(0.06f, 1f)
        return out
    }
}

/** The waveform: bars, the played part in the accent, a needle on the playhead, drag to seek. */
class WaveView(ctx: Context) : View(ctx) {
    var values: FloatArray = FloatArray(48) { 0.2f }
    var played: Float = 0f
    var accent: Int = 0xFFD9BC90.toInt()
    var muted: Int = 0x33FFFFFF
    var needle: Int = 0xFFFFFFFF.toInt()
    var showNeedle: Boolean = true
    var onSeek: ((Float) -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gap = 2f * resources.displayMetrics.density
    private val r = 1.4f * resources.displayMetrics.density

    fun setData(v: FloatArray, playedFraction: Float) { values = v; played = playedFraction; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val n = values.size
        if (n == 0) return
        val w = width.toFloat(); val h = height.toFloat()
        val bw = (w - gap * (n - 1)) / n
        if (bw <= 0f) return
        val playX = w * played.coerceIn(0f, 1f)
        for (i in 0 until n) {
            val x = i * (bw + gap)
            val bh = (h * values[i].coerceIn(0.05f, 1f)).coerceAtLeast(r * 2)
            val cy = h / 2f
            p.color = if (x + bw / 2f <= playX) accent else muted
            canvas.drawRoundRect(RectF(x, cy - bh / 2f, x + bw, cy + bh / 2f), r, r, p)
        }
        if (showNeedle) {
            p.color = needle
            canvas.drawRoundRect(RectF(playX - 1f * resources.displayMetrics.density, 0f,
                playX + 1f * resources.displayMetrics.density, h), 2f, 2f, p)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                onSeek?.invoke((e.x / width.toFloat()).coerceIn(0f, 1f)); return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false); return true
            }
        }
        return super.onTouchEvent(e)
    }
}

/** The click wheel: drag around the rim to scrub, tap the middle for play/pause. */
class DialView(ctx: Context) : View(ctx) {
    var fraction: Float = 0f
    var accent: Int = 0xFFD9BC90.toInt()
    var ring: Int = 0x33FFFFFF
    var face: Int = 0xFF241C17.toInt()
    var edge: Int = 0x21FFFFFF
    var onSeek: ((Float) -> Unit)? = null
    var onCenter: (() -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val d = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val rad = min(width, height) / 2f - 2f * d
        f.color = face; canvas.drawCircle(cx, cy, rad, f)
        p.color = edge; p.strokeWidth = 1f * d; canvas.drawCircle(cx, cy, rad, p)
        p.color = ring; p.strokeWidth = 2f * d
        canvas.drawCircle(cx, cy, rad - 12f * d, p)
        // progress arc from the top, clockwise
        p.color = accent; p.strokeWidth = 2.4f * d
        val sweep = 360f * fraction.coerceIn(0f, 1f)
        canvas.drawArc(RectF(cx - rad + 12f * d, cy - rad + 12f * d, cx + rad - 12f * d, cy + rad - 12f * d),
            -90f, sweep, false, p)
        f.color = accent
        canvas.drawCircle(cx, cy, rad * 0.20f, f)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val cx = width / 2f; val cy = height / 2f
        val dx = e.x - cx; val dy = e.y - cy
        val dist = hypot(dx, dy)
        val rad = min(width, height) / 2f
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            if (dist < rad * 0.34f) { onCenter?.invoke(); return true }
        }
        if (dist < rad * 0.42f) return true
        var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat() + 90f
        if (deg < 0) deg += 360f
        fraction = (deg / 360f).coerceIn(0f, 1f)
        invalidate()
        onSeek?.invoke(fraction)
        return true
    }
}
