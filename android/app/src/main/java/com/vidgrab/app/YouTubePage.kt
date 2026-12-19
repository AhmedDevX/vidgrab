package com.vidgrab.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * YouTube tab: the normal m.youtube.com site inside a WebView, so the user signs in
 * the usual way and sees their own Home and Subscriptions. VidGrab never sees the
 * password; cookies stay in this app's WebView storage on the phone.
 *
 * Downloading: (1) a floating Download button shows on a video page; (2) a small
 * injected script adds a round download button on video thumbnails in the feeds
 * (best effort, YouTube can change its page and break it). Both only report a
 * video id; the app then builds the URL and shows its quality list.
 */
class YouTubePage(
    private val context: Context,
    private val onDownload: (String) -> Unit,
) {
    val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val web = WebView(context)

    init {
        // Pull down at the top of the YouTube tab and the page reloads: on a web page that is the honest equivalent of
        // a rescan. Returning false keeps YouTube's own scrolling and gestures untouched.
        web.setOnTouchListener(object : android.view.View.OnTouchListener {
            private var y0 = 0f
            private var x0 = 0f
            private var armed = false
            override fun onTouch(v: android.view.View, e: android.view.MotionEvent): Boolean {
                val dp = context.resources.displayMetrics.density
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> { y0 = e.y; x0 = e.x; armed = false }
                    android.view.MotionEvent.ACTION_MOVE -> if (!armed && web.scrollY <= 0 &&
                        e.y - y0 > 56 * dp && kotlin.math.abs(e.x - x0) < 40 * dp) armed = true
                    android.view.MotionEvent.ACTION_UP -> if (armed) { armed = false; web.post { try { web.reload() } catch (_: Throwable) {} } }
                    android.view.MotionEvent.ACTION_CANCEL -> armed = false
                }
                return false
            }
        })
    }
    /** Reload the page the tab is showing, for the refresh control and the pull gesture alike. */
    fun reload() { try { web.post { try { web.reload() } catch (_: Throwable) {} } } catch (_: Throwable) {} }

    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val floatBtn = LinearLayout(context)
    private val homeTab = TextView(context)
    private val subsTab = TextView(context)
    private val main = Handler(Looper.getMainLooper())
    private var loaded = false
    private lateinit var webHost: FrameLayout
    private var showingSubs = false
    private var lastClickMs = 0L

    companion object {
        const val HOME = "https://m.youtube.com/"
        const val SUBS = "https://m.youtube.com/feed/subscriptions"
        private val ID_RE = Regex("^[A-Za-z0-9_-]{11}$")
        private val URL_ID_RE = Regex("(?:[?&]v=|/shorts/)([A-Za-z0-9_-]{11})(?:[&?/]|$)")

        /** On every touch start, tells the app which sideways scrolls the touched page element can still do (an image carousel in a
         *  community post, a chip row, a swipe gallery), so the app's own page swipe leaves that finger alone. Bit 1 = fingers moving
         *  left can reveal more, bit 2 = fingers moving right can. */
        private val SWIPE_SCRIPT = """
(function(){
 if(window.__vgh) return; window.__vgh=1;
 var RE=/carousel|swiper|slideshow|gallery/i;
 document.addEventListener('touchstart',function(e){
  var m=0,n=0,t=e.target;
  try{
   while(t&&t!==document.documentElement&&n++<40){
    if(t.nodeType===1){
     var cs=getComputedStyle(t),ox=cs.overflowX;
     if((ox==='auto'||ox==='scroll')&&t.scrollWidth>t.clientWidth+2){
      var max=t.scrollWidth-t.clientWidth,sl=Math.abs(t.scrollLeft),rtl=cs.direction==='rtl';
      var more=sl<max-1,back=sl>1;
      if(rtl){var x=more;more=back;back=x;}
      if(more)m|=1; if(back)m|=2;
     } else if((cs.scrollSnapType||'').indexOf('x')>=0 || RE.test((t.tagName||'')+' '+(typeof t.className==='string'?t.className:'')+' '+(t.id||''))){
      m|=3;
     }
    }
    t=t.parentElement;
   }
  }catch(err){}
  try{VidGrabYT.hs(m);}catch(err){}
 },{passive:true,capture:true});
})();
"""

        /** Adds a round download button on video thumbnails; calls VidGrabYT.download(id). */
        private val SCRIPT = """
(function(){
 if(window.__vg) return; window.__vg=1;
 var RE=/(?:[?&]v=|\/shorts\/)([A-Za-z0-9_-]{11})(?:[&?\/]|${'$'})/;
 var st=document.createElement('style');
 st.textContent='.vg-btn{position:absolute;top:6px;right:6px;z-index:2147483000;width:34px;height:34px;border-radius:17px;background:#D8BC92;color:#2A1F14;font:700 18px/34px sans-serif;text-align:center;box-shadow:0 1px 4px rgba(0,0,0,.5)}';
 (document.head||document.documentElement).appendChild(st);
 function scan(){
  var as=document.querySelectorAll('a[href]');
  for(var i=0;i<as.length;i++){
   var a=as[i]; if(a.__vg) continue;
   var m=RE.exec(a.getAttribute('href')||''); if(!m) continue;
   var r=a.getBoundingClientRect(); if(r.width<110||r.height<55) continue;
   a.__vg=1;
   if(a.querySelector('.vg-btn')) continue;
   if(getComputedStyle(a).position==='static') a.style.position='relative';
   var b=document.createElement('span'); b.className='vg-btn'; b.textContent='\u2193'; b.setAttribute('data-id',m[1]);
   a.appendChild(b);
  }
 }
 var last=0;
 function hit(e){
  var t=e.target&&e.target.closest?e.target.closest('.vg-btn'):null;
  if(!t) return;
  e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
  var now=Date.now(); if(now-last<700) return; last=now;
  try{ VidGrabYT.download(t.getAttribute('data-id')); }catch(x){}
 }
 document.addEventListener('click',hit,true);
 document.addEventListener('touchend',hit,true);
 var tm=null;
 new MutationObserver(function(){ clearTimeout(tm); tm=setTimeout(scan,400); }).observe(document.documentElement,{childList:true,subtree:true});
 setInterval(scan,2000); scan();
})();
"""
    }

    /** Sideways scrolls the touched page element can do right now (see SWIPE_SCRIPT); reset on every new touch. */
    @Volatile private var swipeMask = 0
    /** True when the page under the finger can still scroll sideways in [dir] (+1 = finger moving left, -1 = right). */
    fun webCanScroll(dir: Int): Boolean = (swipeMask and (if (dir > 0) 1 else 2)) != 0

    private inner class Bridge {
        @JavascriptInterface
        fun hs(mask: Int) { swipeMask = mask }

        @JavascriptInterface
        fun download(id: String?) {
            val vid = id ?: return
            if (!ID_RE.matches(vid)) return
            main.post {
                val host = try { Uri.parse(web.url).host ?: "" } catch (_: Exception) { "" }
                if (host == "youtube.com" || host.endsWith(".youtube.com")) {
                    onDownload("https://www.youtube.com/watch?v=$vid")
                }
            }
        }
    }

    private fun glass(radius: Float, dp: Float) = GradientDrawable().apply {
        cornerRadius = radius * dp
        setColor(context.getColor(R.color.card_fill))
        setStroke(dp.toInt().coerceAtLeast(1), context.getColor(R.color.card_stroke))
    }

    private fun styleTabs() {
        val dp = context.resources.displayMetrics.density
        fun style(t: TextView, on: Boolean) {
            t.background = if (on) GradientDrawable().apply {
                cornerRadius = 22 * dp; setColor(Ui.goldTop(context))
            } else glass(22f, dp)
            t.setTextColor(if (on) Ui.ink(context) else Ui.primaryText(context))
        }
        style(homeTab, !showingSubs)
        style(subsTab, showingSubs)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun build() {
        val dp = context.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()

        fun tab(t: TextView, text: String, onClick: () -> Unit) = t.apply {
            this.text = text
            textSize = 15f; paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setPadding(px(10), px(10), px(10), px(10))
            isClickable = true
            setOnClickListener { onClick() }
        }
        tab(homeTab, context.getString(R.string.yt_home)) { open(false) }
        tab(subsTab, context.getString(R.string.yt_subs)) { open(true) }
        val tabs = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(homeTab, LinearLayout.LayoutParams(0, -2, 1f))
            addView(subsTab, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8) })
        }
        progress.apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.gold(context))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x00000000)
        }

        floatBtn.apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Ui.goldTop(context), Ui.goldDeep(context))).apply { cornerRadius = 26 * dp }
            setPadding(px(14), px(12), px(16), px(12))
            isClickable = true
            visibility = View.GONE
            setOnClickListener {
                val id = videoId(web.url)
                if (id != null) onDownload("https://www.youtube.com/watch?v=$id")
            }
            addView(android.widget.ImageView(context).apply {
                setImageResource(R.drawable.ic_download); setColorFilter(Ui.ink(context))
            }, LinearLayout.LayoutParams(px(20), px(20)))
            addView(TextView(context).apply {
                text = context.getString(R.string.download); textSize = 15f; paint.isFakeBoldText = true
                setTextColor(Ui.ink(context))
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(6) })
        }

        webHost = FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(android.graphics.Color.BLACK) }
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, 22 * dp)
                }
            }
        }
        webHost.addView(web, FrameLayout.LayoutParams(-1, -1))
        webHost.addView(floatBtn, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END)
            .apply { setMargins(0, 0, px(12), px(12)) })

        root.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(14), px(40), px(14), 0) })
        root.addView(progress, LinearLayout.LayoutParams(-1, px(3)).apply { setMargins(px(30), px(3), px(30), px(3)) })
        root.addView(webHost, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(px(10), 0, px(10), px(4)) })
        styleTabs()
        setupWeb()
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun setupWeb() {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
            // Google often refuses sign-in inside a WebView whose user agent says "wv".
            // Present the plain mobile Chrome user agent instead (not guaranteed to be accepted).
            userAgentString = userAgentString
                .replace("; wv", "")
                .replace(Regex("Version/\\d+\\.\\d+\\s"), "")
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }
        web.addJavascriptInterface(Bridge(), "VidGrabYT")
        web.setOnTouchListener { _, ev ->
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) swipeMask = 0
            // A sideways swipe the page does not use moves between Home and Subscriptions.
            swipeDetector.onTouchEvent(ev)
            false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val s = request.url.scheme?.lowercase()
                return s != "http" && s != "https"
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                updateFloat(url)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                updateFloat(url)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                updateFloat(url)
                val host = try { Uri.parse(url).host ?: "" } catch (_: Exception) { "" }
                if (host == "youtube.com" || host.endsWith(".youtube.com")) {
                    view.evaluateJavascript(SWIPE_SCRIPT, null)
                    view.evaluateJavascript(SCRIPT.replace("#D8BC92", String.format("#%06X", Ui.goldTop(context) and 0xFFFFFF)), null)
                }
                CookieManager.getInstance().flush()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.INVISIBLE
            }
        }
    }

    private val swipeDetector by lazy {
        android.view.GestureDetector(context, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                val dp = context.resources.displayMetrics.density
                if (kotlin.math.abs(dx) < 80 * dp || kotlin.math.abs(dx) < kotlin.math.abs(dy) * 1.6f) return false
                val forward = dx < 0                       // finger moving left = go to the next page
                if (webCanScroll(if (forward) 1 else -1)) return false
                swipeBetween(forward)
                return true
            }
        })
    }

    /** Slides the page sideways and loads the other of Home / Subscriptions, so the move feels like a page turn. */
    private fun swipeBetween(forward: Boolean) {
        if (forward == showingSubs) return
        if (!::webHost.isInitialized || webHost.width == 0) { open(forward); return }
        val dx = (if (forward) -1 else 1) * webHost.width * 0.18f
        webHost.animate().translationX(dx).alpha(0.3f).setDuration(110).withEndAction {
            open(forward)
            webHost.translationX = -dx
            webHost.animate().translationX(0f).alpha(1f).setDuration(170).start()
        }.start()
    }

    private fun videoId(url: String?): String? =
        if (url == null) null else URL_ID_RE.find(url)?.groupValues?.get(1)

    private fun updateFloat(url: String?) {
        val host = try { Uri.parse(url).host ?: "" } catch (_: Exception) { "" }
        val onYt = host == "youtube.com" || host.endsWith(".youtube.com")
        floatBtn.visibility = if (onYt && videoId(url) != null) View.VISIBLE else View.GONE
    }

    private fun open(subs: Boolean) {
        showingSubs = subs
        styleTabs()
        loaded = true
        web.loadUrl(if (subs) SUBS else HOME)
    }

    /** Open one page (a video's watch page) inside the app's own YouTube tab. */
    fun openUrl(url: String) {
        loaded = true
        web.loadUrl(url)
    }

    /** Load Home the first time the tab is opened. */
    fun ensureLoaded() {
        if (!loaded) open(false)
    }

    /** Returns true when it consumed the back press. */
    fun onBack(): Boolean = if (web.canGoBack()) { web.goBack(); true } else false

    fun destroy() = web.destroy()
}
