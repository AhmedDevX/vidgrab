package com.vidgrab.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** "What's new" popup: shown once after an update, listing what each new version added. Add an Entry for every release. */
object WhatsNew {
    private class Entry(val version: String, val items: List<Int>)

    /** Newest first. Version names are the app's versionName (the tag without the "v"). */
    private val entries = listOf(
        Entry("1.6.61", listOf(R.string.wn_1661_1, R.string.wn_1661_2)),
        // The speed work shipped as 1.6.60: 1.6.59 never produced an APK (its build failed), so its notes belong to
        // the version that actually reached the phone. Without this row the popup found no entry for the running
        // version at all and showed nothing.
        Entry("1.6.60", listOf(R.string.wn_1659_1, R.string.wn_1659_2, R.string.wn_1659_3)),
        Entry("1.6.50-test", listOf(R.string.wn_1650_1)),
        Entry("1.6.49-test", listOf(R.string.wn_1649_1)),
        Entry("1.6.48-test", listOf(R.string.wn_1648_1)),
        Entry("1.6.47-test", listOf(R.string.wn_1647_1)),
        Entry("1.6.46-test", listOf(R.string.wn_1646_1)),
        Entry("1.6.45-test", listOf(R.string.wn_1645_1)),
        Entry("1.6.44-test", listOf(R.string.wn_1644_1)),
        Entry("1.6.43-test", listOf(R.string.wn_1643_1)),
        Entry("1.6.42-test", listOf(R.string.wn_1642_1)),
        Entry("1.6.41-test", listOf(R.string.wn_1641_1)),
        Entry("1.6.40-test", listOf(R.string.wn_1640_1)),
        Entry("1.6.39-test", listOf(R.string.wn_1639_1)),
        Entry("1.6.38-test", listOf(R.string.wn_1638_1)),
        Entry("1.6.37-test", listOf(R.string.wn_1637_1)),
        Entry("1.6.36-test", listOf(R.string.wn_1636_1, R.string.wn_1636_2)),
        Entry("1.6.35-test", listOf(R.string.wn_1635_1)),
        Entry("1.6.34-test", listOf(R.string.wn_1634_1)),
        Entry("1.6.33-test", listOf(R.string.wn_1633_1, R.string.wn_1633_2)),
        Entry("1.6.32-test", listOf(R.string.wn_1632_1, R.string.wn_1632_2, R.string.wn_1632_3)),
        Entry("1.6.31-test", listOf(R.string.wn_1631_1, R.string.wn_1630_1)),
        Entry("1.6.30-test", listOf(R.string.wn_1630_1, R.string.wn_1630_2)),
        Entry("1.6.29-test", listOf(R.string.wn_1629_1, R.string.wn_1629_2)),
        Entry("1.6.28-test", listOf(R.string.wn_1628_1)),
        Entry("1.6.27-test", listOf(R.string.wn_1627_1, R.string.wn_1626_1)),
        Entry("1.6.26-test", listOf(R.string.wn_1626_1, R.string.wn_1626_2)),
        Entry("1.6.25-test", listOf(R.string.wn_1625_1, R.string.wn_1625_2, R.string.wn_1624_1)),
        Entry("1.6.24-test", listOf(R.string.wn_1624_1, R.string.wn_1624_2, R.string.wn_1623_1, R.string.wn_1623_2)),
        Entry("1.6.23-test", listOf(R.string.wn_1623_1, R.string.wn_1623_2, R.string.wn_1622_1, R.string.wn_1622_2, R.string.wn_1621_1)),
        Entry("1.6.22-test", listOf(R.string.wn_1622_1, R.string.wn_1622_2, R.string.wn_1621_1, R.string.wn_1621_2, R.string.wn_1621_3, R.string.wn_1618_1)),
        Entry("1.6.21-test", listOf(R.string.wn_1621_1, R.string.wn_1621_2, R.string.wn_1621_3, R.string.wn_1618_1, R.string.wn_1618_2, R.string.wn_1618_3, R.string.wn_1618_4, R.string.wn_1618_5)),
        Entry("1.6.20-test", listOf(R.string.wn_1618_1, R.string.wn_1618_2, R.string.wn_1618_3, R.string.wn_1618_4, R.string.wn_1618_5)),
        Entry("1.6.19-test", listOf(R.string.wn_1618_1, R.string.wn_1618_2, R.string.wn_1618_3, R.string.wn_1618_4, R.string.wn_1618_5)),
        Entry("1.6.18-test", listOf(R.string.wn_1618_1, R.string.wn_1618_2, R.string.wn_1618_3, R.string.wn_1618_4, R.string.wn_1618_5)),
        Entry("1.6.18", listOf(R.string.wn_1618_1, R.string.wn_1618_2, R.string.wn_1618_3, R.string.wn_1618_4, R.string.wn_1618_5)),
        Entry("1.6.13", listOf(R.string.wn_1613_1, R.string.wn_1613_2, R.string.wn_1613_3, R.string.wn_1613_4, R.string.wn_1613_5)),
        Entry("1.6.9", listOf(R.string.wn_169_1, R.string.wn_169_2)),
        Entry("1.6.8", listOf(R.string.wn_168_1, R.string.wn_168_2)),
        Entry("1.5.81", listOf(R.string.wn_1581_1, R.string.wn_1581_2)),
        Entry("1.5.80", listOf(R.string.wn_1580_1)),
        Entry("1.5.79", listOf(R.string.wn_1579_1)),
        Entry("1.5.78", listOf(R.string.wn_1578_1)),
        Entry("1.5.77", listOf(R.string.wn_1577_1)),
        Entry("1.5.76", listOf(R.string.wn_1575_1, R.string.wn_1576_1, R.string.wn_1576_2)),
        Entry("1.5.74", listOf(R.string.wn_1574_1, R.string.wn_1574_2, R.string.wn_1574_3, R.string.wn_1574_4)),
        Entry("1.5.72", listOf(R.string.wn_1572_1, R.string.wn_1572_2, R.string.wn_1572_3, R.string.wn_1572_4, R.string.wn_1572_5)),
        Entry("1.5.70", listOf(R.string.wn_1570_1, R.string.wn_1570_2)),
        Entry("1.5.67", listOf(R.string.wn_1567_1)),
        Entry("1.5.66", listOf(R.string.wn_1566_1)),
        Entry("1.5.65", listOf(R.string.wn_1565_1)),
        Entry("1.5.64", listOf(R.string.wn_1564_1, R.string.wn_1564_2)),
        Entry("1.5.63", listOf(R.string.wn_1563_1)),
        Entry("1.5.62", listOf(R.string.wn_1562_1)),
        Entry("1.5.61", listOf(R.string.wn_1561_1, R.string.wn_1561_2)),
        Entry("1.5.60", listOf(R.string.wn_1560_1, R.string.wn_1560_2, R.string.wn_1560_3, R.string.wn_1560_4, R.string.wn_1560_5, R.string.wn_1560_6)),
        Entry("1.5.59", listOf(R.string.wn_1559_1)),
        Entry("1.5.58", listOf(R.string.wn_1558_1, R.string.wn_1558_2)),
        Entry("1.5.57", listOf(R.string.wn_1557_1, R.string.wn_1557_2)),
        Entry("1.5.56", listOf(R.string.wn_1556_1, R.string.wn_1556_2, R.string.wn_1556_3, R.string.wn_1556_4, R.string.wn_1556_5, R.string.wn_1556_6)),
        Entry("1.5.55", listOf(R.string.wn_1555_1, R.string.wn_1555_2)),
        Entry("1.5.54", listOf(R.string.wn_1554_1, R.string.wn_1554_2)),
        Entry("1.5.53", listOf(R.string.wn_1553_1, R.string.wn_1553_2, R.string.wn_1553_3, R.string.wn_1553_4, R.string.wn_1553_5)),
        Entry("1.5.52", listOf(R.string.wn_1552_1, R.string.wn_1552_2, R.string.wn_1552_3, R.string.wn_1552_4)),
        Entry("1.5.51", listOf(R.string.wn_1551_1, R.string.wn_1551_2, R.string.wn_1551_3, R.string.wn_1551_4, R.string.wn_1551_5)),
        Entry("1.5.50", listOf(R.string.wn_1550_1, R.string.wn_1550_2, R.string.wn_1550_3, R.string.wn_1550_4, R.string.wn_1550_5, R.string.wn_1550_6, R.string.wn_1550_7)),
        Entry("1.5.32", listOf(R.string.wn_1532_1)),
        Entry("1.5.33", listOf(R.string.wn_1533_1, R.string.wn_1533_2, R.string.wn_1533_3, R.string.wn_1533_4)),
        Entry("1.5.34", listOf(R.string.wn_1534_1)),
        Entry("1.5.35", listOf(R.string.wn_1535_1)),
        Entry("1.5.49", listOf(R.string.wn_1549_1, R.string.wn_1549_2, R.string.wn_1549_3, R.string.wn_1549_4, R.string.wn_1549_5)),
        Entry("1.5.48", listOf(R.string.wn_1548_1, R.string.wn_1548_2, R.string.wn_1548_3, R.string.wn_1548_4, R.string.wn_1548_5, R.string.wn_1548_6)),
        Entry("1.5.47", listOf(R.string.wn_1547_1, R.string.wn_1547_2)),
        Entry("1.5.46", listOf(R.string.wn_1546_1, R.string.wn_1546_2, R.string.wn_1545_1, R.string.wn_1545_2, R.string.wn_1545_3, R.string.wn_1545_4, R.string.wn_1545_5, R.string.wn_1545_6)),
        Entry("1.5.45", listOf(R.string.wn_1545_1, R.string.wn_1545_2, R.string.wn_1545_3, R.string.wn_1545_4, R.string.wn_1545_5, R.string.wn_1545_6)),
        Entry("1.5.44", listOf(R.string.wn_1544_1, R.string.wn_1544_2, R.string.wn_1544_3, R.string.wn_1544_4, R.string.wn_1544_5, R.string.wn_1544_6, R.string.wn_1544_7, R.string.wn_1544_8)),
        Entry("1.5.42", listOf(R.string.wn_1542_1, R.string.wn_1542_2, R.string.wn_1542_3)),
        Entry("1.5.41", listOf(R.string.wn_1541_1, R.string.wn_1541_2, R.string.wn_1541_3, R.string.wn_1541_4, R.string.wn_1541_5, R.string.wn_1541_6)),
        Entry("1.5.40", listOf(R.string.wn_1540_1, R.string.wn_1540_2, R.string.wn_1540_3)),
        Entry("1.5.39", listOf(R.string.wn_1539_1, R.string.wn_1539_2, R.string.wn_1539_3, R.string.wn_1539_4, R.string.wn_1539_5, R.string.wn_1539_6, R.string.wn_1539_7, R.string.wn_1539_8)),
        Entry("1.5.36", listOf(R.string.wn_1536_1, R.string.wn_1536_2, R.string.wn_1536_3, R.string.wn_1536_4, R.string.wn_1536_5, R.string.wn_1536_6, R.string.wn_1536_7, R.string.wn_1536_8, R.string.wn_1536_9, R.string.wn_1536_10, R.string.wn_1536_11)),
        Entry("1.5.31", listOf(R.string.wn_1531_1)),
        Entry("1.5.30", listOf(R.string.wn_1530_1, R.string.wn_1530_2, R.string.wn_1530_3)),
        Entry("1.5.29", listOf(R.string.wn_1529_1, R.string.wn_1529_2, R.string.wn_1529_3)),
        Entry("1.5.27", listOf(R.string.wn_1527_1)),
        Entry("1.5.26", listOf(R.string.wn_1526_1, R.string.wn_1526_2, R.string.wn_1526_3, R.string.wn_1526_4, R.string.wn_1526_5)),
        Entry("1.5.24", listOf(R.string.wn_1524_1, R.string.wn_1524_2, R.string.wn_1524_3, R.string.wn_1524_4, R.string.wn_1524_5, R.string.wn_1524_6, R.string.wn_1524_7, R.string.wn_1524_8)),
        Entry("1.5.23", listOf(R.string.wn_1523_1, R.string.wn_1523_2, R.string.wn_1523_3, R.string.wn_1523_4, R.string.wn_1523_5, R.string.wn_1523_6, R.string.wn_1523_7, R.string.wn_1523_8)),
        Entry("1.5.22", listOf(R.string.wn_1522_1, R.string.wn_1522_2)),
        Entry("1.5.21", listOf(R.string.wn_1521_1, R.string.wn_1521_2, R.string.wn_1521_3, R.string.wn_1521_4)),
        Entry("1.5.20", listOf(R.string.wn_1520_1, R.string.wn_1520_2, R.string.wn_1520_3, R.string.wn_1520_4)),
        Entry("1.5.19", listOf(R.string.wn_1519_1, R.string.wn_1519_2, R.string.wn_1519_3)),
        Entry("1.5.18", listOf(R.string.wn_1518_1, R.string.wn_1518_2, R.string.wn_1518_3, R.string.wn_1518_4, R.string.wn_1518_5, R.string.wn_1518_6, R.string.wn_1518_7)),
        Entry("1.5.17", listOf(R.string.wn_1517_1, R.string.wn_1517_2, R.string.wn_1517_3)),
        Entry("1.5.16", listOf(R.string.wn_1516_1, R.string.wn_1514_1, R.string.wn_1514_2, R.string.wn_1514_3, R.string.wn_1514_4, R.string.wn_1515_1)),
        Entry("1.5.13", listOf(R.string.wn_1513_1, R.string.wn_1513_2, R.string.wn_1513_3)),
        Entry("1.5.12", listOf(R.string.wn_1512_1, R.string.wn_1512_2, R.string.wn_1512_3, R.string.wn_1512_4)),
        Entry("1.5.9", listOf(R.string.wn_159_1, R.string.wn_159_2, R.string.wn_159_3, R.string.wn_159_4, R.string.wn_159_5)),
        Entry("1.5.7", listOf(R.string.wn_157_1, R.string.wn_157_2, R.string.wn_157_3, R.string.wn_157_4, R.string.wn_157_5)),
        Entry("1.5.5", listOf(R.string.wn_155_1, R.string.wn_155_2, R.string.wn_155_3, R.string.wn_155_4)),
        Entry("1.5.4", listOf(R.string.wn_154_1, R.string.wn_154_2, R.string.wn_154_3, R.string.wn_154_4, R.string.wn_154_5, R.string.wn_154_6, R.string.wn_154_7, R.string.wn_154_8, R.string.wn_154_9)),
        Entry("1.5.3", listOf(R.string.wn_153_1)),
        Entry("1.5.2", listOf(
            R.string.wn_152_1, R.string.wn_152_2, R.string.wn_152_3, R.string.wn_152_4, R.string.wn_152_5,
            R.string.wn_152_6, R.string.wn_152_7, R.string.wn_152_8, R.string.wn_152_9, R.string.wn_152_10,
            R.string.wn_152_11, R.string.wn_152_12)),
    )

