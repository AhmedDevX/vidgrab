package com.vidgrab.app

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Dark glass card dialog in the app's look: translucent card, light border, sand primary button, glass secondary button. */
object GlassDialog {
    class Parts(val dialog: Dialog, val body: LinearLayout)

    fun button(ctx: Context, text: String, primary: Boolean, onClick: () -> Unit): Button {
        val dp = ctx.resources.displayMetrics.density
        return Button(ctx).apply {
            this.text = text; isAllCaps = false; textSize = 15f; paint.isFakeBoldText = true
            stateListAnimator = null
            minHeight = (44 * dp).toInt(); minimumHeight = (44 * dp).toInt()
            setPadding((22 * dp).toInt(), 0, (22 * dp).toInt(), 0)
            setTextColor(if (primary) 0xFF2A1F14.toInt() else Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 22 * dp
                if (primary) { colors = intArrayOf(0xFFD8BC92.toInt(), 0xFFB98F6A.toInt()); orientation = GradientDrawable.Orientation.LEFT_RIGHT }
                else { setColor(0x24FFFFFF); setStroke(dp.toInt().coerceAtLeast(1), 0x44FFFFFF) }
            }
            setOnClickListener { onClick() }
        }
    }

    fun build(
        ctx: Context, title: String, message: String?,
        positive: String?, onPositive: (() -> Unit)?,
        negative: String?, onNegative: (() -> Unit)?,
        cancelable: Boolean = true,
    ): Parts {
        val dp = ctx.resources.displayMetrics.density
        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (22 * dp).toInt(), (24 * dp).toInt(), (18 * dp).toInt())
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xF2241C17.toInt(), 0xF2191310.toInt())).apply {
                cornerRadius = 28 * dp; setStroke(dp.toInt().coerceAtLeast(1), 0x44FFFFFF)
            }
        }
        card.addView(TextView(ctx).apply {
            text = title; textSize = 20f; paint.isFakeBoldText = true; setTextColor(Color.WHITE)
        })
        if (message != null) card.addView(TextView(ctx).apply {
            text = message; textSize = 15f; setTextColor(0xFFD9CDBF.toInt())
            setPadding(0, (10 * dp).toInt(), 0, 0)
        })
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        card.addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() })
        if (positive != null || negative != null) {
            val row = LinearLayout(ctx).apply { gravity = Gravity.END }
            if (negative != null) row.addView(button(ctx, negative, false) { dialog.dismiss(); onNegative?.invoke() },
                LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (10 * dp).toInt() })
            if (positive != null) row.addView(button(ctx, positive, true) { dialog.dismiss(); onPositive?.invoke() })
            card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (18 * dp).toInt() })
        }
        dialog.setContentView(card)
        dialog.setCancelable(cancelable)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.55f)
            setLayout((ctx.resources.displayMetrics.widthPixels * 0.9f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        card.alpha = 0f; card.scaleX = 0.92f; card.scaleY = 0.92f
        dialog.setOnShowListener {
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).start()
        }
        return Parts(dialog, body)
    }
}
