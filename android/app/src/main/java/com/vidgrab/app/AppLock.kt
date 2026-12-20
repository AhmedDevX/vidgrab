package com.vidgrab.app

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat

/** Optional app lock: the phone's fingerprint / face / screen lock (BiometricPrompt), or a PIN or password set inside the app. */
object AppLock {
    private const val PREFS = "vidgrab_settings"
    private const val K_ON = "lock_on"
    private const val K_GRACE = "lock_grace_sec"
    private const val K_METHOD = "lock_method"   // "phone" or "pin"
    private const val K_SALT = "lock_salt"
    private const val K_HASH = "lock_hash"
    private const val K_WRONG = "lock_wrong_count"   // wrong tries since the last success
    private const val K_BLOCK = "lock_block_until"   // millis until which a new try is refused
    private const val AUTHS = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    @Volatile var unlocked = false
    /** True while the phone's own unlock screen is showing, so it never counts as leaving the app. */
    @Volatile private var flowActive = false
    /** True while a BiometricPrompt is on screen; a second one must never stack on the first. */
    @Volatile private var promptActive = false
    /** Callback waiting on the system screen-lock activity (the fallback when the fingerprint prompt cannot run). */
    private var pendingAuth: (() -> Unit)? = null
    const val REQ_DEVICE_CREDENTIAL = 4242
    /** Number of app screens currently on screen; the app counts as "left" when it reaches 0. */
    private var started = 0
    private val overlays = mutableListOf<View>()
    private var wrong = 0

    /** When the last screen went to the background, for the "lock after" delay. 0 = the app is not away. */
    private var leftAt = 0L
    private var blockedUntil = 0L

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** The lock is on by default when the phone can authenticate the user (a screen lock, fingerprint or face):
     *  it is what he asked for, and a phone with none of those would lock him out of his own app, so it stays off
     *  there until he sets one. An explicit choice, either way, always wins. */
    fun enabled(c: Context) = if (prefs(c).contains(K_ON)) prefs(c).getBoolean(K_ON, false) else canPhoneAuth(c)

    /** How long the app may stay in the background before it asks again. 0 = immediately. Saved as seconds. */
    fun graceSec(c: Context) = prefs(c).getInt(K_GRACE, 0).coerceIn(0, 3600)
    fun setGrace(c: Context, sec: Int) { prefs(c).edit().putInt(K_GRACE, sec.coerceIn(0, 3600)).apply() }
    fun method(c: Context) = prefs(c).getString(K_METHOD, "phone") ?: "phone"
    fun canPhoneAuth(c: Context) = BiometricManager.from(c).canAuthenticate(AUTHS) == BiometricManager.BIOMETRIC_SUCCESS

    fun enable(c: Context, method: String) { prefs(c).edit().putBoolean(K_ON, true).putString(K_METHOD, method).apply() }
    fun disable(c: Context) { prefs(c).edit().putBoolean(K_ON, false).remove(K_SALT).remove(K_HASH).apply() }
    private fun savePin(c: Context, pin: String) {
        val salt = PinHash.newSalt()
        prefs(c).edit().putString(K_SALT, salt).putString(K_HASH, PinHash.hash(pin, salt)).apply()
    }
    private fun pinOk(c: Context, pin: String) =
        PinHash.matches(pin, prefs(c).getString(K_SALT, "") ?: "", prefs(c).getString(K_HASH, "") ?: "")

    fun locked(): Boolean { overlays.removeAll { it.parent == null }; return overlays.isNotEmpty() }

    /** True before the lock screen is even drawn (onCreate runs before onStart adds it): startup dialogs must wait. */
    fun willLock(c: Context) = enabled(c) && !unlocked

    // ---- when to ask: every time the app comes back from the background (no grace time)

    /** Call from onStart of every app screen. */
    fun onStart(act: AppCompatActivity) {
        started++
        if (!enabled(act)) { unlocked = true; return }
        // Back from the background after the allowed time: ask again. Within it, the app stays open.
        if (unlocked && leftAt > 0L) {
            val away = android.os.SystemClock.elapsedRealtime() - leftAt
            if (away >= graceSec(act) * 1000L) unlocked = false
            leftAt = 0L
        }
        if (!unlocked) show(act)
    }

