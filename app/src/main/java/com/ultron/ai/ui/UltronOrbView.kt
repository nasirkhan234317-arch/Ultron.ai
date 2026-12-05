package com.ultron.ai.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.ultron.ai.model.UltronState
import kotlin.math.min
import kotlin.math.sin

/**
 * Custom 60fps Canvas view rendering Ultron's glowing crimson Arc-Reactor / HUD Core.
 * Reacts live to UltronState and microphone RMS audio amplitude.
 */
class UltronOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var currentState: UltronState = UltronState.IDLE
    private var rmsLevel: Float = 0f
    private var phase: Float = 0f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val arcBounds = RectF()

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 3200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    fun setUltronState(state: UltronState) {
        currentState = state
        invalidate()
    }

    fun setAudioRms(normalizedRms: Float) {
        rmsLevel = normalizedRms.coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(cx, cy) * 0.92f
        if (maxR <= 4f) return

        val (primaryColor, accentColor, speedMult) = when (currentState) {
            UltronState.LISTENING -> Triple(Color.parseColor("#00E5FF"), Color.parseColor("#FF1E38"), 2.2f)
            UltronState.THINKING -> Triple(Color.parseColor("#FFB300"), Color.parseColor("#FF1E38"), 3.0f)
            UltronState.EXECUTING -> Triple(Color.parseColor("#FF1E38"), Color.parseColor("#FF6E40"), 3.4f)
            UltronState.SPEAKING -> Triple(Color.parseColor("#FF4D6A"), Color.parseColor("#FFFFFF"), 1.8f)
            UltronState.WAKE_LISTENING -> Triple(Color.parseColor("#FF1E38"), Color.parseColor("#00E5FF"), 1.1f)
            UltronState.ERROR -> Triple(Color.parseColor("#FF5252"), Color.parseColor("#7A0B1B"), 0.8f)
            UltronState.IDLE -> Triple(Color.parseColor("#FF1E38"), Color.parseColor("#FF4D6A"), 0.85f)
        }

        val pulse = 0.5f + 0.5f * sin(Math.toRadians((phase * 2.0))).toFloat()
        val energyBoost = if (currentState == UltronState.LISTENING) rmsLevel * 0.18f else pulse * 0.06f

        // 1. Ambient Radial Plasma Glow
        glowPaint.shader = RadialGradient(
            cx, cy, maxR,
            intArrayOf(
                Color.argb(120, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)),
                Color.argb(35, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.15f, 0.6f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, maxR, glowPaint)

        // 2. Outer Segmented Rotating Cyber Ring
        val outerR = maxR * (0.82f + energyBoost * 0.35f)
        arcBounds.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        ringPaint.strokeWidth = maxR * 0.065f
        ringPaint.color = primaryColor
        val outerAngle = (phase * speedMult) % 360f
        for (i in 0 until 3) {
            canvas.drawArc(arcBounds, outerAngle + i * 120f, 74f, false, ringPaint)
        }

        // 3. Counter-Rotating Inner Tactical Ring
        val midR = maxR * 0.62f
        arcBounds.set(cx - midR, cy - midR, cx + midR, cy + midR)
        ringPaint.strokeWidth = maxR * 0.042f
        ringPaint.color = accentColor
        val innerAngle = (360f - (phase * speedMult * 1.4f) % 360f)
        for (i in 0 until 4) {
            canvas.drawArc(arcBounds, innerAngle + i * 90f, 48f, false, ringPaint)
        }

        // 4. Inner Solid Core Ring & Center Reactor Glow
        val coreR = maxR * (0.34f + energyBoost * 0.5f)
        corePaint.color = Color.parseColor("#14070D")
        canvas.drawCircle(cx, cy, coreR * 1.15f, corePaint)

        corePaint.color = primaryColor
        canvas.drawCircle(cx, cy, coreR * 0.72f, corePaint)

        corePaint.color = Color.WHITE
        canvas.drawCircle(cx, cy, coreR * 0.28f, corePaint)
    }
}
