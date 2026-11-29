package com.floatingvolumebutton

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import kotlin.math.abs

/**
 * Shows a discreet floating button. Tapping it makes "+" and "-" slide out
 * from it to raise or lower the media volume. Holding "+" or "-" repeats.
 *
 * The options adapt to where the button is on the screen:
 * - Normal position: "+" above and "-" below (vertical).
 * - Top or bottom edge (not a corner): a horizontal row "-  main  +".
 * - Corner: vertical, but the main button steps aside so everything fits.
 *   The main button returns to its place when the options close.
 *
 * "+" and "-" live in their own small overlay windows that are added and
 * removed around the main button, so the main button never jumps.
 */
class FloatingService : Service() {

    companion object {
        var isRunning = false

        private const val ACTION_STOP = "com.floatingvolumebutton.STOP"
        private const val CHANNEL_ID = "volume_button_v3"
        private val OLD_CHANNEL_IDS = listOf("volume_button", "volume_button_v2")
        private const val PREFS_NAME = "position"
        private const val PREF_X = "x"
        private const val PREF_Y = "y"

        private val COLOR_IDLE = 0xCC37474F.toInt()
        private val COLOR_ACTIVE = 0xFF1E88E5.toInt()
        private const val ALPHA_IDLE = 0.55f
        private const val ALPHA_ACTIVE = 0.95f
        private const val AUTO_COLLAPSE_MS = 3000L
        private const val REPEAT_DELAY_MS = 400L
        private const val REPEAT_INTERVAL_MS = 100L
    }

    /**
     * Position of each button relative to the "home" spot of the main button
     * (the place where the user left it), in pixels.
     */
    private class Placement(
        val mainX: Int, val mainY: Int,
        val plusX: Int, val plusY: Int,
        val minusX: Int, val minusY: Int
    )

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
    private var mainMoveAnimator: ValueAnimator? = null

    // Where the user left the main button (it may step aside while expanded)
    private var homeX = 0
    private var homeY = 0

    // Where "+" and "-" start when they slide out (hidden next to the main button)
    private var plusHidden = Pair(0f, 0f)
    private var minusHidden = Pair(0f, 0f)

    // Button size and distance between button centers, in pixels
    private var buttonSize = 0
    private var step = 0

