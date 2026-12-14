package com.rauf.gloryv2

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.WindowCompat

object ThemeManager {
    private const val PREFS = "rauf_glory_prefs"
    private const val KEY_DARK_MODE = "theme_oled_dark"

    fun isDark(context: Context): Boolean {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DARK_MODE, true)
    }

    fun toggle(context: Context): Boolean {
        val next = !isDark(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DARK_MODE, next).apply()
        return next
    }

    fun applySystemBars(activity: Activity, dark: Boolean) {
        val bg = if (dark) Color.parseColor("#050816") else Color.parseColor("#EEF4FF")
        activity.window.statusBarColor = bg
        activity.window.navigationBarColor = bg
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }

    fun cardBgRes(dark: Boolean): Int =
        if (dark) R.drawable.bg_ios_glass_dark else R.drawable.bg_ios_glass_light

    fun elevatedBgRes(dark: Boolean): Int =
        if (dark) R.drawable.bg_ios_glass_elevated_dark else R.drawable.bg_ios_glass_elevated_light

    fun pillBgRes(dark: Boolean): Int =
        if (dark) R.drawable.bg_ios_pill_dark else R.drawable.bg_ios_pill_light

    fun inputBgRes(dark: Boolean): Int =
        if (dark) R.drawable.bg_ios_input_dark else R.drawable.bg_ios_input_light

    fun primaryText(dark: Boolean): Int =
        if (dark) Color.WHITE else Color.parseColor("#0F172A")

    fun secondaryText(dark: Boolean): Int =
        if (dark) Color.parseColor("#94A3B8") else Color.parseColor("#475569")

    fun subtleText(dark: Boolean): Int =
        if (dark) Color.parseColor("#CBD5E1") else Color.parseColor("#334155")

    fun accentPrimaryBg(dark: Boolean): Int =
        if (dark) Color.parseColor("#0EA5E9") else Color.parseColor("#0284C7")

    fun accentPrimaryFg(dark: Boolean): Int =
        Color.WHITE

    fun pillBtnBg(dark: Boolean): Int =
        if (dark) Color.parseColor("#1E293B") else Color.parseColor("#E0F2FE")

    fun pillBtnFg(dark: Boolean): Int =
        if (dark) Color.parseColor("#E0F2FE") else Color.parseColor("#0F172A")

    fun styleSecondaryButton(btn: Button, dark: Boolean) {
        btn.backgroundTintList = ColorStateList.valueOf(pillBtnBg(dark))
        btn.setTextColor(pillBtnFg(dark))
    }

    fun stylePrimaryButton(btn: Button, dark: Boolean) {
        btn.backgroundTintList = ColorStateList.valueOf(accentPrimaryBg(dark))
        btn.setTextColor(accentPrimaryFg(dark))
    }

    fun styleDangerButton(btn: Button, dark: Boolean) {
        btn.backgroundTintList = ColorStateList.valueOf(
            if (dark) Color.parseColor("#2A1215") else Color.parseColor("#FEE2E2")
        )
        btn.setTextColor(Color.parseColor(if (dark) "#FCA5A5" else "#B91C1C"))
    }

    fun styleEditText(et: EditText, dark: Boolean) {
        et.setBackgroundResource(inputBgRes(dark))
        et.setTextColor(primaryText(dark))
        et.setHintTextColor(secondaryText(dark))
    }

    fun applyTextHierarchy(root: View, dark: Boolean, skipIds: Set<Int>) {
        if (root.id in skipIds) return
        if (root is TextView && root !is Button && root !is EditText) {
            when (root.tag as? String) {
                "title" -> root.setTextColor(primaryText(dark))
                "label" -> root.setTextColor(secondaryText(dark))
                "sub" -> root.setTextColor(subtleText(dark))
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                applyTextHierarchy(root.getChildAt(i), dark, skipIds)
            }
        }
    }
}
