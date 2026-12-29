package ly.anoma.hex.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import ly.anoma.hex.R
import kotlin.math.cos
import kotlin.math.sin

/** The small transcribing spinner: eight dots stepping around a ring. Much cheaper than an animated Material
 * ProgressBar, which invalidates at display refresh rate while the speech model is finishing on the big cores. */
internal class DotSpinnerView(context: Context) : View(context) {
    private companion object {
        const val DOTS = 8
        const val STEP_MS = 90L
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = context.getColor(R.color.ink)
    private var step = 0
    private var running = false
    private val next = object : Runnable {
        override fun run() {
            if (!running) return
            step = (step + 1) % DOTS
            invalidate()
            postDelayed(this, STEP_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        step = 0
        invalidate()
        postDelayed(next, STEP_MS)
    }

    fun stop() {
        running = false
        removeCallbacks(next)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val ring = minOf(width, height) * .32f
        val radius = minOf(width, height) * .105f
        paint.color = ink
        for (i in 0 until DOTS) {
            val age = (i - step + DOTS) % DOTS
            paint.alpha = 35 + 220 * age / (DOTS - 1)
            val angle = i * (2.0 * Math.PI / DOTS)
            canvas.drawCircle(cx + (ring * cos(angle)).toFloat(), cy + (ring * sin(angle)).toFloat(), radius, paint)
        }
    }
}
