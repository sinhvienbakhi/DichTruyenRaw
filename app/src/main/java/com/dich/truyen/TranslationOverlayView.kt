package com.dich.truyen

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.View

data class TranslatedBlock(
    val rect: Rect,
    val translatedText: String
)

class TranslationOverlayView(context: Context) : View(context) {

    private var blocks: List<TranslatedBlock> = emptyList()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 255, 255, 255)
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(80, 15, 23, 42)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
    }

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    fun updateBlocks(newBlocks: List<TranslatedBlock>) {
        blocks = newBlocks
        invalidate()
    }

    fun clear() {
        blocks = emptyList()
        invalidate()
    }

    fun hasBlocks(): Boolean = blocks.isNotEmpty()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (blocks.isEmpty()) return

        val pad = dp(5f)
        val radius = dp(8f)
        val minReadableWidth = dp(84f)

        for (block in blocks) {
            val raw = block.rect
            var left = raw.left - pad
            var top = raw.top - pad
            var right = raw.right + pad
            var bottom = raw.bottom + pad

            // Khung chữ dọc manga/manhua thường hẹp ngang -> nới nhẹ bề ngang để chữ Việt dễ đọc
            if (right - left < minReadableWidth) {
                val cx = (left + right) / 2f
                left = cx - minReadableWidth / 2f
                right = cx + minReadableWidth / 2f
            }

            left = left.coerceIn(dp(4f), (width - dp(40f)).coerceAtLeast(dp(4f)))
            right = right.coerceIn(left + dp(36f), width - dp(4f))
            top = top.coerceIn(dp(4f), (height - dp(24f)).coerceAtLeast(dp(4f)))
            bottom = bottom.coerceIn(top + dp(20f), height - dp(4f))

            val box = RectF(left, top, right, bottom)
            val innerWidth = (box.width() - pad * 2).toInt().coerceAtLeast(1)
            val innerHeight = (box.height() - pad * 2).coerceAtLeast(1f)

            val layout = buildFittedLayout(block.translatedText, innerWidth, innerHeight)

            // Nếu chữ vẫn hơi dài hơn khung gốc theo chiều dọc thì mở rộng đáy khung vừa đủ chứa
            val finalBottom = maxOf(box.bottom, box.top + layout.height + pad * 2)
                .coerceAtMost(height - dp(4f))
            val drawBox = RectF(box.left, box.top, box.right, finalBottom)

            canvas.drawRoundRect(drawBox, radius, radius, bgPaint)
            canvas.drawRoundRect(drawBox, radius, radius, borderPaint)

            val dy = drawBox.top + (drawBox.height() - layout.height) / 2f
            canvas.save()
            canvas.translate(drawBox.left + pad, dy.coerceAtLeast(drawBox.top + pad))
            layout.draw(canvas)
            canvas.restore()
        }
    }

    private fun buildFittedLayout(text: String, availWidth: Int, availHeight: Float): StaticLayout {
        var spSize = 14f
        var bestLayout: StaticLayout? = null
        while (spSize >= 8.5f) {
            textPaint.textSize = sp(spSize)
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, textPaint, availWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.05f)
                .setIncludePad(false)
                .build()
            bestLayout = layout
            if (layout.height <= availHeight) {
                return layout
            }
            spSize -= 1f
        }
        return bestLayout!!
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
}