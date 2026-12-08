package io.github.irulune.windroid.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import io.github.irulune.windroid.core.input.InputDispatcher
import io.github.irulune.windroid.core.input.InputSettings
import kotlin.math.abs

/**
 * Optional WindowManager system-overlay ball used only when the user grants
 * SYSTEM_ALERT_WINDOW and enables system overlay mode. Cleans up safely on stop/destroy.
 */
class SystemOverlayBallController(
    private val context: Context,
    private val dispatcher: InputDispatcher,
    private val onTapBall: () -> Unit,
    private val onPersistSettings: (InputSettings) -> Unit,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private var ballView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    fun sync(shouldShowSystemOverlay: Boolean, settings: InputSettings, minimizedCount: Int = 0) {
        val allowed = Settings.canDrawOverlays(context)
        if (!shouldShowSystemOverlay || !allowed || windowManager == null) {
            hide()
            return
        }
        val existing = ballView
        if (existing == null) {
            show(settings, minimizedCount)
        } else {
            updateAppearance(existing, settings, minimizedCount)
        }
    }

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun show(settings: InputSettings, minimizedCount: Int) {
        val wm = windowManager ?: return
        val density = context.resources.displayMetrics.density
        val sizePx = (settings.ballSizeDp * density).toInt()
        val displayW = context.resources.displayMetrics.widthPixels
        val displayH = context.resources.displayMetrics.heightPixels

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((displayW - sizePx) * settings.ballXFraction).toInt().coerceAtLeast(0)
            y = ((displayH - sizePx) * settings.ballYFraction).toInt().coerceAtLeast(0)
        }

        val view = TextView(context).apply {
            text = if (minimizedCount > 0) "ASW $minimizedCount" else "ASW"
            gravity = Gravity.CENTER
            textSize = 10f
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF0A0D10.toInt())
                setStroke(
                    (1.75f * density).toInt(),
                    if (minimizedCount > 0) 0xFFFEBC2E.toInt() else 0xB8FFFFFF.toInt(),
                )
            }
            alpha = settings.ballOpacity
        }

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var startX = 0
        var startY = 0
        var touchDownRawX = 0f
        var touchDownRawY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchDownRawX = event.rawX
                    touchDownRawY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchDownRawX
                    val dy = event.rawY - touchDownRawY
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) moved = true
                    if (moved) {
                        params.x = (startX + dx.toInt()).coerceIn(0, (displayW - params.width).coerceAtLeast(0))
                        params.y = (startY + dy.toInt()).coerceIn(0, (displayH - params.height).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(view, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        onTapBall()
                    } else {
                        val maxX = (displayW - params.width).coerceAtLeast(1).toFloat()
                        val maxY = (displayH - params.height).coerceAtLeast(1).toFloat()
                        dispatcher.updateSettings {
                            it.copy(
                                ballXFraction = (params.x / maxX).coerceIn(0f, 1f),
                                ballYFraction = (params.y / maxY).coerceIn(0f, 1f),
                            )
                        }
                        onPersistSettings(dispatcher.settings.value)
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            wm.addView(view, params)
            ballView = view
            layoutParams = params
        }
    }

    @SuppressLint("SetTextI18n")
    private fun updateAppearance(view: TextView, settings: InputSettings, minimizedCount: Int) {
        val wm = windowManager ?: return
        val params = layoutParams ?: return
        val density = context.resources.displayMetrics.density
        val sizePx = (settings.ballSizeDp * density).toInt()
        params.width = sizePx
        params.height = sizePx
        view.alpha = settings.ballOpacity
        view.text = if (minimizedCount > 0) "ASW $minimizedCount" else "ASW"
        (view.background as? GradientDrawable)?.setStroke(
            (1.75f * density).toInt(),
            if (minimizedCount > 0) 0xFFFEBC2E.toInt() else 0xB8FFFFFF.toInt(),
        )
        runCatching { wm.updateViewLayout(view, params) }
    }

    fun hide() {
        val view = ballView ?: return
        ballView = null
        layoutParams = null
        runCatching { windowManager?.removeView(view) }
    }
}
