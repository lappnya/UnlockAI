package com.lapp.unlockai.ui

import android.content.Context
import android.os.Bundle
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.lapp.unlockai.R

class FlowWrapLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ViewGroup(context, attrs) {

    private val hGap = (8 * context.resources.displayMetrics.density).toInt()
    private val vGap = (8 * context.resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val maxContentWidth = if (widthMode == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        }
        val childWidthSpec = if (widthMode == MeasureSpec.UNSPECIFIED) {
            widthMeasureSpec
        } else {
            MeasureSpec.makeMeasureSpec(maxContentWidth, MeasureSpec.AT_MOST)
        }
        val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        var lineX = 0
        var lineHeight = 0
        var totalHeight = paddingTop + paddingBottom
        var maxLineWidth = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            child.measure(childWidthSpec, childHeightSpec)
            val cw = child.measuredWidth
            val ch = child.measuredHeight

            if (lineX > 0 && lineX + cw > maxContentWidth) {
                totalHeight += lineHeight + vGap
                maxLineWidth = maxOf(maxLineWidth, lineX - hGap)
                lineX = 0
                lineHeight = 0
            }
            lineX += cw + hGap
            lineHeight = maxOf(lineHeight, ch)
        }
        if (lineHeight > 0) {
            totalHeight += lineHeight
            maxLineWidth = maxOf(maxLineWidth, lineX - hGap)
        }

        val desiredWidth = if (widthMode == MeasureSpec.EXACTLY) {
            widthSize
        } else {
            (maxLineWidth + paddingLeft + paddingRight).coerceAtMost(widthSize)
        }
        setMeasuredDimension(
            resolveSize(desiredWidth, widthMeasureSpec),
            resolveSize(totalHeight, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxRight = (r - l) - paddingRight
        var x = paddingLeft
        var y = paddingTop
        var lineHeight = 0

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (x > paddingLeft && x + cw > maxRight) {
                x = paddingLeft
                y += lineHeight + vGap
                lineHeight = 0
            }
            child.layout(x, y, x + cw, y + ch)
            x += cw + hGap
            lineHeight = maxOf(lineHeight, ch)
        }
    }
}

class NotiSumBlockWordsActivity : AppCompatActivity() {

    private lateinit var editInput: EditText
    private lateinit var btnAdd: TextView
    private lateinit var tvCount: TextView
    private lateinit var flowKeywords: FlowWrapLayout
    private lateinit var tvEmpty: TextView
    private lateinit var btnReset: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notisum_block_words)
        setupBackToolbar()

        editInput = findViewById(R.id.edit_block_words_input)
        btnAdd = findViewById(R.id.btn_add_block_words)
        tvCount = findViewById(R.id.tv_block_words_count)
        flowKeywords = findViewById(R.id.flow_block_words)
        tvEmpty = findViewById(R.id.tv_block_words_empty)
        btnReset = findViewById(R.id.btn_reset_block_words)

        btnAdd.setOnClickListener { handleAddKeywords() }
        btnReset.setOnClickListener { handleResetDefaults() }

        renderKeywords()
    }

    override fun onResume() {
        super.onResume()
        renderKeywords()
    }

    private fun handleAddKeywords() {
        val raw = editInput.text?.toString().orEmpty()
        val parsed = UnlockAiPrefs.parseBlockKeywords(raw)
        if (parsed.isEmpty()) {
            Toast.makeText(this, "请先输入至少一个拦截词", Toast.LENGTH_SHORT).show()
            return
        }
        val current = UnlockAiPrefs.getNotiSumBlockKeywords(this).toMutableList()
        var addedCount = 0
        parsed.forEach { kw ->
            if (kw !in current) {
                current.add(kw)
                addedCount++
            }
        }
        editInput.text?.clear()
        if (addedCount == 0) {
            Toast.makeText(this, "输入的词已在拦截列表中", Toast.LENGTH_SHORT).show()
            return
        }
        UnlockAiPrefs.setNotiSumBlockKeywords(this, current)
        renderKeywords()
        Toast.makeText(this, "已添加 $addedCount 个拦截词并同步", Toast.LENGTH_SHORT).show()
    }

    private fun handleResetDefaults() {
        val current = UnlockAiPrefs.getNotiSumBlockKeywords(this)
        if (current == UnlockAiPrefs.DEFAULT_BLOCK_KEYWORDS) {
            Toast.makeText(this, "当前已经是默认拦截词列表", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("恢复默认拦截词")
            .setMessage("确定要恢复为默认的 ${UnlockAiPrefs.DEFAULT_BLOCK_KEYWORDS.size} 个验证码与取件码拦截词吗？当前自定义列表将被替换。")
            .setPositiveButton("恢复默认") { _, _ ->
                UnlockAiPrefs.resetNotiSumBlockKeywords(this)
                renderKeywords()
                Toast.makeText(this, "已恢复默认拦截词并同步", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun renderKeywords() {
        val keywords = UnlockAiPrefs.getNotiSumBlockKeywords(this)
        tvCount.text = "共 ${keywords.size} 个"
        flowKeywords.removeAllViews()

        if (keywords.isEmpty()) {
            flowKeywords.visibility = View.GONE
            tvEmpty.visibility = View.VISIBLE
            return
        }

        flowKeywords.visibility = View.VISIBLE
        tvEmpty.visibility = View.GONE

        keywords.forEach { kw ->
            val chip = UiChipHelper.createPillChip(
                context = this,
                label = "$kw  ×",
                selected = false,
                addEndMargin = false
            )
            chip.setOnClickListener {
                val updated = UnlockAiPrefs.getNotiSumBlockKeywords(this).filter { it != kw }
                UnlockAiPrefs.setNotiSumBlockKeywords(this, updated)
                renderKeywords()
                Toast.makeText(this, "已移除「$kw」", Toast.LENGTH_SHORT).show()
            }
            flowKeywords.addView(chip)
        }
    }
}
