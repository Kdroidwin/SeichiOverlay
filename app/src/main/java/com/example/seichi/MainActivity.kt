// SPDX-License-Identifier: GPL-3.0-or-later
package com.example.seichi

import android.app.Activity
import android.content.Intent
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.view.Gravity
import android.widget.ImageButton
import android.graphics.Color
import android.view.View
import android.widget.ScrollView
import android.widget.Switch
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val images = ArrayList<Uri>()
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val m = M3(this)
        val dark = m.dark
        window.statusBarColor = m.surface
        window.navigationBarColor = m.surface
        @Suppress("DEPRECATION")
        if (!dark) window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(m.dp(24), m.dp(64), m.dp(24), m.dp(24))
        }
        fun add(v: View, height: Int, top: Int) = root.addView(v,
            LinearLayout.LayoutParams(-1, height).apply { topMargin = m.dp(top) })
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = "SeichiOverlay"; textSize = 30f; setTextColor(m.onSurface)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(ImageButton(this).apply {
            setImageResource(resources.getIdentifier("ic_palette", "drawable", packageName))
            imageTintList = ColorStateList.valueOf(m.onContainer)
            background = m.round(m.container, 100)
            contentDescription = "テーマを変更"
            setOnClickListener { chooseTheme(m) }
        }, LinearLayout.LayoutParams(m.dp(48), m.dp(48)))
        add(header, -2, 0)
        add(TextView(this).apply {
            text = "作品の画像をカメラに重ねて、同じ構図で撮影"
            textSize = 14f; setTextColor(m.onSurface)
        }, -2, 8)
        status = TextView(this).apply {
            textSize = 16f; setTextColor(m.onSurface)
            background = m.round(m.surfaceContainer, 12)
            setPadding(m.dp(16), m.dp(20), m.dp(16), m.dp(20))
        }
        add(status, -2, 32)
        fun button(label: String, bg: Int, fg: Int, top: Int, action: () -> Unit) =
            add(m.style(Button(this), bg, fg).apply {
                text = label; textSize = 14f; setOnClickListener { action() }
            }, m.dp(56), top)

        button("画像を選ぶ（複数可）", m.container, m.onContainer, 16) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }, 1)
        }
        button("カメラに重ねて開始", m.primary, m.onPrimary, 12) { start() }
        val prefs = getSharedPreferences("overlay", MODE_PRIVATE)
        add(Switch(this).apply {
            text = "4:3モード（カメラも4:3に）"
            textSize = 14f
            setTextColor(m.onSurface)
            background = m.round(m.surfaceContainer, 28)
            setPadding(m.dp(20), 0, m.dp(16), 0)
            thumbTintList = ColorStateList.valueOf(m.primary)
            trackTintList = ColorStateList.valueOf(m.primary)
            isChecked = prefs.getBoolean("mode43", false)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("mode43", on).apply() }
        }, m.dp(56), 12)
        button("オーバーレイを終了", Color.TRANSPARENT, m.primary, 12) {
            stopService(Intent(this, OverlayService::class.java))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(m.surface); isFillViewport = true; addView(root)
        })

        getPreferences(MODE_PRIVATE).getString("uris", null)
            ?.split("\n")?.forEach { images.add(Uri.parse(it)) }
        showCount()
    }

    private fun chooseTheme(m: M3) {
        val style = if (m.dark) android.R.style.Theme_DeviceDefault_Dialog_Alert
                    else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        val dialog = AlertDialog.Builder(this, style)
            .setTitle("テーマ")
            .setSingleChoiceItems(M3.NAMES, m.theme) { d, which ->
                getSharedPreferences("overlay", MODE_PRIVATE).edit().putInt("theme", which).apply()
                d.dismiss()
                recreate()
            }.create()
        dialog.window?.setBackgroundDrawable(m.round(m.surfaceContainer, 28))
        dialog.show()
    }

    private fun showCount() { status.text = "選択中の画像: ${images.size}枚" }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != 1 || resultCode != RESULT_OK || data == null) return
        val clip = data.clipData
        val picked = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri }
                     else listOfNotNull(data.data)
        picked.forEach {
            contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        images.clear()
        images.addAll(picked)
        getPreferences(MODE_PRIVATE).edit().putString("uris", images.joinToString("\n")).apply()
        showCount()
    }

    private fun start() {
        if (images.isEmpty()) return toast("先に画像を選んでください")
        if (!Settings.canDrawOverlays(this)) {
            toast("「他のアプリの上に重ねて表示」を許可して、戻ってもう一度押してください")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        startForegroundService(Intent(this, OverlayService::class.java)
            .putParcelableArrayListExtra("uris", images))
        try {
            startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
        } catch (e: Exception) {
            toast("カメラアプリを手動で開いてください")
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
