// SPDX-License-Identifier: GPL-3.0-or-later
package com.example.seichi

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.widget.Button

// Material 3 の配色と部品。Android 12以降は壁紙の色(Dynamic Color)を使う
class M3(private val c: Context, val theme: Int = saved(c)) {
    companion object {
        val NAMES = arrayOf("AMOLED Black", "Dark", "White")

        // 0=AMOLED Black 1=Dark 2=White。未選択なら端末の設定に合わせる
        fun saved(c: Context): Int {
            val night = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                    Configuration.UI_MODE_NIGHT_YES
            return c.getSharedPreferences("overlay", Context.MODE_PRIVATE)
                .getInt("theme", if (night) 1 else 2)
        }
    }

    val dark = theme != 2

    private fun tone(id: Int, fallback: String) =
        if (Build.VERSION.SDK_INT >= 31) c.getColor(id) else Color.parseColor(fallback)

    val primary = if (dark) tone(android.R.color.system_accent1_200, "#D0BCFF")
        else tone(android.R.color.system_accent1_600, "#6750A4")
    val onPrimary = if (dark) tone(android.R.color.system_accent1_800, "#381E72") else Color.WHITE
    val container = if (dark) tone(android.R.color.system_accent2_700, "#4A4458")
        else tone(android.R.color.system_accent2_100, "#E8DEF8")
    val onContainer = if (dark) tone(android.R.color.system_accent2_100, "#E8DEF8")
        else tone(android.R.color.system_accent2_900, "#1D192B")
    val surface = if (theme == 0) Color.BLACK else if (dark) tone(android.R.color.system_neutral1_900, "#141218")
        else tone(android.R.color.system_neutral1_10, "#FEF7FF")
    val surfaceContainer = if (theme == 0) Color.parseColor("#101010") else if (dark) tone(android.R.color.system_neutral1_800, "#211F26")
        else tone(android.R.color.system_neutral1_50, "#F3EDF7")
    val onSurface = if (dark) tone(android.R.color.system_neutral1_100, "#E6E0E9")
        else tone(android.R.color.system_neutral1_900, "#1D1B20")

    fun dp(v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun round(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    fun style(b: Button, bg: Int, fg: Int) = b.apply {
        background = RippleDrawable(ColorStateList.valueOf(fg and 0x33FFFFFF), round(bg, 100), round(Color.WHITE, 100))
        setTextColor(fg)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        isAllCaps = false
        stateListAnimator = null
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(0, 0, 0, 0)
    }
}