    private const val KEY = "whatsnew_seen"
    private fun prefs(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)

    /** The version the user is running now (the app's versionName). Note: versionCode is not used because a dotted tag such as v1.5.2 builds with the same code. */
    private fun current(c: Context): String = try {
        c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: ""
    } catch (_: Exception) { "" }

    /** Entries newer than the last one the user saw, up to the running version. Empty when there is nothing to show. */
    private fun pending(c: Context): List<Entry> {
        val order = entries.map { it.version }
        val ci = order.indexOf(current(c))
        if (ci < 0) return emptyList()
        val last = prefs(c).getString(KEY, null)
        val li = if (last == null) order.size else order.indexOf(last).let { if (it < 0) order.size else it }
        return if (ci < li) entries.subList(ci, li) else emptyList()
    }

    /** A fresh install sees the welcome message instead: remember this version so nothing old is listed later. */
    fun markSeen(c: Context) { prefs(c).edit().putString(KEY, current(c)).apply() }

    /** Shows the popup once for a new version. Waits while the app lock screen is showing. */
    fun showWhenReady(act: AppCompatActivity) {
        if (pending(act).isEmpty()) { markSeen(act); return }
        val h = Handler(Looper.getMainLooper())
        var tries = 0
        val r = object : Runnable {
            override fun run() {
                if (act.isFinishing || act.isDestroyed) return
                if (AppLock.locked() && tries++ < 240) { h.postDelayed(this, 500); return }
                show(act)
            }
        }
        h.postDelayed(r, 800)
    }

