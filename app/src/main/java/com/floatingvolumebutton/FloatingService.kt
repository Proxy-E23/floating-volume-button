package com.floatingvolumebutton

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import kotlin.math.abs

/**
 * Shows a discreet floating button. Tapping it makes "+" and "-" slide out
 * from it (one up, one down) to raise or lower the media volume.
 *
 * The main button never moves when the options open: "+" and "-" live in their
 * own small overlay windows that are added and removed around it. The main
 * button only changes color and shows the current volume level while open.
 */
class FloatingService : Service() {

    companion object {
        var isRunning = false

        private val COLOR_IDLE = 0xCC37474F.toInt()
        private val COLOR_ACTIVE = 0xFF1E88E5.toInt()
        private const val ALPHA_IDLE = 0.55f
        private const val ALPHA_ACTIVE = 0.95f
        private const val AUTO_COLLAPSE_MS = 3000L
        private const val REPEAT_DELAY_MS = 400L
        private const val REPEAT_INTERVAL_MS = 100L
    }

    private lateinit var windowManager: WindowManager
    private lateinit var audioManager: AudioManager

    private lateinit var mainView: TextView
    private lateinit var plusView: TextView
    private lateinit var minusView: TextView
    private lateinit var mainBackground: GradientDrawable
    private lateinit var mainParams: WindowManager.LayoutParams
    private lateinit var plusParams: WindowManager.LayoutParams
    private lateinit var minusParams: WindowManager.LayoutParams

    private var created = false
    private var expanded = false
    private var plusAttached = false
    private var minusAttached = false
    private var currentColor = COLOR_IDLE
    private var colorAnimator: ValueAnimator? = null

    // Button size and distance between button centers, in pixels
    private var buttonSize = 0
    private var step = 0

    private val handler = Handler(Looper.getMainLooper())
    private val autoCollapse = Runnable { collapse() }

    // Direction of the volume change repeated while a button is held down
    private var repeatDirection = 0
    private val repeatVolume = object : Runnable {
        override fun run() {
            changeVolume(repeatDirection)
            handler.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!created) {
            startInForeground()
            createButtons()
            created = true
            isRunning = true
        }
        return START_STICKY
    }

    private fun startInForeground() {
        val channelId = "volume_button"
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(
            NotificationChannel(
                channelId,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_MIN
            )
        )
        val notification = Notification.Builder(this, channelId)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
    }

