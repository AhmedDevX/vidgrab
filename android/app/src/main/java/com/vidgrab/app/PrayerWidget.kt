package com.vidgrab.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.widget.RemoteViews
import java.util.Calendar
import java.util.TimeZone

/** Prayer-times widget: place, clock, the NEXT prayer with a live countdown, and the five times of today.
 *  Times are worked out on the phone (PrayerTimes), so it works offline. */
class PrayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, mgr: AppWidgetManager, ids: IntArray) { refreshLocation(context); refreshAll(context) }

    override fun onAppWidgetOptionsChanged(context: Context, mgr: AppWidgetManager, id: Int, newOptions: android.os.Bundle) { refreshAll(context) }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACT_REFRESH) { refreshLocation(context); refreshAll(context) }
    }

    companion object {
        const val PREFS = "wagha_prayer"
        const val ACT_REFRESH = "com.vidgrab.twin.PRAYER_REFRESH"
        private val NAMES = intArrayOf(R.string.pr_fajr, R.string.pr_dhuhr, R.string.pr_asr, R.string.pr_maghrib, R.string.pr_isha)
        private val IDX = intArrayOf(0, 2, 3, 4, 5)   // Fajr, Dhuhr, Asr, Maghrib, Isha in PrayerTimes order

        class Place(val name: String, val lat: Double, val lon: Double, val isDefault: Boolean)

        fun place(ctx: Context): Place {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return if (p.contains("lat")) Place(p.getString("name", "") ?: "", Double.fromBits(p.getLong("lat", 0)), Double.fromBits(p.getLong("lon", 0)), false)
            else Place(ctx.getString(R.string.pr_default_place), 30.0444, 31.2357, true)
        }

        /** Follows the phone: when "use my location" is on and the permission is granted, takes the phone's last known position
         *  (no internet) and moves the place when it is more than 10 km from the saved one. Background refreshes may get no position from Android; opening the app refreshes it. */
        fun refreshLocation(ctx: Context) {
            val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!sp.getBoolean("auto", false)) return
            if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
            try {
                val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
                val loc = lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time } ?: return
                val have = sp.contains("lat")
                val res = FloatArray(1)
                if (have) android.location.Location.distanceBetween(Double.fromBits(sp.getLong("lat", 0)), Double.fromBits(sp.getLong("lon", 0)), loc.latitude, loc.longitude, res)
                if (have && res[0] < 10000f) return
                val coords = "%.2f, %.2f".format(loc.latitude, loc.longitude)
                savePlace(ctx, coords, loc.latitude, loc.longitude, true)
                Thread {
                    val name = try {
                        if (android.location.Geocoder.isPresent()) {
                            @Suppress("DEPRECATION")
                            val a = android.location.Geocoder(ctx).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
                            a?.locality ?: a?.subAdminArea ?: a?.adminArea
                        } else null
                    } catch (e: Throwable) { null }
                    if (name != null) savePlace(ctx, name, loc.latitude, loc.longitude, true)
                }.start()
            } catch (_: Throwable) {}
        }

        fun savePlace(ctx: Context, name: String, lat: Double, lon: Double, auto: Boolean = false) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("auto", auto)
                .putString("name", name).putLong("lat", lat.toBits()).putLong("lon", lon.toBits()).apply()
            refreshAll(ctx)
        }

        /** The five prayers of the local day of [cal] as epoch milliseconds. */
        private fun dayTimes(pl: Place, cal: Calendar): LongArray {
            val tz = cal.timeZone
            val hours = PrayerTimes.compute(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH),
                pl.lat, pl.lon, tz.getOffset(cal.timeInMillis) / 3600000.0)
            val mid = (cal.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            return LongArray(5) { mid + (hours[IDX[it]] * 3600000.0).toLong() }
        }

        /** Today's five times, the index of the next prayer and when it is, for the style screen's preview. */
        fun nextInfo(ctx: Context): Triple<LongArray, Int, Long> {
            val pl = place(ctx)
            val now = System.currentTimeMillis()
            val cal = Calendar.getInstance(TimeZone.getDefault()).apply { timeInMillis = now }
            val today = dayTimes(pl, cal)
            var next = today.indexOfFirst { it > now }
            var nextAt: Long
            if (next >= 0) nextAt = today[next] else {
                val tomorrow = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }
                next = 0; nextAt = dayTimes(pl, tomorrow)[0]
            }
            return Triple(today, next, nextAt)
        }

        fun prayerNameId(i: Int) = NAMES[i]

        fun refreshAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, PrayerWidget::class.java))
            if (ids.isEmpty()) return
            val pl = place(ctx)
            val now = System.currentTimeMillis()
            val cal = Calendar.getInstance(TimeZone.getDefault()).apply { timeInMillis = now }
            val today = dayTimes(pl, cal)
            var next = today.indexOfFirst { it > now }
            var nextAt: Long
            if (next >= 0) nextAt = today[next] else {
                val tomorrow = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }
                next = 0; nextAt = dayTimes(pl, tomorrow)[0]
            }
            val fmt = java.text.SimpleDateFormat("h:mm", java.util.Locale.getDefault())
            val look = WidgetStyle.look(ctx, WidgetStyle.KIND_PRAYER)
            val nameIds = intArrayOf(R.id.pw_n0, R.id.pw_n1, R.id.pw_n2, R.id.pw_n3, R.id.pw_n4)
            val timeIds = intArrayOf(R.id.pw_t0, R.id.pw_t1, R.id.pw_t2, R.id.pw_t3, R.id.pw_t4)
            val arNames = arrayOf("الفجر", "الظهر", "العصر", "المغرب", "العشاء")
            val cellIds = intArrayOf(R.id.pw_c0, R.id.pw_c1, R.id.pw_c2, R.id.pw_c3, R.id.pw_c4)
            // The prayer we are inside now: the last one whose time has passed. Before Fajr that is yesterday's Isha.
            var cur = today.indexOfLast { it <= now }
            if (cur < 0) cur = 4
            val from = if (today[cur] <= now) today[cur] else today[cur] - 24L * 60 * 60 * 1000
            val span = (nextAt - from).coerceAtLeast(1L)
            val pct = (((now - from).toDouble() / span) * 100.0).toInt().coerceIn(0, 100)
            ids.forEach { id ->
                val rv = RemoteViews(ctx.packageName, R.layout.widget_prayer)
                rv.setTextViewText(R.id.pw_place, "\u25B4 " + pl.name)
                rv.setTextViewText(R.id.pw_ar, arNames[cur])
                rv.setTextViewText(R.id.pw_next_time, fmt.format(java.util.Date(today[cur])))
                rv.setChronometerCountDown(R.id.pw_left, true)
                rv.setChronometer(R.id.pw_left, SystemClock.elapsedRealtime() + (nextAt - now), null, true)
                rv.setProgressBar(R.id.pw_bar, 100, pct, false)
                for (i in 0 until 5) {
                    rv.setTextViewText(nameIds[i], ctx.getString(NAMES[i]))
                    rv.setTextViewText(timeIds[i], fmt.format(java.util.Date(today[i])))
                    // The prayer we are in sits in a pill, the way the phone's own prayer widget shows it.
                    rv.setInt(cellIds[i], "setBackgroundResource", if (i == cur) R.drawable.widget_pill else R.drawable.widget_pill_off)
                }
                rv.setOnClickPendingIntent(R.id.pw_place, PendingIntent.getActivity(ctx, 11,
                    Intent(ctx, PrayerConfigActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                rv.setOnClickPendingIntent(R.id.pw_gear, PendingIntent.getActivity(ctx, 22,
                    Intent(ctx, WidgetStyleActivity::class.java).putExtra(WidgetStyleActivity.EXTRA_KIND, WidgetStyle.KIND_PRAYER)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                // Colours, opacity and size come from the widget's look; the launcher's size scales the text further.
                val f = WidgetStyle.sizeFactor(mgr, id, 250f, 140f)
                WidgetStyle.background(rv, R.id.pw_bg, look)
                WidgetStyle.text(rv, R.id.pw_place, 13f, f, look, look.text)
                WidgetStyle.text(rv, R.id.pw_clock, 13f, f, look, look.text)
                WidgetStyle.text(rv, R.id.pw_ar, 34f, f, look, look.text)
                WidgetStyle.text(rv, R.id.pw_next_time, 15f, f, look, look.accent)
                WidgetStyle.text(rv, R.id.pw_left, 32f, f, look, look.text)
                for (i in 0 until 5) {
                    WidgetStyle.text(rv, nameIds[i], 11f, f, look, look.accent)
                    WidgetStyle.text(rv, timeIds[i], 12f, f, look, look.text)
                }
                rv.setInt(R.id.pw_gear, "setColorFilter", look.accent)
                mgr.updateAppWidget(id, rv)
            }
            // Wake the widget again just after the next prayer starts so the name and the countdown move on.
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.set(AlarmManager.RTC, nextAt + 2000, PendingIntent.getBroadcast(ctx, 12,
                Intent(ctx, PrayerWidget::class.java).setAction(ACT_REFRESH),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
    }
}
