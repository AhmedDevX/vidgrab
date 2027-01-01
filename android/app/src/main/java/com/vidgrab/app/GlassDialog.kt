package com.vidgrab.app

import android.animation.ObjectAnimator
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Dark glass card dialog in the app's look: frosted card (real window blur on Android 12+), light border,
 *  gradient icon badge on top, and pill buttons that each carry a round icon (download arrow, X). */
object GlassDialog {
    class Parts(val dialog: Dialog, val body: LinearLayout)

    /** Pill button with a round icon circle at the start. */
    fun button(ctx: Context, text: String, primary: Boolean, icon: Int, onClick: () -> Unit): View {
        val dp = ctx.resources.displayMetrics.density
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true; isFocusable = true
            minimumHeight = (52 * dp).toInt()
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (18 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 30 * dp
                if (primary) { colors = intArrayOf(Ui.goldLight(ctx), Ui.goldDeep(ctx)); orientation = GradientDrawable.Orientation.LEFT_RIGHT }
                else { setColor(Ui.surface(ctx)); setStroke((1.2f * dp).toInt().coerceAtLeast(1), Ui.strokeStrong(ctx)) }
            }
            val circle = FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (primary) Ui.ink(ctx) else Ui.stroke(ctx))
                }
            }
            circle.addView(ImageView(ctx).apply {
                setImageResource(icon)
                setColorFilter(if (primary) Ui.goldLight(ctx) else Color.WHITE)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt(), Gravity.CENTER))
            addView(circle, LinearLayout.LayoutParams((34 * dp).toInt(), (34 * dp).toInt()))
            addView(TextView(ctx).apply {
                this.text = text; textSize = 15.5f; paint.isFakeBoldText = true
                setTextColor(if (primary) Ui.ink(ctx) else Color.WHITE)
                setPadding((10 * dp).toInt(), 0, 0, 0)
                // One line, shrinking a little for long words, so two buttons side by side stay the same size.
                maxLines = 1; gravity = Gravity.CENTER_VERTICAL or Gravity.START
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 11, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            setOnClickListener {
                animate().scaleX(0.96f).scaleY(0.96f).setDuration(70).withEndAction {
                    animate().scaleX(1f).scaleY(1f).setDuration(90).start(); onClick()
                }.start()
            }
        }
    }

    fun build(
        ctx: Context, title: String, message: String?,
        positive: String?, onPositive: (() -> Unit)?,
        negative: String?, onNegative: (() -> Unit)?,
        /** An optional third action, shown between the two. The duplicate dialog needs three: open, download again,
         *  cancel, and a dialog that only had two forced him to choose between opening and downloading. */
        neutral: String? = null, onNeutral: (() -> Unit)? = null,
        cancelable: Boolean = true,
        badge: Int? = null,
        positiveIcon: Int = R.drawable.ic_download,
        negativeIcon: Int = R.drawable.ic_close,
        /** A dangerous confirm button fills while the finger stays on it. A quick tap still confirms,
         *  so a flow that worked by tapping cannot be left stuck. */
        holdToConfirm: Boolean = false,
    ): Parts {
        val dp = ctx.resources.displayMetrics.density
        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val centered = badge != null
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            if (centered) gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * dp).toInt(), (26 * dp).toInt(), (24 * dp).toInt(), (22 * dp).toInt())
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Ui.sheetTop(ctx), Ui.sheetBottom(ctx))).apply {
                cornerRadius = 32 * dp; setStroke((1.2f * dp).toInt().coerceAtLeast(1), Ui.strokeStrong(ctx))
            }
        }
        var pulse: ObjectAnimator? = null
        if (badge != null) {
            val b = FrameLayout(ctx).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Ui.goldLight(ctx), Ui.goldDeep(ctx))).apply { shape = GradientDrawable.OVAL }
                elevation = 8 * dp
            }
            b.addView(ImageView(ctx).apply {
                setImageResource(badge); setColorFilter(Ui.ink(ctx))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams((34 * dp).toInt(), (34 * dp).toInt(), Gravity.CENTER))
            card.addView(b, LinearLayout.LayoutParams((72 * dp).toInt(), (72 * dp).toInt()))
            pulse = ObjectAnimator.ofPropertyValuesHolder(b,
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.08f),
                android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.08f)).apply {
                duration = 900; repeatCount = ObjectAnimator.INFINITE; repeatMode = ObjectAnimator.REVERSE
                interpolator = AccelerateDecelerateInterpolator()
            }
        }
        card.addView(TextView(ctx).apply {
            text = title; textSize = 21f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
            if (centered) { gravity = Gravity.CENTER; setPadding(0, (14 * dp).toInt(), 0, 0) }
        })
        if (message != null) card.addView(TextView(ctx).apply {
            text = message; textSize = 15f; setTextColor(Ui.bodyText(ctx))
            if (centered) gravity = Gravity.CENTER
            setPadding(0, (8 * dp).toInt(), 0, 0)
        })
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        card.addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * dp).toInt() })
        if (positive != null || negative != null || neutral != null) {
            // Long labels: stack the buttons full width (same size) instead of squeezing them side by side.
            val stacked = (negative?.length ?: 0) + (positive?.length ?: 0) + (neutral?.length ?: 0) > 22
            val row = LinearLayout(ctx).apply { orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
            fun lp(last: Boolean) = if (stacked) LinearLayout.LayoutParams(-1, -2).apply { if (!last) bottomMargin = (10 * dp).toInt() }
                else LinearLayout.LayoutParams(0, -2, 1f).apply { if (!last) marginEnd = (10 * dp).toInt() }
            // Main action first when stacked, so it sits on top.
            val posView = if (positive != null) button(ctx, positive, true, positiveIcon) { dialog.dismiss(); onPositive?.invoke() } else null
            if (holdToConfirm && posView != null) {
                com.vidgrab.app.motion.HoldToConfirm.apply(posView, hint = ctx.getString(R.string.hold_hint))
            }
            val negView = if (negative != null) button(ctx, negative, false, negativeIcon) { dialog.dismiss(); onNegative?.invoke() } else null
            val neuView = if (neutral != null) button(ctx, neutral, false, R.drawable.ic_download) { dialog.dismiss(); onNeutral?.invoke() } else null
            if (stacked) {
                posView?.let { row.addView(it, lp(negView == null && neuView == null)) }
                neuView?.let { row.addView(it, lp(negView == null)) }
                negView?.let { row.addView(it, lp(true)) }
            } else {
                negView?.let { row.addView(it, lp(posView == null && neuView == null)) }
                neuView?.let { row.addView(it, lp(posView == null)) }
                posView?.let { row.addView(it, lp(true)) }
            }
            card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (20 * dp).toInt() })
        }
        dialog.setContentView(card)
        dialog.setCancelable(cancelable)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.5f)
            setLayout((ctx.resources.displayMetrics.widthPixels * 0.9f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            if (Build.VERSION.SDK_INT >= 31) {
                // Frosted look: blur the app behind the card where the phone supports it.
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes = attributes.apply { blurBehindRadius = 28 }
            }
        }
        card.alpha = 0f; card.translationY = 40f; card.scaleX = 0.94f; card.scaleY = 0.94f
        dialog.setOnShowListener {
            card.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(260).start()
            pulse?.start()
        }
        dialog.setOnDismissListener { pulse?.cancel() }
        return Parts(dialog, body)
    }
}