    private fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun roundButton(label: String, sizeSp: Float, bg: GradientDrawable) =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = sizeSp
            gravity = Gravity.CENTER
            background = bg
        }

    private fun overlayParams(x: Int, y: Int) = WindowManager.LayoutParams(
        buttonSize,
        buttonSize,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        this.x = x
        this.y = y
    }

    private fun createButtons() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val density = resources.displayMetrics.density
        buttonSize = (40 * density).toInt()
        step = (44 * density).toInt()

        mainBackground = circle(COLOR_IDLE)
        mainView = roundButton("♪", 20f, mainBackground).apply { alpha = ALPHA_IDLE }
        plusView = roundButton("+", 20f, circle(COLOR_IDLE))
        minusView = roundButton("−", 20f, circle(COLOR_IDLE))

        holdToRepeat(plusView, AudioManager.ADJUST_RAISE)
        holdToRepeat(minusView, AudioManager.ADJUST_LOWER)

        mainParams = overlayParams((16 * density).toInt(), (300 * density).toInt())
        plusParams = overlayParams(0, 0)
        minusParams = overlayParams(0, 0)

        // Tap to open or close the options; drag to move the button
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        mainView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = mainParams.x
                    startY = mainParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        if (!moved) collapse(animated = false)
                        moved = true
                    }
                    if (moved) {
                        mainParams.x = startX + dx
                        mainParams.y = startY + dy
                        windowManager.updateViewLayout(mainView, mainParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (expanded) collapse() else expand()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(mainView, mainParams)
    }

    /**
     * Changes the volume once on press, then keeps changing it
     * while the button stays pressed.
     */
    private fun holdToRepeat(view: View, direction: Int) {
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).start()
                    repeatDirection = direction
                    changeVolume(direction)
                    handler.postDelayed(repeatVolume, REPEAT_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                    stopRepeat()
                    true
                }
                else -> true
            }
        }
    }

    private fun stopRepeat() {
        handler.removeCallbacks(repeatVolume)
    }

    private fun changeVolume(direction: Int) {
        // No system volume panel: the level is shown on the main button instead
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        showVolumeLevel()
        // Restart the countdown so the options stay open while in use
        handler.removeCallbacks(autoCollapse)
        handler.postDelayed(autoCollapse, AUTO_COLLAPSE_MS)
    }

    private fun showVolumeLevel() {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val percent = if (max > 0) current * 100 / max else 0
        mainView.textSize = 14f
        mainView.text = percent.toString()
    }

    private fun setMainStyle(color: Int, alpha: Float) {
        colorAnimator?.cancel()
        colorAnimator = ValueAnimator.ofArgb(currentColor, color).apply {
            duration = 150
            addUpdateListener { animator ->
                currentColor = animator.animatedValue as Int
                mainBackground.setColor(currentColor)
            }
            start()
        }
        mainView.animate().alpha(alpha).setDuration(150).start()
    }

    private fun expand() {
        if (expanded) return
        expanded = true

        showVolumeLevel()
        setMainStyle(COLOR_ACTIVE, ALPHA_ACTIVE)

        // "+" goes above the main button and "-" below it
        plusParams.x = mainParams.x
        plusParams.y = mainParams.y - step
        minusParams.x = mainParams.x
        minusParams.y = mainParams.y + step

        // Each button starts hidden at the edge next to the main button
        // (the window clips it) and slides out to its place
        if (plusAttached) {
            windowManager.updateViewLayout(plusView, plusParams)
        } else {
            plusView.translationY = buttonSize.toFloat()
            plusView.alpha = 0f
            windowManager.addView(plusView, plusParams)
            plusAttached = true
        }
        if (minusAttached) {
            windowManager.updateViewLayout(minusView, minusParams)
        } else {
            minusView.translationY = -buttonSize.toFloat()
            minusView.alpha = 0f
            windowManager.addView(minusView, minusParams)
            minusAttached = true
        }
        slideIn(plusView)
        slideIn(minusView)

        handler.removeCallbacks(autoCollapse)
        handler.postDelayed(autoCollapse, AUTO_COLLAPSE_MS)
    }

    private fun slideIn(view: View) {
        view.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(180)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun collapse(animated: Boolean = true) {
        if (!expanded) return
        expanded = false
        handler.removeCallbacks(autoCollapse)

        mainView.textSize = 20f
        mainView.text = "♪"
        setMainStyle(COLOR_IDLE, ALPHA_IDLE)

        if (!animated) {
            detachPlus()
            detachMinus()
            return
        }
        plusView.animate()
            .translationY(buttonSize.toFloat())
            .alpha(0f)
            .setDuration(150)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction { if (!expanded) detachPlus() }
            .start()
        minusView.animate()
            .translationY(-buttonSize.toFloat())
            .alpha(0f)
            .setDuration(150)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction { if (!expanded) detachMinus() }
            .start()
    }

    private fun detachPlus() {
        stopRepeat()
        plusView.animate().cancel()
        if (plusAttached) {
            windowManager.removeView(plusView)
            plusAttached = false
        }
    }

    private fun detachMinus() {
        stopRepeat()
        minusView.animate().cancel()
        if (minusAttached) {
            windowManager.removeView(minusView)
            minusAttached = false
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoCollapse)
        stopRepeat()
        colorAnimator?.cancel()
        if (created) {
            detachPlus()
            detachMinus()
            mainView.animate().cancel()
            windowManager.removeView(mainView)
        }
        created = false
        isRunning = false
        super.onDestroy()
    }
}
