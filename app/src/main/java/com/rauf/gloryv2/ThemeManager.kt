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
        val bg = if (dark) Color.BLACK else Color.parseColor("#ECEFF4")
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
        if (dark) Color.WHITE else Color.parseColor("#09090B")

    fun secondaryText(dark: Boolean): Int =
        if (dark) Color.parseColor("#A1A1AA") else Color.parseColor("#52525B")

    fun subtleText(dark: Boolean): Int =
        if (dark) Color.parseColor("#D4D4D8") else Color.parseColor("#3F3F46")

    fun accentPrimaryBg(dark: Boolean): Int =
        if (dark) Color.WHITE else Color.parseColor("#09090B")

    fun accentPrimaryFg(dark: Boolean): Int =
        if (dark) Color.BLACK else Color.WHITE

    fun pillBtnBg(dark: Boolean): Int =
        if (dark) Color.parseColor("#1F1F24") else Color.parseColor("#E4E4E7")

    fun pillBtnFg(dark: Boolean): Int =
        if (dark) Color.WHITE else Color.parseColor("#09090B")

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
