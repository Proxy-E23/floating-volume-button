package com.floatingvolumebutton

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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

        // Android 13+: ask to show notifications so the Stop button is visible
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }

        startButton()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // The button works either way; without the permission there is just no Stop button
        startButton()
    }

    private fun startButton() {
        startForegroundService(Intent(this, FloatingService::class.java))
        Toast.makeText(this, R.string.toast_enabled, Toast.LENGTH_SHORT).show()
        finish()
    }
}
