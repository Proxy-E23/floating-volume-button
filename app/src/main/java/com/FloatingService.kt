package com.floatingvolumebutton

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
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * Shows a discreet floating button. Tapping it reveals "+" and "-"
 * buttons that raise or lower the media volume. The button can be dragged.
 */
class FloatingService : Service() {

    companion object {
        var isRunning = false
    }

    private lateinit var windowManager: WindowManager
    private lateinit var audioManager: AudioManager
    private lateinit var layoutParams: WindowManager.LayoutParams
    private lateinit var plusButton: TextView
    private lateinit var mainButton: TextView
    private lateinit var minusButton: TextView
    private var container: LinearLayout? = null

    private val handler = Handler(Looper.getMainLooper())
    private val autoCollapse = Runnable { showOptions(false) }

    // Height of one button plus its margin, used to keep the main button in place
    private var step = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (container == null) {
            startInForeground()
            createButton()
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

    private fun createButton() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val density = resources.displayMetrics.density
        step = (44 * density).toInt()

        fun roundButton(label: String): TextView = TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC37474F.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                (40 * density).toInt(),
                (40 * density).toInt()
            ).apply {
                topMargin = (4 * density).toInt()
            }
        }

        plusButton = roundButton("+").apply { visibility = View.GONE }
        mainButton = roundButton("♪").apply { alpha = 0.55f }
        minusButton = roundButton("−").apply { visibility = View.GONE }

        plusButton.setOnClickListener { changeVolume(AudioManager.ADJUST_RAISE) }
        minusButton.setOnClickListener { changeVolume(AudioManager.ADJUST_LOWER) }

        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(plusButton)
            addView(mainButton)
            addView(minusButton)
        }

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16 * density).toInt()
            y = (300 * density).toInt()
        }

        // Tap to open or close the options; drag to move the button
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        mainButton.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = layoutParams.x
                    startY = layoutParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    if (moved) {
                        layoutParams.x = startX + dx
                        layoutParams.y = startY + dy
                        windowManager.updateViewLayout(container, layoutParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) showOptions(plusButton.visibility != View.VISIBLE)
                    true
                }
                else -> false
            }
        }

        windowManager.addView(container, layoutParams)
    }

    private fun changeVolume(direction: Int) {
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            direction,
            AudioManager.FLAG_SHOW_UI
        )
        // Restart the countdown so the options stay open while in use
        handler.removeCallbacks(autoCollapse)
        handler.postDelayed(autoCollapse, 3000)
    }

    private fun showOptions(show: Boolean) {
        val alreadyVisible = plusButton.visibility == View.VISIBLE
        if (show == alreadyVisible) return

        val visibility = if (show) View.VISIBLE else View.GONE
        plusButton.visibility = visibility
        minusButton.visibility = visibility
        mainButton.alpha = if (show) 0.9f else 0.55f

        // Keep the main button in the same place when "+" appears above it
        layoutParams.y += if (show) -step else step
        windowManager.updateViewLayout(container, layoutParams)

        handler.removeCallbacks(autoCollapse)
        // Collapse automatically after 3 seconds without use
        if (show) handler.postDelayed(autoCollapse, 3000)
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoCollapse)
        container?.let { windowManager.removeView(it) }
        container = null
        isRunning = false
        super.onDestroy()
    }
}
