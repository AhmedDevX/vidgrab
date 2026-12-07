package com.vidgrab.app

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.location.Geocoder
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** Where the prayer times are worked out for: the phone's own location (asks the location permission) or a city from the list. */
class PrayerConfigActivity : AppCompatActivity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    private class City(val ar: String, val en: String, val lat: Double, val lon: Double)
    private val cities = listOf(
        City("القاهرة", "Cairo", 30.0444, 31.2357), City("الجيزة", "Giza", 30.0131, 31.2089),
        City("الإسكندرية", "Alexandria", 31.2001, 29.9187), City("بورسعيد", "Port Said", 31.2653, 32.3019),
        City("السويس", "Suez", 29.9668, 32.5498), City("الإسماعيلية", "Ismailia", 30.5965, 32.2715),
        City("دمياط", "Damietta", 31.4165, 31.8133), City("المنصورة", "Mansoura", 31.0409, 31.3785),
        City("الزقازيق", "Zagazig", 30.5877, 31.5020), City("بنها", "Banha", 30.4659, 31.1848),
        City("طنطا", "Tanta", 30.7865, 31.0004), City("شبين الكوم", "Shebin El-Kom", 30.5594, 31.0119),
        City("كفر الشيخ", "Kafr El-Sheikh", 31.1107, 30.9388), City("دمنهور", "Damanhur", 31.0341, 30.4682),
        City("الفيوم", "Fayoum", 29.3084, 30.8428), City("بني سويف", "Beni Suef", 29.0661, 31.0994),
        City("المنيا", "Minya", 28.1099, 30.7503), City("أسيوط", "Asyut", 27.1783, 31.1859),
        City("سوهاج", "Sohag", 26.5591, 31.6948), City("قنا", "Qena", 26.1551, 32.7160),
        City("الأقصر", "Luxor", 25.6872, 32.6396), City("أسوان", "Aswan", 24.0889, 32.8998),
        City("الغردقة", "Hurghada", 27.2579, 33.8116), City("شرم الشيخ", "Sharm El-Sheikh", 27.9158, 34.3300),
        City("مرسى مطروح", "Marsa Matrouh", 31.3543, 27.2373), City("العريش", "Arish", 31.1316, 33.7984),
        City("مكة المكرمة", "Mecca", 21.4225, 39.8262), City("المدينة المنورة", "Medina", 24.4686, 39.6142),
    )

    private val ar get() = resources.configuration.locales[0].language == "ar"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Adding the widget is only finished when this screen returns OK, so say OK from the start.
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        val dp = resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        fun pill(text: String, gold: Boolean, onClick: () -> Unit) = TextView(this).apply {
            this.text = text; textSize = 17f; gravity = Gravity.CENTER
            setTextColor(if (gold) android.graphics.Color.BLACK else Ui.primaryText(this@PrayerConfigActivity))
            paint.isFakeBoldText = gold
            background = GradientDrawable().apply {
                cornerRadius = px(22).toFloat()
                if (gold) setColor(Ui.gold(this@PrayerConfigActivity)) else { setColor(Ui.surfaceHigh(this@PrayerConfigActivity)); setStroke(px(1), 0x66D9BC90) }
            }
            setPadding(px(16), px(14), px(16), px(14))
            setOnClickListener { onClick() }
        }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), px(12), px(16), px(24)) }
        body.addView(TextView(this).apply {
            text = getString(R.string.pc_title); textSize = 20f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(this@PrayerConfigActivity)); setPadding(px(4), px(8), px(4), px(4))
        })
        body.addView(TextView(this).apply {
            text = getString(R.string.pc_method); textSize = 13f
            setTextColor(Ui.secondaryText(this@PrayerConfigActivity)); setPadding(px(4), 0, px(4), px(12))
        })
        body.addView(pill(getString(R.string.pc_use_location), true) { useMyLocation() },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) })
        body.addView(TextView(this).apply {
            text = getString(R.string.pc_pick_city); textSize = 14f
            setTextColor(Ui.secondaryText(this@PrayerConfigActivity)); setPadding(px(4), px(4), px(4), px(8))
        })
        cities.forEach { c ->
            body.addView(pill(if (ar) c.ar else c.en, false) { save(if (ar) c.ar else c.en, c.lat, c.lon, false) },
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8) })
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = Ui.background(this@PrayerConfigActivity); fitsSystemWindows = true
            addView(ScrollView(this@PrayerConfigActivity).apply { isVerticalScrollBarEnabled = false; addView(body) },
                LinearLayout.LayoutParams(-1, -1))
        })
        // Location is the default: ask for the permission and use the phone's position at once; the city list stays as the fallback.
        useMyLocation()
    }

    private fun save(name: String, lat: Double, lon: Double, auto: Boolean = false) {
        PrayerWidget.savePlace(this, name, lat, lon, auto)
        Toast.makeText(this, getString(R.string.pc_saved, name), Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun useMyLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), 7); return
        }
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val loc = try {
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (e: SecurityException) { null }
        if (loc == null) {
            // No saved position: ask the phone for a fresh one (Android 11+), else tell the user to pick a city.
            if (Build.VERSION.SDK_INT >= 30) try {
                val prov = if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) LocationManager.NETWORK_PROVIDER else LocationManager.GPS_PROVIDER
                lm.getCurrentLocation(prov, null, mainExecutor) { l ->
                    if (l != null) save("%.2f, %.2f".format(l.latitude, l.longitude), l.latitude, l.longitude, true)
                    else Toast.makeText(this, getString(R.string.pc_no_location), Toast.LENGTH_LONG).show()
                }
                return
            } catch (_: Throwable) {}
            Toast.makeText(this, getString(R.string.pc_no_location), Toast.LENGTH_LONG).show(); return
        }
        Thread {
            // Naming the place needs the internet (the phone's geocoder); without it the coordinates are shown.
            val name = try {
                if (Geocoder.isPresent()) {
                    @Suppress("DEPRECATION")
                    val a = Geocoder(this, resources.configuration.locales[0]).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
                    a?.locality ?: a?.subAdminArea ?: a?.adminArea
                } else null
            } catch (e: Throwable) { null } ?: "%.2f, %.2f".format(loc.latitude, loc.longitude)
            runOnUiThread { save(name, loc.latitude, loc.longitude, true) }
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) useMyLocation()
            else Toast.makeText(this, getString(R.string.pc_denied), Toast.LENGTH_LONG).show()
        }
    }
}
