package dev.inkrelay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import java.util.Locale

internal data class PowerStatusSample(val elapsedMs: Long, val flags: Int)

internal class PowerStatusPlot(
    context: Context,
    private val samples: List<PowerStatusSample>,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * density }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize((300 * density).toInt(), widthMeasureSpec),
            resolveSize((272 * density).toInt(), heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 85 * density
        val right = width - 28 * density
        val endMs = samples.last().elapsedMs.coerceAtLeast(1)
        val lanes = listOf("SCAP" to 0x10, "XVDD" to 0x04, "UART" to 0x08, "RSPW" to 0x02)
        lanes.forEachIndexed { index, (name, mask) ->
            val ready = (24 + index * 56) * density
            val unready = ready + 23 * density
            paint.color = Color.LTGRAY
            canvas.drawLine(left, ready, right, ready, paint)
            canvas.drawLine(left, unready, right, unready, paint)
            paint.color = Color.DKGRAY
            canvas.drawText(name, 14 * density, unready - 7 * density, paint)
            canvas.drawText("1", left - 14 * density, ready + 4 * density, paint)
            canvas.drawText("0", left - 14 * density, unready + 4 * density, paint)
            for (sample in samples) {
                val isReady = sample.flags and mask != 0
                val x = left + (right - left) * sample.elapsedMs / endMs
                paint.color = if (isReady) 0xFF00796B.toInt() else 0xFFB54708.toInt()
                canvas.drawCircle(x, if (isReady) ready else unready, 2.5f * density, paint)
            }
        }
        paint.color = Color.DKGRAY
        canvas.drawText("0 s", left, 246 * density, paint)
        val end = String.format(Locale.ROOT, "%.2f s", endMs / 1000.0)
        canvas.drawText(end, right - paint.measureText(end), 246 * density, paint)
    }
}
