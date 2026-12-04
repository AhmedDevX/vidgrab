package com.vidgrab.app

import kotlin.math.*

/** Prayer times worked out on the phone from the date and the place (no internet). Method: Egyptian General Authority of
 *  Survey (Fajr 19.5 degrees, Isha 17.5 degrees), Asr with the standard shadow factor of 1, sunrise/sunset at 0.833 degrees.
 *  The formulas are the usual astronomical ones (sun declination and equation of time). */
object PrayerTimes {
    const val FAJR_ANGLE = 19.5
    const val ISHA_ANGLE = 17.5

    /** Hours of the local day (0..24) for Fajr, Sunrise, Dhuhr, Asr, Maghrib, Isha. */
    fun compute(year: Int, month: Int, day: Int, lat: Double, lon: Double, tzHours: Double): DoubleArray {
        val jd = julian(year, month, day) - lon / (15.0 * 24.0)
        fun angleTime(angle: Double, t: Double, ccw: Boolean): Double {
            val decl = sunDecl(jd + t)
            val noon = midDay(jd, t)
            val v = (-sin(rad(angle)) - sin(rad(decl)) * sin(rad(lat))) / (cos(rad(decl)) * cos(rad(lat)))
            val a = deg(acos(v.coerceIn(-1.0, 1.0))) / 15.0
            return noon + if (ccw) -a else a
        }
        fun asrTime(factor: Double, t: Double): Double {
            val decl = sunDecl(jd + t)
            val ang = -deg(atan(1.0 / (factor + tan(rad(abs(lat - decl))))))
            return angleTime(ang, t, false)
        }
        var fajr = 5.0 / 24; var sunrise = 6.0 / 24; var dhuhr = 12.0 / 24
        var asr = 13.0 / 24; var maghrib = 18.0 / 24; var isha = 18.0 / 24
        repeat(2) {
            fajr = angleTime(FAJR_ANGLE, fajr, true) / 24
            sunrise = angleTime(0.833, sunrise, true) / 24
            dhuhr = midDay(jd, dhuhr) / 24
            asr = asrTime(1.0, asr) / 24
            maghrib = angleTime(0.833, maghrib, false) / 24
            isha = angleTime(ISHA_ANGLE, isha, false) / 24
        }
        val shift = tzHours - lon / 15.0
        return doubleArrayOf(fajr, sunrise, dhuhr, asr, maghrib, isha).map { fixHour(it * 24 + shift) }.toDoubleArray()
    }

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)
    private fun fix(a: Double, b: Double): Double { val x = a - b * floor(a / b); return x }
    private fun fixAngle(a: Double) = fix(a, 360.0)
    private fun fixHour(a: Double) = fix(a, 24.0)

    private fun julian(y0: Int, m0: Int, d: Int): Double {
        var y = y0; var m = m0
        if (m <= 2) { y -= 1; m += 12 }
        val a = floor(y / 100.0)
        val b = 2 - a + floor(a / 4.0)
        return floor(365.25 * (y + 4716)) + floor(30.6001 * (m + 1)) + d + b - 1524.5
    }

    private fun sunPosition(jd: Double): Pair<Double, Double> {   // declination, equation of time (hours)
        val dd = jd - 2451545.0
        val g = fixAngle(357.529 + 0.98560028 * dd)
        val q = fixAngle(280.459 + 0.98564736 * dd)
        val l = fixAngle(q + 1.915 * sin(rad(g)) + 0.020 * sin(rad(2 * g)))
        val e = 23.439 - 0.00000036 * dd
        val ra = fixHour(deg(atan2(cos(rad(e)) * sin(rad(l)), cos(rad(l)))) / 15.0)
        val eqt = q / 15.0 - ra
        val decl = deg(asin(sin(rad(e)) * sin(rad(l))))
        return decl to eqt
    }
    private fun sunDecl(jd: Double) = sunPosition(jd).first
    private fun midDay(jd: Double, t: Double): Double = fixHour(12 - sunPosition(jd + t).second)
}
