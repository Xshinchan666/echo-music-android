package com.rebase.ytmdl
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.random.Random
class SpectrumVisualizerView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) : View(context, attrs, defStyleAttr) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF4069"); style = Paint.Style.FILL }
    private val barCount = 24
    private val barHeights = FloatArray(barCount)
    var isActive = false
    var accentColor: Int = Color.parseColor("#FF4069")
        set(value) { field = value; paint.color = value; invalidate() }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat(); val barWidth = w / (barCount * 2 - 1)
        for (i in 0 until barCount) {
            if (isActive) { barHeights[i] = (barHeights[i] + (Random.nextFloat() - 0.5f) * 0.2f).coerceIn(0.1f, 1f) } else { barHeights[i] = (barHeights[i] * 0.8f).coerceAtLeast(0.05f) }
            val left = i * barWidth * 2; val right = left + barWidth; val top = h - (h * barHeights[i])
            canvas.drawRoundRect(left, top, right, h, barWidth / 2, barWidth / 2, paint)
        }
        if (isActive) postInvalidateDelayed(50)
    }
}
