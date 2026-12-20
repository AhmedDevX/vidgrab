package com.vidgrab.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.net.Uri
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import java.security.MessageDigest
import java.net.URLEncoder

/** The YouTube sign-in used by the personal lists. The user signs in once on Google's own page inside a WebView; the cookies
 *  stay in the app's WebView cookie store. Sama Grab never sees the password. The cookies are used only to ask YouTube for the
 *  user's own Home, Music Home, subscriptions and channel list. A switch in Settings turns this off. */
object YtAuth {
    private const val YT = "https://www.youtube.com"

    fun enabled(ctx: Context) = ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).getBoolean("personal_feeds", true)
    fun setEnabled(ctx: Context, on: Boolean) { ctx.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE).edit().putBoolean("personal_feeds", on).apply() }

    private fun cookieMap(): Map<String, String> {
        val raw = CookieManager.getInstance().getCookie(YT) ?: return emptyMap()
        val m = LinkedHashMap<String, String>()
        for (part in raw.split(";")) {
            val i = part.indexOf('=')
            if (i > 0) m[part.substring(0, i).trim()] = part.substring(i + 1).trim()
        }
        return m
    }

    fun cookieHeader(origin: String): String = CookieManager.getInstance().getCookie(origin) ?: CookieManager.getInstance().getCookie(YT) ?: ""

    fun signedIn(): Boolean = cookieMap().let { it.containsKey("SAPISID") || it.containsKey("__Secure-3PAPISID") }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** The Authorization header YouTube's own web pages send: a hash of the time, the SAPISID cookie and the page origin. */
    fun authHeader(origin: String): String? {
        val m = cookieMap()
        val ts = System.currentTimeMillis() / 1000
        val main = m["SAPISID"] ?: m["__Secure-3PAPISID"] ?: return null
        val parts = ArrayList<String>()
        parts += "SAPISIDHASH ${ts}_${sha1("$ts $main $origin")}"
        m["__Secure-1PAPISID"]?.let { parts += "SAPISID1PHASH ${ts}_${sha1("$ts $it $origin")}" }
        m["__Secure-3PAPISID"]?.let { parts += "SAPISID3PHASH ${ts}_${sha1("$ts $it $origin")}" }
        return parts.joinToString(" ")
    }

    /** Removes the Google and YouTube cookies (best effort); other sites keep theirs. */
    fun signOut() {
        val cm = CookieManager.getInstance()
        val hosts = listOf("https://www.youtube.com", "https://m.youtube.com", "https://music.youtube.com", "https://accounts.google.com", "https://www.google.com")
        for (h in hosts) {
            val raw = cm.getCookie(h) ?: continue
            for (part in raw.split(";")) {
                val name = part.substringBefore('=').trim()
                if (name.isEmpty()) continue
                for (d in listOf("", "; Domain=.youtube.com", "; Domain=.google.com")) {
                    cm.setCookie(h, "$name=; Max-Age=0; Path=/$d")
                }
            }
        }
        cm.flush()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun showSignIn(act: Activity, onDone: (Boolean) -> Unit) {
        val dp = act.resources.displayMetrics.density
        val dlg = Dialog(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF1A1411.toInt()) }
        val bar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
        }
        bar.addView(TextView(act).apply {
            text = act.getString(R.string.yt_signin_title); textSize = 17f; paint.isFakeBoldText = true; setTextColor(0xFFFFFFFF.toInt())
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val close = TextView(act).apply {
            text = act.getString(R.string.dl_close); textSize = 16f; paint.isFakeBoldText = true; setTextColor(Ui.gold(act))
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt()); isClickable = true
        }
        bar.addView(close)
        root.addView(bar)
        val web = WebView(act)
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false; allowContentAccess = false
            // Google often refuses sign-in inside a WebView whose user agent says "wv": present the plain mobile Chrome one.
            userAgentString = userAgentString.replace("; wv", "").replace(Regex("Version/\\d+\\.\\d+\\s"), "")
        }
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(web, true) }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        var finished = false
        fun finish() {
            if (finished) return
            finished = true
            CookieManager.getInstance().flush()
            try { dlg.dismiss() } catch (_: Exception) {}
            web.destroy()
            onDone(signedIn())
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val s = request.url.scheme?.lowercase(); return s != "http" && s != "https"
            }
            override fun onPageFinished(view: WebView, url: String?) {
                CookieManager.getInstance().flush()
                val host = try { Uri.parse(url).host ?: "" } catch (_: Exception) { "" }
                if ((host == "youtube.com" || host.endsWith(".youtube.com")) && signedIn()) finish()
            }
        }
        close.setOnClickListener { finish() }
        dlg.setOnDismissListener { finish() }
        dlg.setContentView(root)
        web.loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=" + URLEncoder.encode("https://m.youtube.com/", "UTF-8"))
        dlg.show()
    }
}