    /** Call from onStop of every app screen. When the last screen stops (not a rotation), the app locks. */
    fun onStop(act: AppCompatActivity) {
        started = (started - 1).coerceAtLeast(0)
        if (started == 0 && !act.isChangingConfigurations && enabled(act) && !flowActive) {
            // Immediately means immediately; otherwise the clock starts now and onStart decides.
            if (graceSec(act) == 0) unlocked = false else leftAt = android.os.SystemClock.elapsedRealtime()
        }
    }

    // ---- phone fingerprint / face / screen lock

    /** [flow] is true for the Settings screens (turning the lock on or off): the phone's own unlock screen then
     *  does not count as leaving the app. */
    fun phoneAuth(act: AppCompatActivity, title: String, flow: Boolean = false, onOk: () -> Unit) {
        if (promptActive || act.isFinishing || act.isDestroyed) return
        // The system credential screen stops this activity; that must not count as leaving the app.
        flowActive = true
        // Fingerprint/face only here. The old prompt also asked for DEVICE_CREDENTIAL inside
        // BiometricPrompt, and on Ahmed's phone that combination closed the app the moment the
        // lock screen appeared (video 2026-12-19: lock screen for a blink, then the launcher).
        // The screen-lock PIN/pattern now goes through Android's own confirm-credential screen,
        // which is the path every phone implements.
        val biometric = BiometricManager.from(act)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
        if (!biometric) { keyguardAuth(act, title, onOk); return }
        promptActive = true
        try {
            val prompt = BiometricPrompt(act, ContextCompat.getMainExecutor(act), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    promptActive = false; flowActive = false; onOk()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    promptActive = false
                    try { CrashLog.note(act, "biometric error $errorCode: $errString") } catch (_: Throwable) {}
                    // Cancel / no match lockout / hardware trouble: fall back to the phone's own
                    // screen lock instead of leaving him stuck on (or thrown out of) the lock screen.
                    if (!act.isFinishing && !act.isDestroyed) keyguardAuth(act, title, onOk)
                    else flowActive = false
                }
            })
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .setNegativeButtonText(act.getString(android.R.string.cancel))
                .build()
            prompt.authenticate(info)
        } catch (t: Throwable) {
            // A prompt that cannot even launch must never take the whole app down with it.
            promptActive = false
            try { CrashLog.write(act, Thread.currentThread(), t) } catch (_: Throwable) {}
            keyguardAuth(act, title, onOk)
        }
    }

    /** Android's own screen-lock confirmation (fingerprint, PIN, pattern or password, as the phone is set up). */
    private fun keyguardAuth(act: AppCompatActivity, title: String, onOk: () -> Unit) {
        try {
            val km = act.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            val intent = km.createConfirmDeviceCredentialIntent(title, null)
            if (intent == null) {
                // No screen lock set on the phone at all: there is nothing to confirm against,
                // so do not lock him out of his own app.
                flowActive = false; onOk(); return
            }
            pendingAuth = onOk
            @Suppress("DEPRECATION") act.startActivityForResult(intent, REQ_DEVICE_CREDENTIAL)
        } catch (t: Throwable) {
            pendingAuth = null; flowActive = false
            try { CrashLog.write(act, Thread.currentThread(), t) } catch (_: Throwable) {}
            try { Toast.makeText(act, t.message ?: t.javaClass.simpleName, Toast.LENGTH_LONG).show() } catch (_: Throwable) {}
        }
    }

    /** Every app screen forwards onActivityResult here; returns true when it was the screen-lock answer. */
    fun onAuthResult(requestCode: Int, resultCode: Int): Boolean {
        if (requestCode != REQ_DEVICE_CREDENTIAL) return false
        flowActive = false
        val ok = pendingAuth; pendingAuth = null
        if (resultCode == Activity.RESULT_OK) ok?.invoke()
        // Cancelled: stay on the lock screen, Unlock can be tapped again.
        return true
    }

    // ---- PIN dialogs

    private fun pinField(act: AppCompatActivity, hint: Int) = EditText(act).apply {
        this.hint = act.getString(hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    private fun box(act: AppCompatActivity, vararg v: View) = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val p = (20 * act.resources.displayMetrics.density).toInt()
        setPadding(p, p / 2, p, 0)
        v.forEach { addView(it, LinearLayout.LayoutParams(-1, -2)) }
    }

    private fun glassBox(act: AppCompatActivity, title: String, positive: String, onPositive: () -> Unit, vararg fields: View) {
        val parts = GlassDialog.build(act, title, null, positive, onPositive,
            act.getString(android.R.string.cancel), null, positiveIcon = R.drawable.ic_check)
        val dp = act.resources.displayMetrics.density
        fields.forEach { parts.body.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() }) }
        parts.dialog.show()
    }

    private fun lightField(act: AppCompatActivity, hint: Int) = pinField(act, hint).apply {
        setTextColor(Color.WHITE); setHintTextColor(Ui.hintText(act))
    }

    /** Ask for a new PIN (twice) and save it. */
    fun setPinDialog(act: AppCompatActivity, onSaved: () -> Unit) {
        val a = lightField(act, R.string.lock_new_pin)
        val b = lightField(act, R.string.lock_confirm_pin)
        glassBox(act, act.getString(R.string.lock_pin), act.getString(android.R.string.ok), {
            val x = a.text.toString()
            when {
                x.length < 4 -> { Toast.makeText(act, R.string.lock_pin_short, Toast.LENGTH_SHORT).show(); setPinDialog(act, onSaved) }
                x != b.text.toString() -> { Toast.makeText(act, R.string.lock_pin_mismatch, Toast.LENGTH_SHORT).show(); setPinDialog(act, onSaved) }
                else -> { savePin(act, x); onSaved() }
            }
        }, a, b)
    }

    /** Ask for the current PIN and run [onOk] when it is right. */
    fun askPin(act: AppCompatActivity, onOk: () -> Unit) {
        val a = lightField(act, R.string.lock_enter_pin)
        glassBox(act, act.getString(R.string.lock_confirm_title), act.getString(android.R.string.ok), {
            val pin = a.text.toString()
            val p = prefs(act)
            // The cap lives in prefs, so closing and reopening the app does not hand out five more tries.
            if (p.getLong(K_BLOCK, 0L) > System.currentTimeMillis()) {
                Toast.makeText(act, R.string.lock_wait, Toast.LENGTH_SHORT).show()
            } else {
                // The check is 100k rounds of PBKDF2: it never runs on the main thread.
                Thread {
                    val ok = try { pinOk(act, pin) } catch (_: Throwable) { false }
                    act.runOnUiThread {
                        if (ok) {
                            p.edit().putInt(K_WRONG, 0).putLong(K_BLOCK, 0L).apply()
                            onOk()
                        } else {
                            val n = p.getInt(K_WRONG, 0) + 1
                            if (n >= 5) {
                                p.edit().putInt(K_WRONG, 0)
                                    .putLong(K_BLOCK, System.currentTimeMillis() + 30_000L).apply()
                                Toast.makeText(act, R.string.lock_wait, Toast.LENGTH_SHORT).show()
                            } else {
                                p.edit().putInt(K_WRONG, n).apply()
                                Toast.makeText(act, R.string.lock_wrong, Toast.LENGTH_SHORT).show()
                                if (!act.isFinishing && !act.isDestroyed) askPin(act, onOk)
                            }
                        }
                    }
                }.start()
            }
        }, a)
    }

    /** Confirm the user with whichever method is set, then run [onOk]. */
    fun confirm(act: AppCompatActivity, onOk: () -> Unit) {
        if (method(act) == "pin") askPin(act, onOk) else phoneAuth(act, act.getString(R.string.lock_confirm_title), flow = true, onOk = onOk)
    }

    // ---- the lock screen (covers the whole app until unlocked)

    private fun show(act: AppCompatActivity) {
        if (overlays.any { it.parent != null && it.tag == act }) return
        val dp = act.resources.displayMetrics.density
        fun px(n: Int) = (n * dp).toInt()
        val root = FrameLayout(act).apply {
            background = Ui.background(act)
            isClickable = true; isFocusable = true
        }
        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(px(32), px(32), px(32), px(32))
        }
        col.addView(ImageView(act).apply {
            setImageResource(R.drawable.ic_lock); setColorFilter(Ui.ink(act))
            setPadding(px(22), px(22), px(22), px(22))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.gold(act)) }
        }, LinearLayout.LayoutParams(px(88), px(88)))
        col.addView(TextView(act).apply {
            text = act.getString(R.string.lock_locked); textSize = 22f; paint.isFakeBoldText = true
            setTextColor(Ui.primaryText(act)); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(18) })

        fun done() {
            unlocked = true; wrong = 0
            (act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
            overlays.toList().forEach { (it.parent as? ViewGroup)?.removeView(it) }
            overlays.clear()
        }
        fun pillButton(label: String, primary: Boolean, onClick: () -> Unit) = Button(act).apply {
            text = label; isAllCaps = false; textSize = 16f; paint.isFakeBoldText = true
            minimumHeight = px(50)
            stateListAnimator = null
            setTextColor(if (primary) Ui.ink(act) else Ui.primaryText(act))
            background = GradientDrawable().apply {
                cornerRadius = 28 * dp
                if (primary) { colors = intArrayOf(Ui.goldLight(act), Ui.goldDeep(act)); orientation = GradientDrawable.Orientation.LEFT_RIGHT }
                else { setColor(Ui.surface(act)); setStroke(px(1), Ui.strokeStrong(act)) }
            }
            setOnClickListener { onClick() }
        }
        val phone = { phoneAuth(act, act.getString(R.string.lock_locked)) { done() } }
        if (method(act) == "pin") {
            val input = pinField(act, R.string.lock_enter_pin).apply { gravity = Gravity.CENTER; setTextColor(Ui.primaryText(act)) }
            col.addView(input, LinearLayout.LayoutParams(px(260), -2).apply { topMargin = px(22) })
            val msg = TextView(act).apply { setTextColor(0xFFFFB4A8.toInt()); textSize = 13f; gravity = Gravity.CENTER }
            col.addView(msg, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(6) })
            fun tryPin() {
                if (SystemClock.elapsedRealtime() < blockedUntil) { msg.text = act.getString(R.string.lock_wait); return }
                if (pinOk(act, input.text.toString())) done()
                else {
                    wrong++
                    input.setText("")
                    msg.text = act.getString(R.string.lock_wrong)
                    if (wrong >= 5) { blockedUntil = SystemClock.elapsedRealtime() + 30_000L; wrong = 0; msg.text = act.getString(R.string.lock_wait) }
                }
            }
            input.setOnEditorActionListener { _, _, _ -> tryPin(); true }
            col.addView(pillButton(act.getString(R.string.lock_unlock), true) { tryPin() },
                LinearLayout.LayoutParams(px(260), -2).apply { topMargin = px(10) })
            if (canPhoneAuth(act)) col.addView(pillButton(act.getString(R.string.lock_use_phone), false) { phone() },
                LinearLayout.LayoutParams(px(260), -2).apply { topMargin = px(10) })
        } else {
            col.addView(pillButton(act.getString(R.string.lock_unlock), true) { phone() },
                LinearLayout.LayoutParams(px(260), -2).apply { topMargin = px(26) })
        }
        // The installed version, on the lock screen itself: every build used to arrive with the
        // same file name, so this is how he can see the new one really replaced the old one.
        col.addView(TextView(act).apply {
            text = "v" + (try { act.packageManager.getPackageInfo(act.packageName, 0).versionName } catch (_: Throwable) { "" })
            textSize = 13f; setTextColor(Ui.secondaryText(act)); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(16) })
        root.addView(col, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        act.findViewById<ViewGroup>(android.R.id.content).addView(root, ViewGroup.LayoutParams(-1, -1))
        root.tag = act
        overlays.add(root)
        // No automatic prompt: it fired while the screen was still starting (and while startup
        // dialogs were up) and the app closed straight back to the launcher. Unlock is one tap.
    }
}
