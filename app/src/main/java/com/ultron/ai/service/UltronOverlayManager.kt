package com.ultron.ai.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.ultron.ai.R
import com.ultron.ai.model.AvatarStyle
import com.ultron.ai.model.AvatarTheme
import com.ultron.ai.model.UltronState
import com.ultron.ai.ui.UltronOrbView
import kotlin.math.abs

/**
 * Manages the floating Ultron HUD Orb overlay across all Android apps.
 * Tap orb -> start voice command immediately.
 * Drag orb -> reposition anywhere on screen.
 * Expanded pill -> displays live speech transcript, active step, and emergency STOP button.
 */
class UltronOverlayManager(
    private val context: Context,
    private val onOrbTapped: () -> Unit,
    private val onStopTapped: () -> Unit
) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: View? = null
    private var hudOrb: UltronOrbView? = null
    private var expandedPanel: LinearLayout? = null
    private var tvHudState: TextView? = null
    private var tvHudMessage: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    fun isShowing(): Boolean = rootView != null

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    fun show(): Boolean {
        if (rootView != null) return true
        if (!Settings.canDrawOverlays(context)) return false

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 260
        }

        val view = LayoutInflater.from(context).inflate(R.layout.overlay_ultron_hud, null)
        val orb = view.findViewById<UltronOrbView>(R.id.hudOrb)
        val panel = view.findViewById<LinearLayout>(R.id.hudExpandedPanel)
        val stateTv = view.findViewById<TextView>(R.id.tvHudState)
        val msgTv = view.findViewById<TextView>(R.id.tvHudMessage)
        val stopBtn = view.findViewById<ImageButton>(R.id.btnHudStop)

        stopBtn.setOnClickListener { onStopTapped() }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        orb.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                        params.x = initialX + dx
                        params.y = initialY + dy
                        try {
                            windowManager.updateViewLayout(view, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        onOrbTapped()
                    }
                    true
                }
                else -> false
            }
        }

        return try {
            windowManager.addView(view, params)
            rootView = view
            hudOrb = orb
            expandedPanel = panel
            tvHudState = stateTv
            tvHudMessage = msgTv
            layoutParams = params
            true
        } catch (_: Exception) {
            false
        }
    }

    fun hide() {
        val view = rootView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
        rootView = null
        hudOrb = null
        expandedPanel = null
        tvHudState = null
        tvHudMessage = null
        layoutParams = null
    }

    fun updateState(state: UltronState, message: String) {
        hudOrb?.setUltronState(state)
        val showPill = state == UltronState.LISTENING ||
            state == UltronState.THINKING ||
            state == UltronState.EXECUTING ||
            state == UltronState.SPEAKING ||
            state == UltronState.ERROR

        expandedPanel?.visibility = if (showPill) View.VISIBLE else View.GONE
        tvHudState?.text = when (state) {
            UltronState.LISTENING -> "ULTRON LISTENING"
            UltronState.THINKING -> "ULTRON THINKING"
            UltronState.EXECUTING -> "ULTRON EXECUTING"
            UltronState.SPEAKING -> "ULTRON SPEAKING"
            UltronState.ERROR -> "ULTRON ALERT"
            UltronState.WAKE_LISTENING -> "HEY ULTRON READY"
            UltronState.IDLE -> "ULTRON STANDBY"
        }
        tvHudMessage?.text = message
    }

    fun updateRms(rms: Float) {
        hudOrb?.setAudioRms(rms)
    }

    fun updateAvatarStyle(style: AvatarStyle, theme: AvatarTheme) {
        hudOrb?.setAvatarConfig(style, theme)
    }
}
