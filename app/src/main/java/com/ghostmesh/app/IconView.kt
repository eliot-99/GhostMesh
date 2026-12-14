package com.ghostmesh.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated Iconify/Lucide-style vector icons drawn in code (no emoji anywhere).
 * Stroke icons on a 24x24 grid, matching the cyber neo-brutalist theme.
 * Animations: pulse (scale), spin (radar), blink (recording), draw-in on show.
 */
class IconView(context: Context, private val icon: String, iconColor: Int) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeJoin = Paint.Join.MITER
        color = iconColor
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = iconColor
    }
    private var phase = 0f // 0..1 animation phase
    private var animator: ValueAnimator? = null

    init {
        contentDescription = icon
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = (24 * resources.displayMetrics.density).toInt()
        setMeasuredDimension(
            resolveSize(size, widthMeasureSpec),
            resolveSize(size, heightMeasureSpec)
        )
    }

    fun startPulse() {
        stopAnimation()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                val s = 1f + phase * 0.18f
                scaleX = s; scaleY = s
                alpha = 0.65f + phase * 0.35f
            }
            start()
        }
    }

    fun startSpin() {
        stopAnimation()
        animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 1600
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { rotation = it.animatedValue as Float }
            start()
        }
    }

    fun startBlink() {
        stopAnimation()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 500
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { alpha = 0.25f + (it.animatedValue as Float) * 0.75f }
            start()
        }
    }

    fun bounce() {
        animate().scaleX(1.3f).scaleY(1.3f).setDuration(110)
            .withEndAction { animate().scaleX(1f).scaleY(1f).setDuration(140).start() }
            .start()
    }

    fun stopAnimation() {
        animator?.cancel()
        animator = null
        alpha = 1f; scaleX = 1f; scaleY = 1f; rotation = 0f
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val u = minOf(width, height) / 24f
        paint.strokeWidth = 2.1f * u
        canvas.save()
        canvas.translate((width - 24 * u) / 2f, (height - 24 * u) / 2f)
        canvas.scale(u, u)
        drawIcon(canvas)
        canvas.restore()
    }

    private fun line(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) =
        canvas.drawLine(x1, y1, x2, y2, paint)

    private fun rect(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) =
        canvas.drawRect(l, t, r, b, paint)

    private fun circle(canvas: Canvas, cx: Float, cy: Float, r: Float, fill: Boolean = false) =
        canvas.drawCircle(cx, cy, r, if (fill) fillPaint else paint)

    private fun arc(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, start: Float, sweep: Float) =
        canvas.drawArc(RectF(l, t, r, b), start, sweep, false, paint)

    private fun path(canvas: Canvas, points: List<Pair<Float, Float>>, close: Boolean = false, fill: Boolean = false) {
        val p = Path()
        points.forEachIndexed { i, (x, y) -> if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }
        if (close) p.close()
        canvas.drawPath(p, if (fill) fillPaint else paint)
    }

    private fun drawIcon(canvas: Canvas) {
        when (icon) {
            "image" -> { // lucide image
                rect(canvas, 3f, 4f, 21f, 20f)
                circle(canvas, 8.5f, 9.5f, 1.8f, fill = true)
                path(canvas, listOf(3f to 17f, 9f to 11f, 13f to 15f, 16f to 12f, 21f to 17f))
            }
            "mic" -> { // lucide mic
                rect(canvas, 9f, 2f, 15f, 13f)
                arc(canvas, 5f, 6f, 19f, 18f, 0f, 180f)
                line(canvas, 12f, 18f, 12f, 22f)
                line(canvas, 8f, 22f, 16f, 22f)
            }
            "send" -> { // lucide send-horizontal
                path(canvas, listOf(3f to 5f, 21f to 12f, 3f to 19f, 7f to 12f), close = true)
                line(canvas, 7f, 12f, 21f, 12f)
            }
            "lock" -> { // lucide lock
                rect(canvas, 5f, 11f, 19f, 21f)
                arc(canvas, 8f, 3f, 16f, 13f, 180f, 180f)
                circle(canvas, 12f, 16f, 1.8f, fill = true)
            }
            "shield" -> { // lucide shield-check
                path(canvas, listOf(12f to 3f, 20f to 5.5f, 20f to 12f, 12f to 21f, 4f to 12f, 4f to 5.5f), close = true)
                path(canvas, listOf(8.5f to 12f, 11f to 14.5f, 15.5f to 9.5f))
            }
            "radar" -> { // lucide radar
                circle(canvas, 12f, 12f, 9f)
                circle(canvas, 12f, 12f, 4.5f)
                line(canvas, 12f, 12f, 19f, 5f)
                circle(canvas, 12f, 12f, 1.4f, fill = true)
            }
            "users" -> { // lucide users
                circle(canvas, 9f, 8f, 3.5f)
                arc(canvas, 2.5f, 13f, 15.5f, 23f, 180f, 180f)
                arc(canvas, 14f, 5f, 21f, 12f, -70f, 140f)
                arc(canvas, 15f, 14f, 22f, 22f, 180f, 110f)
            }
            "trash" -> { // lucide trash-2
                line(canvas, 3f, 6f, 21f, 6f)
                path(canvas, listOf(6f to 6f, 7f to 21f, 17f to 21f, 18f to 6f))
                line(canvas, 9f, 6f, 10f, 3f); line(canvas, 15f, 6f, 14f, 3f); line(canvas, 10f, 3f, 14f, 3f)
                line(canvas, 10f, 11f, 10f, 17f); line(canvas, 14f, 11f, 14f, 17f)
            }
            "terminal" -> { // lucide terminal
                rect(canvas, 3f, 4f, 21f, 20f)
                path(canvas, listOf(7f to 9f, 11f to 12f, 7f to 15f))
                line(canvas, 13f, 15f, 17f, 15f)
            }
            "check" -> path(canvas, listOf(4f to 12.5f, 9.5f to 18f, 20f to 6f))
            "x" -> {
                line(canvas, 5f, 5f, 19f, 19f)
                line(canvas, 19f, 5f, 5f, 19f)
            }
            "alert" -> { // lucide triangle-alert
                path(canvas, listOf(12f to 3.5f, 22f to 20f, 2f to 20f), close = true)
                line(canvas, 12f, 10f, 12f, 14.5f)
                circle(canvas, 12f, 17.3f, 1.2f, fill = true)
            }
            "play" -> path(canvas, listOf(7f to 4f, 20f to 12f, 7f to 20f), close = true, fill = true)
            "wave" -> { // audio waveform bars
                val heights = listOf(6f, 12f, 18f, 10f, 15f, 7f)
                heights.forEachIndexed { i, h ->
                    val x = 3.5f + i * 3.4f
                    line(canvas, x, 12f - h / 2, x, 12f + h / 2)
                }
            }
            "wifi-off" -> {
                arc(canvas, 2f, 4f, 22f, 20f, 200f, 140f)
                arc(canvas, 6f, 8f, 18f, 18f, 200f, 140f)
                circle(canvas, 12f, 18.5f, 1.5f, fill = true)
                line(canvas, 3f, 3f, 21f, 21f)
            }
            "ghost" -> {
                path(
                    canvas,
                    listOf(12f to 3f, 19f to 7f, 19f to 20f, 15.5f to 17f, 12f to 20f, 8.5f to 17f, 5f to 20f, 5f to 7f),
                    close = true
                )
                circle(canvas, 9.3f, 11f, 1.3f, fill = true)
                circle(canvas, 14.7f, 11f, 1.3f, fill = true)
            }
            "key" -> { // lucide key-round
                circle(canvas, 8f, 15f, 5f)
                line(canvas, 11.5f, 11.5f, 20f, 3f)
                line(canvas, 16f, 7f, 19.5f, 10.5f)
                line(canvas, 13.5f, 9.5f, 16f, 12f)
            }
            "timer" -> { // lucide timer
                circle(canvas, 12f, 13.5f, 7.5f)
                line(canvas, 12f, 13.5f, 12f, 9.5f)
                line(canvas, 9f, 2.5f, 15f, 2.5f)
                line(canvas, 12f, 2.5f, 12f, 6f)
            }
            "chevron" -> path(canvas, listOf(8f to 4f, 16f to 12f, 8f to 20f))
            "plus" -> {
                line(canvas, 12f, 4f, 12f, 20f)
                line(canvas, 4f, 12f, 20f, 12f)
            }
            "signal" -> { // broadcast arcs
                arc(canvas, 3f, 3f, 21f, 21f, 115f, 50f)
                arc(canvas, 3f, 3f, 21f, 21f, -25f, 50f)
                arc(canvas, 7f, 7f, 17f, 17f, 115f, 50f)
                arc(canvas, 7f, 7f, 17f, 17f, -25f, 50f)
                circle(canvas, 12f, 12f, 1.8f, fill = true)
            }
            else -> circle(canvas, 12f, 12f, 8f)
        }
        // keep compiler happy about unused trig imports in future icons
        @Suppress("UNUSED_EXPRESSION") cos(0.0) + sin(0.0)
    }
}
