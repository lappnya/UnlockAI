package com.lapp.unlockai.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Outline
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatRadioButton
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.lapp.unlockai.R
import dev.oneuiproject.oneui.layout.ToolbarLayout

class IconSettingsActivity : AppCompatActivity() {

    private data class StyleRowHolder(
        val style: AppIconStyle,
        val rowView: LinearLayout,
        val summaryView: TextView,
        val radioButton: AppCompatRadioButton
    )

    private val styleRows = mutableListOf<StyleRowHolder>()
    private lateinit var switchHideLauncher: SwitchCompat
    private var defaultSummaryColor: Int = 0
    private var accentSummaryColor: Int = 0
    private var suppressHideListener = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_icon_settings)

        val toolbarLayout = findViewById<ToolbarLayout>(R.id.toolbar_layout)
        toolbarLayout.showNavigationButtonAsBack = true
        toolbarLayout.setNavigationButtonOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        accentSummaryColor = resolveThemeColorPrimaryDark(this)
        defaultSummaryColor = ContextCompat.getColor(this, R.color.notisum_sub_text)

        val container = findViewById<LinearLayout>(R.id.icon_style_list_container)
        val rowHideLauncher = findViewById<LinearLayout>(R.id.row_hide_launcher)
        switchHideLauncher = findViewById(R.id.switch_hide_launcher)

        populateStyleRows(container)

        rowHideLauncher.setOnClickListener {
            switchHideLauncher.toggle()
        }

        switchHideLauncher.setOnCheckedChangeListener { _, isChecked ->
            if (suppressHideListener) return@setOnCheckedChangeListener
            if (isChecked) {
                suppressHideListener = true
                switchHideLauncher.isChecked = false
                suppressHideListener = false
                confirmHideLauncherIcon()
            } else {
                val style = UnlockAiPrefs.getAppIconStyle(this)
                if (LauncherIconManager.applyLauncherState(this, style, hideIcon = false)) {
                    UnlockAiPrefs.setHideLauncherIcon(this, false)
                    syncFromPrefs()
                    Toast.makeText(this, "已恢复桌面图标", Toast.LENGTH_SHORT).show()
                } else {
                    syncFromPrefs()
                    Toast.makeText(this, "恢复桌面图标失败，请稍后重试", Toast.LENGTH_SHORT).show()
                }
            }
        }

        syncFromPrefs()
    }

    override fun onResume() {
        super.onResume()
        if (::switchHideLauncher.isInitialized) {
            syncFromPrefs()
        }
    }

    private fun populateStyleRows(container: LinearLayout) {
        container.removeAllViews()
        styleRows.clear()

        val primaryTextColor = ContextCompat.getColor(this, R.color.notisum_primary_text)
        val previewSizePx = dpToPx(44)
        val selectableBgRes = resolveThemeAttrResourceId(android.R.attr.selectableItemBackground)
        val dividerRes = resolveThemeAttrResourceId(android.R.attr.listDivider)
        val entries = AppIconStyle.entries

        entries.forEachIndexed { index, style ->
            val row = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dpToPx(72)
                setPadding(dpToPx(18), dpToPx(12), dpToPx(18), dpToPx(12))
                isClickable = true
                isFocusable = true
                if (selectableBgRes != 0) {
                    setBackgroundResource(selectableBgRes)
                }
            }

            val previewView = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(previewSizePx, previewSizePx)
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(renderStylePreviewBitmap(style, previewSizePx))
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, previewSizePx * 0.28f)
                    }
                }
                clipToOutline = true
            }
            row.addView(previewView)

            val textCol = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginStart = dpToPx(16)
                    marginEnd = dpToPx(12)
                }
                orientation = LinearLayout.VERTICAL
            }

            val titleView = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                text = style.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(primaryTextColor)
            }
            textCol.addView(titleView)

            val summaryView = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dpToPx(2)
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(defaultSummaryColor)
            }
            textCol.addView(summaryView)
            row.addView(textCol)

            val radioButton = AppCompatRadioButton(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                isClickable = false
                isFocusable = false
                background = null
            }
            row.addView(radioButton)

            row.setOnClickListener {
                if (LauncherIconManager.applyLauncherState(
                        context = this,
                        style = style,
                        hideIcon = false
                    )
                ) {
                    UnlockAiPrefs.setAppIconStyle(this, style)
                    UnlockAiPrefs.setHideLauncherIcon(this, false)
                    syncFromPrefs()
                    Toast.makeText(
                        this,
                        "已切换为「${style.label}」，桌面将在 1～2 秒内刷新",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    syncFromPrefs()
                    Toast.makeText(this, "切换桌面图标失败，请稍后重试", Toast.LENGTH_SHORT).show()
                }
            }

            container.addView(row)
            styleRows.add(StyleRowHolder(style, row, summaryView, radioButton))

            if (index < entries.lastIndex) {
                val divider = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dpToPx(1).coerceAtLeast(1)
                    ).apply {
                        marginStart = dpToPx(78)
                    }
                    if (dividerRes != 0) {
                        setBackgroundResource(dividerRes)
                    } else {
                        setBackgroundColor(ContextCompat.getColor(this@IconSettingsActivity, R.color.notisum_divider))
                    }
                }
                container.addView(divider)
            }
        }
    }

    private fun renderStylePreviewBitmap(style: AppIconStyle, sizePx: Int): Bitmap {
        return when (style) {
            AppIconStyle.ONEUI5 -> {
                val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val inset = (sizePx * 0.18f).toInt()
                ContextCompat.getDrawable(this, R.drawable.ic_launcher_background)?.apply {
                    setBounds(-inset, -inset, sizePx + inset, sizePx + inset)
                    draw(canvas)
                }
                ContextCompat.getDrawable(this, R.drawable.ic_launcher_foreground)?.apply {
                    setBounds(-inset, -inset, sizePx + inset, sizePx + inset)
                    draw(canvas)
                }
                bitmap
            }
            AppIconStyle.ONEUI8_LIGHT -> {
                val src = BitmapFactory.decodeResource(resources, R.drawable.ic_launcher_oneui8_light_full)
                Bitmap.createScaledBitmap(src, sizePx, sizePx, true)
            }
            AppIconStyle.ONEUI8_DARK -> {
                val src = BitmapFactory.decodeResource(resources, R.drawable.ic_launcher_oneui8_dark_full)
                Bitmap.createScaledBitmap(src, sizePx, sizePx, true)
            }
        }
    }

    private fun confirmHideLauncherIcon() {
        AlertDialog.Builder(this)
            .setTitle("隐藏桌面图标")
            .setMessage("隐藏桌面图标后，桌面与应用抽屉将不再显示 UnlockAI；你仍可随时从模块管理器（如 LSPosed）列表点击 UnlockAI 进入应用并恢复图标。确认隐藏？")
            .setPositiveButton("确认隐藏") { _, _ ->
                val style = UnlockAiPrefs.getAppIconStyle(this)
                if (LauncherIconManager.applyLauncherState(this, style, hideIcon = true)) {
                    UnlockAiPrefs.setHideLauncherIcon(this, true)
                    syncFromPrefs()
                    Toast.makeText(this, "已隐藏桌面图标（可随时从模块管理器打开）", Toast.LENGTH_SHORT).show()
                } else {
                    syncFromPrefs()
                    Toast.makeText(this, "隐藏桌面图标失败，请稍后重试", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun resolveThemeColorPrimaryDark(ctx: Context): Int {
        val tv = TypedValue()
        return if (ctx.theme.resolveAttribute(androidx.appcompat.R.attr.colorPrimaryDark, tv, true)) {
            if (tv.resourceId != 0) ContextCompat.getColor(ctx, tv.resourceId) else tv.data
        } else {
            ContextCompat.getColor(ctx, R.color.notisum_accent_blue)
        }
    }

    private fun resolveThemeAttrResourceId(attr: Int): Int {
        val tv = TypedValue()
        return if (theme.resolveAttribute(attr, tv, true)) tv.resourceId else 0
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun syncFromPrefs() {
        LauncherIconManager.reconcileWithSystem(this)
        val currentStyle = UnlockAiPrefs.getAppIconStyle(this)
        val hideIcon = UnlockAiPrefs.isHideLauncherIcon(this)

        styleRows.forEach { holder ->
            val isSelected = holder.style == currentStyle
            holder.rowView.isEnabled = !hideIcon
            holder.rowView.alpha = if (hideIcon) 0.45f else 1.0f
            holder.radioButton.isChecked = isSelected
            holder.radioButton.isEnabled = !hideIcon

            if (isSelected) {
                holder.summaryView.text = if (hideIcon) {
                    "当前预设（已隐藏）· ${holder.style.description}"
                } else {
                    "当前使用 · ${holder.style.description}"
                }
                holder.summaryView.setTextColor(accentSummaryColor)
            } else {
                holder.summaryView.text = holder.style.description
                holder.summaryView.setTextColor(defaultSummaryColor)
            }
        }

        suppressHideListener = true
        switchHideLauncher.isChecked = hideIcon
        suppressHideListener = false
    }
}
