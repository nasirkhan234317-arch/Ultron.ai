package com.ultron.ai.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.ultron.ai.model.AvatarStyle
import com.ultron.ai.model.AvatarTheme
import com.ultron.ai.model.UltronState
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Animated 60fps Futuristic Ultron AI Avatar & HUD Visualizer.
 * Supports 3 holographic styles (Cyber Ultron Head with lip-syncing jaw & blinking visor eyes,
 * Arc Reactor Core, and Tactical Visor HUD) + 4 selectable neon themes + live 16-bar audio equalizer.
 */
class UltronOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var currentState: UltronState = UltronState.IDLE
    private var avatarStyle: AvatarStyle = AvatarStyle.CYBER_HEAD
    private var avatarTheme: AvatarTheme = AvatarTheme.CRIMSON
    private var rmsLevel: Float = 0f
    private var phase: Float = 0f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val arcBounds = RectF()
    private val headPath = Path()
    private val leftEyePath = Path()
    private val rightEyePath = Path()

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

    fun setAvatarConfig(style: AvatarStyle, theme: AvatarTheme) {
        avatarStyle = style
        avatarTheme = theme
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
        val maxR = min(cx, cy) * 0.94f
        if (maxR <= 6f) return

        val themePrimary = Color.parseColor(avatarTheme.primaryHex)
        val themeAccent = Color.parseColor(avatarTheme.accentHex)

        val (primaryColor, accentColor, speedMult) = when (currentState) {
            UltronState.LISTENING -> Triple(Color.parseColor("#00E5FF"), themePrimary, 2.3f)
            UltronState.THINKING -> Triple(Color.parseColor("#FFB300"), themePrimary, 3.1f)
            UltronState.EXECUTING -> Triple(themePrimary, Color.parseColor("#FF6E40"), 3.5f)
            UltronState.SPEAKING -> Triple(themePrimary, Color.WHITE, 2.0f)
            UltronState.WAKE_LISTENING -> Triple(themePrimary, Color.parseColor("#00E5FF"), 1.2f)
            UltronState.ERROR -> Triple(Color.parseColor("#FF5252"), Color.parseColor("#7A0B1B"), 0.8f)
            UltronState.IDLE -> Triple(themePrimary, themeAccent, 0.85f)
        }

        val pulse = 0.5f + 0.5f * sin(Math.toRadians(phase * 2.0)).toFloat()
        val energy = when (currentState) {
            UltronState.LISTENING -> (0.25f + rmsLevel * 0.75f).coerceIn(0.1f, 1f)
            UltronState.SPEAKING -> (0.35f + 0.55f * abs(sin(Math.toRadians(phase * 7.0))).toFloat())
            UltronState.THINKING, UltronState.EXECUTING -> 0.45f + 0.25f * pulse
            else -> 0.15f + 0.12f * pulse
        }

        // 1. Ambient Holographic Glow
        glowPaint.shader = RadialGradient(
            cx, cy, maxR,
            intArrayOf(
                Color.argb(130, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)),
                Color.argb(38, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.12f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, maxR, glowPaint)

        // 2. Circular 16-Bar Voice Equalizer Halo (active in large avatar mode)
        if (maxR >= 44f) {
            drawEqualizerHalo(canvas, cx, cy, maxR * 0.88f, primaryColor, accentColor, energy)
        }

        // 3. Rotating Outer Cyber HUD Ring
        val outerR = maxR * 0.80f
        arcBounds.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        ringPaint.strokeWidth = maxR * 0.045f
        ringPaint.color = primaryColor
        val outerAngle = (phase * speedMult) % 360f
        for (i in 0 until 3) {
            canvas.drawArc(arcBounds, outerAngle + i * 120f, 76f, false, ringPaint)
        }

        // 4. Inner Avatar Centerpiece based on user-selected style
        when (avatarStyle) {
            AvatarStyle.CYBER_HEAD -> drawCyberUltronHead(canvas, cx, cy, maxR * 0.64f, primaryColor, accentColor, energy)
            AvatarStyle.ARC_REACTOR -> drawArcReactorCore(canvas, cx, cy, maxR * 0.64f, primaryColor, accentColor, energy, speedMult)
            AvatarStyle.HOLOGRAM_VISOR -> drawHologramVisor(canvas, cx, cy, maxR * 0.64f, primaryColor, accentColor, energy)
        }
    }

    private fun drawEqualizerHalo(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        primaryColor: Int,
        accentColor: Int,
        energy: Float
    ) {
        val barCount = 24
        strokePaint.strokeWidth = (radius * 0.036f).coerceAtLeast(2f)
        for (i in 0 until barCount) {
            val angleDeg = i * (360f / barCount) + phase * 0.35f
            val rad = Math.toRadians(angleDeg.toDouble())
            val wave = abs(sin(Math.toRadians((i * 37.0) + phase * 4.0))).toFloat()
            val barLen = radius * (0.04f + energy * 0.14f * wave)
            val startR = radius - barLen * 0.25f
            val endR = radius + barLen
            strokePaint.color = if (i % 2 == 0) primaryColor else accentColor
            strokePaint.alpha = (110 + (energy * 145).toInt()).coerceIn(90, 255)
            canvas.drawLine(
                cx + cos(rad).toFloat() * startR,
                cy + sin(rad).toFloat() * startR,
                cx + cos(rad).toFloat() * endR,
                cy + sin(rad).toFloat() * endR,
                strokePaint
            )
        }
        strokePaint.alpha = 255
    }

    /**
     * Draws Ultron's iconic angular cybernetic head with blinking glowing eyes,
     * brow plating, tactical cheek vents, and live lip-syncing voice mouth bars.
     */
    private fun drawCyberUltronHead(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        primaryColor: Int,
        accentColor: Int,
        energy: Float
    ) {
        // Dark metallic obsidian helmet base
        headPath.reset()
        headPath.moveTo(cx, cy - r * 0.95f)
        headPath.lineTo(cx + r * 0.68f, cy - r * 0.62f)
        headPath.lineTo(cx + r * 0.78f, cy - r * 0.02f)
        headPath.lineTo(cx + r * 0.56f, cy + r * 0.58f)
        headPath.lineTo(cx + r * 0.24f, cy + r * 0.92f)
        headPath.lineTo(cx - r * 0.24f, cy + r * 0.92f)
        headPath.lineTo(cx - r * 0.56f, cy + r * 0.58f)
        headPath.lineTo(cx - r * 0.78f, cy - r * 0.02f)
        headPath.lineTo(cx - r * 0.68f, cy - r * 0.62f)
        headPath.close()

        fillPaint.color = Color.parseColor("#111524")
        canvas.drawPath(headPath, fillPaint)

        strokePaint.strokeWidth = (r * 0.055f).coerceAtLeast(2f)
        strokePaint.color = primaryColor
        canvas.drawPath(headPath, strokePaint)

        // Forehead cyber crest lines
        strokePaint.strokeWidth = (r * 0.032f).coerceAtLeast(1.5f)
        strokePaint.color = accentColor
        strokePaint.alpha = 180
        canvas.drawLine(cx, cy - r * 0.92f, cx, cy - r * 0.34f, strokePaint)
        canvas.drawLine(cx - r * 0.36f, cy - r * 0.68f, cx - r * 0.20f, cy - r * 0.32f, strokePaint)
        canvas.drawLine(cx + r * 0.36f, cy - r * 0.68f, cx + r * 0.20f, cy - r * 0.32f, strokePaint)
        strokePaint.alpha = 255

        // Natural occasional visor blink in IDLE
        val blinkPhase = (phase % 360f)
        val eyeHeightScale = if (currentState == UltronState.IDLE && blinkPhase in 176f..184f) 0.18f else 1.0f

        // Glowing Ultron Visor Eyes
        val eyeY = cy - r * 0.14f
        val eyeH = r * 0.15f * eyeHeightScale
        leftEyePath.reset()
        leftEyePath.moveTo(cx - r * 0.54f, eyeY - eyeH * 0.9f)
        leftEyePath.lineTo(cx - r * 0.12f, eyeY + eyeH * 0.1f)
        leftEyePath.lineTo(cx - r * 0.18f, eyeY + eyeH * 1.15f)
        leftEyePath.lineTo(cx - r * 0.50f, eyeY + eyeH * 0.55f)
        leftEyePath.close()

        rightEyePath.reset()
        rightEyePath.moveTo(cx + r * 0.54f, eyeY - eyeH * 0.9f)
        rightEyePath.lineTo(cx + r * 0.12f, eyeY + eyeH * 0.1f)
        rightEyePath.lineTo(cx + r * 0.18f, eyeY + eyeH * 1.15f)
        rightEyePath.lineTo(cx + r * 0.50f, eyeY + eyeH * 0.55f)
        rightEyePath.close()

        fillPaint.color = primaryColor
        canvas.drawPath(leftEyePath, fillPaint)
        canvas.drawPath(rightEyePath, fillPaint)

        // Bright white plasma pupils inside eyes
        fillPaint.color = Color.WHITE
        fillPaint.alpha = (170 + (energy * 85).toInt()).coerceIn(150, 255)
        canvas.drawCircle(cx - r * 0.31f, eyeY + eyeH * 0.22f, r * 0.055f * eyeHeightScale, fillPaint)
        canvas.drawCircle(cx + r * 0.31f, eyeY + eyeH * 0.22f, r * 0.055f * eyeHeightScale, fillPaint)
        fillPaint.alpha = 255

        // Animated Ultron Cyber Mouth / Lip-Sync Voice Bars
        val mouthY = cy + r * 0.44f
        val mouthBars = 5
        val spacing = r * 0.13f
        val startX = cx - ((mouthBars - 1) * spacing) / 2f
        strokePaint.strokeWidth = (r * 0.062f).coerceAtLeast(2.2f)
        for (i in 0 until mouthBars) {
            val x = startX + i * spacing
            val distFromCenter = 1f - abs(i - 2) * 0.25f
            val voiceMod = when (currentState) {
                UltronState.SPEAKING -> (0.35f + 0.65f * abs(sin(Math.toRadians(phase * 9.0 + i * 55.0))).toFloat())
                UltronState.LISTENING -> (0.25f + 0.75f * rmsLevel * abs(sin(Math.toRadians(phase * 6.0 + i * 40.0))).toFloat())
                UltronState.THINKING, UltronState.EXECUTING -> (0.3f + 0.4f * abs(sin(Math.toRadians(phase * 8.0 + i * 70.0))).toFloat())
                else -> 0.22f
            }
            val halfH = r * 0.19f * distFromCenter * voiceMod
            strokePaint.color = if (i == 2) Color.WHITE else primaryColor
            canvas.drawLine(x, mouthY - halfH, x, mouthY + halfH, strokePaint)
        }
    }

    private fun drawArcReactorCore(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        primaryColor: Int,
        accentColor: Int,
        energy: Float,
        speedMult: Float
    ) {
        arcBounds.set(cx - r, cy - r, cx + r, cy + r)
        ringPaint.strokeWidth = r * 0.08f
        ringPaint.color = accentColor
        val innerAngle = (360f - (phase * speedMult * 1.5f) % 360f)
        for (i in 0 until 4) {
            canvas.drawArc(arcBounds, innerAngle + i * 90f, 52f, false, ringPaint)
        }

        val coreR = r * (0.58f + energy * 0.18f)
        fillPaint.color = Color.parseColor("#140914")
        canvas.drawCircle(cx, cy, coreR * 1.1f, fillPaint)
        fillPaint.color = primaryColor
        canvas.drawCircle(cx, cy, coreR * 0.72f, fillPaint)
        fillPaint.color = Color.WHITE
        canvas.drawCircle(cx, cy, coreR * 0.30f, fillPaint)
    }

    private fun drawHologramVisor(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        primaryColor: Int,
        accentColor: Int,
        energy: Float
    ) {
        // Dark holographic circle backing
        fillPaint.color = Color.parseColor("#111524")
        canvas.drawCircle(cx, cy, r * 0.92f, fillPaint)
        strokePaint.strokeWidth = (r * 0.05f).coerceAtLeast(2f)
        strokePaint.color = primaryColor
        canvas.drawCircle(cx, cy, r * 0.92f, strokePaint)

        // Dynamic scanning wave across visor
        val bars = 9
        val totalW = r * 1.25f
        val step = totalW / (bars - 1)
        val x0 = cx - totalW / 2f
        strokePaint.strokeWidth = (r * 0.08f).coerceAtLeast(2.5f)
        for (i in 0 until bars) {
            val wave = abs(sin(Math.toRadians(phase * 7.5 + i * 42.0))).toFloat()
            val h = r * (0.12f + 0.48f * energy * wave)
            strokePaint.color = if (i % 3 == 0) accentColor else primaryColor
            canvas.drawLine(x0 + i * step, cy - h, x0 + i * step, cy + h, strokePaint)
        }
    }
}