    private val prefs by lazy { getSharedPreferences(PREFS_NAME, MODE_PRIVATE) }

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
        // The Stop button of the notification
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!created) {
            startInForeground()
            createButtons()
            created = true
            isRunning = true
        }
        return START_STICKY
    }

    private fun startInForeground() {
        val notificationManager = getSystemService(NotificationManager::class.java)
        OLD_CHANNEL_IDS.forEach { notificationManager.deleteNotificationChannel(it) }
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_MIN
            )
        )

        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, FloatingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_stat_volume),
            getString(R.string.notification_stop),
            stopIntent
        ).build()

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_stat_volume)
            .addAction(stopAction)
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

        homeX = (16 * density).toInt()
        homeY = (300 * density).toInt()
        restorePosition()
        mainParams = overlayParams(homeX, homeY)
        plusParams = overlayParams(0, 0)
        minusParams = overlayParams(0, 0)

        // Tap to open or close the options; drag to move the button
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        var maxX = 0
        var maxY = 0
        mainView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    // Limits of the visible area, so the button never "drifts" past an edge
                    val area = usableArea()
                    maxX = maxOf(0, area.width() - buttonSize)
                    maxY = maxOf(0, area.height() - buttonSize)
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
                        // Dragging closes the options; the button keeps where it is
                        if (!moved) collapse(animated = false, restoreHome = false)
                        moved = true
                    }
                    if (moved) {
                        mainParams.x = (startX + dx).coerceIn(0, maxX)
                        mainParams.y = (startY + dy).coerceIn(0, maxY)
                        homeX = mainParams.x
                        homeY = mainParams.y
                        windowManager.updateViewLayout(mainView, mainParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        savePosition()
                    } else {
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
     * Saves where the user left the button. It is stored as a fraction of the
     * visible area, so it still makes sense if the screen size changes.
     */
    private fun savePosition() {
        val area = usableArea()
        val maxX = maxOf(1, area.width() - buttonSize)
        val maxY = maxOf(1, area.height() - buttonSize)
        prefs.edit()
            .putFloat(PREF_X, homeX.toFloat() / maxX)
            .putFloat(PREF_Y, homeY.toFloat() / maxY)
            .apply()
    }

    /** Puts the button back where the user left it last time, if there is a saved spot. */
    private fun restorePosition() {
        if (!prefs.contains(PREF_X) || !prefs.contains(PREF_Y)) return
        val area = usableArea()
        val maxX = maxOf(0, area.width() - buttonSize)
        val maxY = maxOf(0, area.height() - buttonSize)
        homeX = (prefs.getFloat(PREF_X, 0f).coerceIn(0f, 1f) * maxX).toInt()
        homeY = (prefs.getFloat(PREF_Y, 0f).coerceIn(0f, 1f) * maxY).toInt()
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

    /** Smoothly moves the main button window to (x, y). */
    private fun moveMainTo(x: Int, y: Int, animated: Boolean) {
        mainMoveAnimator?.cancel()
        if (x == mainParams.x && y == mainParams.y) return
        if (!animated) {
            mainParams.x = x
            mainParams.y = y
            windowManager.updateViewLayout(mainView, mainParams)
            return
        }
        val fromX = mainParams.x
        val fromY = mainParams.y
        mainMoveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                val t = animator.animatedValue as Float
                mainParams.x = (fromX + (x - fromX) * t).toInt()
                mainParams.y = (fromY + (y - fromY) * t).toInt()
                windowManager.updateViewLayout(mainView, mainParams)
            }
            start()
        }
    }

    /** Screen area not covered by system bars or the camera cutout. */
    private fun usableArea(): Rect {
        val area: Rect
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val bounds = metrics.bounds
            area = Rect(
                bounds.left + insets.left,
                bounds.top + insets.top,
                bounds.right - insets.right,
                bounds.bottom - insets.bottom
            )
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            area = Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
        // Make sure the status bar is always excluded
        val statusBarId = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (statusBarId > 0) {
            area.top = maxOf(area.top, resources.getDimensionPixelSize(statusBarId))
        }
        return area
    }

    /** Decides where "+" and "-" go depending on how close the button is to the edges. */
    private fun computePlacement(): Placement {
        val area = usableArea()
        val location = IntArray(2)
        mainView.getLocationOnScreen(location)
        // Screen position of the home spot (the button may still be moving back to it)
        val x = location[0] + (homeX - mainParams.x)
        val y = location[1] + (homeY - mainParams.y)

        val nearTop = y - area.top < step
        val nearBottom = area.bottom - (y + buttonSize) < step
        val nearLeft = x - area.left < step
        val nearRight = area.right - (x + buttonSize) < step
        val onTopOrBottomEdge = nearTop || nearBottom
        val onSideEdge = nearLeft || nearRight

        return when {
            // Corner: vertical; the main button steps aside, the button that would
            // fall outside the screen takes its place
            onTopOrBottomEdge && onSideEdge ->
                if (nearTop) {
                    Placement(0, step, 0, 0, 0, 2 * step)
                } else {
                    Placement(0, -step, 0, -2 * step, 0, 0)
                }
            // Top or bottom edge: horizontal row along the edge
            onTopOrBottomEdge -> Placement(0, 0, step, 0, -step, 0)
            // Anywhere else: vertical
            else -> Placement(0, 0, 0, -step, 0, step)
        }
    }

    /** Where a button starts when it slides out: hidden next to the main button. */
    private fun hiddenOffset(relativeX: Int, relativeY: Int): Pair<Float, Float> {
        val size = buttonSize.toFloat()
        return when {
            relativeY < 0 -> Pair(0f, size)
            relativeY > 0 -> Pair(0f, -size)
            relativeX < 0 -> Pair(size, 0f)
            else -> Pair(-size, 0f)
        }
    }

    /**
     * Keeps the home spot inside the visible area (for example after rotating the
     * screen), so the layout is always calculated from where the button really is.
     */
    private fun clampHome() {
        val area = usableArea()
        val x = homeX.coerceIn(0, maxOf(0, area.width() - buttonSize))
        val y = homeY.coerceIn(0, maxOf(0, area.height() - buttonSize))
        if (x != homeX || y != homeY) {
            homeX = x
            homeY = y
            moveMainTo(x, y, animated = false)
        }
    }

    private fun expand() {
        if (expanded) return
        expanded = true
        clampHome()

        showVolumeLevel()
        setMainStyle(COLOR_ACTIVE, ALPHA_ACTIVE)

        val placement = computePlacement()
        moveMainTo(homeX + placement.mainX, homeY + placement.mainY, animated = true)

        plusParams.x = homeX + placement.plusX
        plusParams.y = homeY + placement.plusY
        minusParams.x = homeX + placement.minusX
        minusParams.y = homeY + placement.minusY
        plusHidden = hiddenOffset(
            placement.plusX - placement.mainX,
            placement.plusY - placement.mainY
        )
        minusHidden = hiddenOffset(
            placement.minusX - placement.mainX,
            placement.minusY - placement.mainY
        )

        // Each button starts hidden at the edge next to the main button
        // (the window clips it) and slides out to its place
        if (plusAttached) {
            windowManager.updateViewLayout(plusView, plusParams)
        } else {
            plusView.translationX = plusHidden.first
            plusView.translationY = plusHidden.second
            plusView.alpha = 0f
            windowManager.addView(plusView, plusParams)
            plusAttached = true
        }
        if (minusAttached) {
            windowManager.updateViewLayout(minusView, minusParams)
        } else {
            minusView.translationX = minusHidden.first
            minusView.translationY = minusHidden.second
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
            .translationX(0f)
            .translationY(0f)
            .alpha(1f)
            .setDuration(180)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    /**
     * Closes the options. When [restoreHome] is true the main button goes back
     * to the spot where the user left it (it may have stepped aside in a corner).
     */
    private fun collapse(animated: Boolean = true, restoreHome: Boolean = true) {
        if (!expanded) return
        expanded = false
        handler.removeCallbacks(autoCollapse)
        stopRepeat()

        mainView.textSize = 20f
        mainView.text = "♪"
        setMainStyle(COLOR_IDLE, ALPHA_IDLE)

        if (restoreHome) {
            moveMainTo(homeX, homeY, animated)
        } else {
            mainMoveAnimator?.cancel()
        }

        if (!animated) {
            detachPlus()
            detachMinus()
            return
        }
        plusView.animate()
            .translationX(plusHidden.first)
            .translationY(plusHidden.second)
            .alpha(0f)
            .setDuration(150)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction { if (!expanded) detachPlus() }
            .start()
        minusView.animate()
            .translationX(minusHidden.first)
            .translationY(minusHidden.second)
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
        mainMoveAnimator?.cancel()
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