    /** Help center > What's new: the notes of every version, newest first, on demand. */
    fun showAll(act: AppCompatActivity) = render(act, entries.take(8))

    private fun show(act: AppCompatActivity) {
        val list = pending(act)
        if (list.isEmpty()) return
        markSeen(act)   // once per version, even if the popup is dismissed by tapping outside
        render(act, list)
    }

    private fun render(act: AppCompatActivity, list: List<Entry>) {
        val dp = act.resources.displayMetrics.density
        val parts = GlassDialog.build(act, act.getString(R.string.wn_title, current(act)), null,
            act.getString(R.string.wn_close), null, null, null, badge = R.drawable.ic_bolt, positiveIcon = R.drawable.ic_check)
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        for (e in list) {
            if (list.size > 1) col.addView(TextView(act).apply {
                text = act.getString(R.string.wn_version, e.version); textSize = 15f; paint.isFakeBoldText = true
                setTextColor(Ui.goldLight(act)); setPadding(0, (10 * dp).toInt(), 0, (2 * dp).toInt())
            })
            for (id in e.items) col.addView(TextView(act).apply {
                text = "\u2022  " + act.getString(id); textSize = 14.5f; setTextColor(Ui.bodyText(act))
                setPadding(0, (5 * dp).toInt(), 0, (5 * dp).toInt())
            })
        }
        val sv = object : ScrollView(act) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec((resources.displayMetrics.heightPixels * 0.5f).toInt(), View.MeasureSpec.AT_MOST))
            }
        }
        sv.addView(col)
        parts.body.addView(sv, LinearLayout.LayoutParams(-1, -2))
        parts.dialog.show()
    }
}
