package com.floatingvolumebutton

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast

/**
 * Activity with no UI: opening the app turns the floating button on or off.
 */
class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // If the button is already running, opening the app turns it off
        if (FloatingService.isRunning) {
            stopService(Intent(this, FloatingService::class.java))
            Toast.makeText(this, R.string.toast_disabled, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // The "Display over other apps" permission is required
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.toast_permission, Toast.LENGTH_LONG).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            finish()
            return
        }

        startForegroundService(Intent(this, FloatingService::class.java))
        Toast.makeText(this, R.string.toast_enabled, Toast.LENGTH_SHORT).show()
        finish()
    }
}
