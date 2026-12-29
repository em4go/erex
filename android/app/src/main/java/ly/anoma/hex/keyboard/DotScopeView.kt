package ly.anoma.hex.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import ly.anoma.hex.R
import kotlin.math.abs
import kotlin.math.sqrt

/** The dictation level scope in the keyboard strip: a scrolling dot waveform. Dots are batched into a few
 * alpha buckets and drawn with drawPoints instead of hundreds of drawCircle calls, so an update costs a tiny
 * display list instead of redrawing the whole strip heavily. */
internal class DotScopeView(context: Context) : View(context) {
    private companion object {
        const val BUCKETS = 8
        const val DOTS_PER_COLUMN = 7
    }
    private val levels = FloatArray(66)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ink = context.getColor(R.color.ink)
    private var tick = 0
    private var columns = 0
    private var buckets = Array(BUCKETS) { FloatArray(0) }
    private val counts = IntArray(BUCKETS)

    fun clear() { tick = 0; levels.fill(0f); invalidate() }

    fun push(rms: Float) {
        levels.copyInto(levels, 0, 1, levels.size)
        levels[levels.lastIndex] = (sqrt(rms.coerceAtLeast(0f)) * 3.2f).coerceIn(0f, 1f)
        tick++; invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val step = resources.displayMetrics.density * 5f
        columns = (w / step).toInt().coerceAtLeast(1)
        val max = columns * DOTS_PER_COLUMN * 2
        if (buckets[0].size < max) buckets = Array(BUCKETS) { FloatArray(max) }
    }

    override fun onDraw(canvas: Canvas) {
        if (columns <= 0 || width <= 0 || height <= 0) return
        val density = resources.displayMetrics.density
        val step = density * 5f
        val radius = density * .95f
        val cols = columns
        counts.fill(0)
        paint.color = ink
        paint.strokeWidth = radius * 2f
        for (x in 0 until cols) {
            val level = levels[(x * levels.size / cols).coerceAtMost(levels.lastIndex)]
            val wave = level * kotlin.math.sin((x + tick) * .55f) * 2.65f
            val cx = (x + .5f) * width / cols
            for (y in -3..3) {
                val edge = (1f - abs(y - wave)).coerceIn(0f, 1f)
                val bucket = (edge * (BUCKETS - 1) + .5f).toInt().coerceIn(0, BUCKETS - 1)
                val at = counts[bucket]
                buckets[bucket][at * 2] = cx
                buckets[bucket][at * 2 + 1] = height / 2f + y * step * .72f
                counts[bucket] = at + 1
            }
        }
        for (bucket in 0 until BUCKETS) {
            val count = counts[bucket]
            if (count == 0) continue
            paint.alpha = 26 + 220 * bucket / (BUCKETS - 1)
            canvas.drawPoints(buckets[bucket], 0, count * 2, paint)
        }
    }
}
