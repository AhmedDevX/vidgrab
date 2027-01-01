package com.vidgrab.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.FileOutputStream

/**
 * The selection panel, drawn to a PNG in every theme, so it can be looked at rather than only asserted about.
 *
 * This is not a device screenshot and does not claim to be one: Robolectric's native graphics draws the real view tree
 * with Android's own layout and text shaping on the JVM. What it shows is what the app draws for the colours and the
 * theme it was given; what it cannot show is a phone's own rendering quirks.
 *
 * It is deliberately NOT in the workflow's fixed test list: on a runner it is slow and the first attempt produced no
 * image before the job was killed. It runs where it is asked to, and the PNGs are the point.
 */
@RunWith(org.robolectric.RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PanelRenderTest {

    private val widthPx = 1080
    private val heightPx = 2340

    private fun renderPanel(theme: String, lang: String) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        app.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
            .putString("theme", theme).putInt("accent_color", 0xFFE0B15A.toInt()).commit()
        org.robolectric.RuntimeEnvironment.setQualifiers(
            (if (lang == "ar") "ar" else "en") + "-w360dp-h780dp-xxhdpi")
        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
            androidx.core.os.LocaleListCompat.forLanguageTags(lang))

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        activity.findViewById<View>(R.id.nav_library).performClick()

        val lib = MainActivity::class.java.getDeclaredField("library")
            .apply { isAccessible = true }.get(activity) as LibraryPage
        lib.setItems(listOf(
            LibItem(android.net.Uri.parse("content://x/1"), "Lofi beats to study to.mp4", 312_000_000, "video/mp4", 1_795_000_000),
            LibItem(android.net.Uri.parse("content://x/2"), "Podcast episode 12.mp3", 48_500_000, "audio/mpeg", 1_795_000_100),
            LibItem(android.net.Uri.parse("content://x/3"), "Family trip.jpg", 3_200_000, "image/jpeg", 1_795_000_200),
        ))
        seedThumb(lib, "content://x/1", 312_000_000)
        ShadowLooper.idleMainLooper()

        // Selection mode set directly: this is about what the panel looks like, not about the long press that opens it.
        LibraryPage::class.java.getDeclaredField("selecting").apply { isAccessible = true }.setBoolean(lib, true)
        LibraryPage::class.java.getDeclaredField("selected").apply { isAccessible = true }
            .get(lib)?.let { sel -> (sel as? MutableSet<String>)?.add("content://x/1") }
        LibraryPage::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(lib)
        ShadowLooper.idleMainLooper()

        val root: View = activity.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, widthPx, heightPx)
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        val dir = File("build/outputs/visual")
        dir.mkdirs()
        val out = File(dir, "panel_${theme}_$lang.png")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("PANEL_RENDER ${out.absolutePath} ${out.length()} bytes")

        try { controller.pause().stop().destroy() } catch (_: Exception) {}
        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
            androidx.core.os.LocaleListCompat.getEmptyLocaleList())
        org.robolectric.RuntimeEnvironment.setQualifiers("")
    }

    /** Puts a picture in the row cache the row reads first, so the image shows a row that HAS a thumbnail.
     *  Without it the platform thumbnailer answers nothing on the JVM and every row renders as the empty square
     *  he photographed, which would make the render blind to exactly the thing it is meant to check. */
    private fun seedThumb(lib: LibraryPage, uri: String, size: Long) {
        val field = LibraryPage::class.java.getDeclaredField("thumbCache").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val cache = field.get(lib) as android.util.LruCache<String, android.graphics.Bitmap>
        val bmp = Bitmap.createBitmap(360, 202, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(android.graphics.Color.rgb(38, 84, 128))
        val p = android.graphics.Paint().apply { color = android.graphics.Color.rgb(230, 190, 120) }
        c.drawCircle(180f, 101f, 58f, p)
        cache.put(uri + "|" + size, bmp)
    }

    /** The download button in the state he could not see: tapped, showing a real percent inside itself. */
    @Test
    fun h_downloadButtonProgress() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        app.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit()
            .putString("theme", "dark").putInt("accent_color", 0xFFE0B15A.toInt()).commit()
        org.robolectric.RuntimeEnvironment.setQualifiers("en-w360dp-h780dp-xxhdpi")
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val button = activity.findViewById<View>(R.id.downloadButton)
        button.visibility = View.VISIBLE
        val field = MainActivity::class.java.getDeclaredField("downloadProgress").apply { isAccessible = true }
        val progress = field.get(activity) as com.vidgrab.app.motion.ButtonToProgress
        progress.begin()
        progress.setPercent(42f)
        ShadowLooper.idleMainLooper()
        val root: View = activity.window.decorView
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, widthPx, heightPx)
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        val dir = File("build/outputs/visual")
        dir.mkdirs()
        val out = File(dir, "download_button_progress.png")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("PANEL_RENDER ${out.absolutePath} ${out.length()} bytes")
        try { controller.pause().stop().destroy() } catch (_: Exception) {}
        org.robolectric.RuntimeEnvironment.setQualifiers("")
    }

    @Test fun a_panelDark() = renderPanel("dark", "en")
    @Test fun b_panelLight() = renderPanel("light", "en")
    // Three themes and the Arabic layout, not all six: the job was still rendering after twenty minutes on a runner
    // and produced nothing, and an image that never arrives cannot be looked at. The six-theme coverage is in the
    // gate, which asserts on the laid-out view tree without drawing a bitmap (PageBuildTest).
    @Test fun e_panelSky() = renderPanel("sky", "en")
    @Test fun g_panelArabicLight() = renderPanel("light", "ar")
}
