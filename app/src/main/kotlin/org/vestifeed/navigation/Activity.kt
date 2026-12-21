package org.vestifeed.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import org.vestifeed.BuildConfig
import org.vestifeed.app.App
import org.vestifeed.app.BackgroundSync
import org.vestifeed.ui.AndroidVestiPlatform
import org.vestifeed.ui.VestiComposeView

class Activity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) requestNotificationPermission()

        val app = application as App

        // The host owns the scheduler, so the platform only forwards the
        // decision the shared UI makes from the settings.
        val platform = AndroidVestiPlatform(
            context = this,
            updateManifestUrl = app.updateManifestUrl,
            buildTime = BuildConfig.BUILD_TIME,
            userAgent = app.userAgent,
        ).apply {
            backgroundSyncScheduler = { enabled, intervalMillis ->
                BackgroundSync.apply(applicationContext, enabled, intervalMillis)
            }
        }

        setContentView(
            VestiComposeView(this).apply {
                database = app.db
                this.platform = platform
                userAgent = app.userAgent
                sync = app.sync
            }
        )
    }

    /**
     * The media notification is what carries the podcast's lock-screen and
     * notification controls, and on Android 13+ it only appears once the user
     * allows notifications. Asked at startup rather than at the first play, so
     * a podcast that starts on the lock screen is not silent about itself.
     */
    private fun requestNotificationPermission() {
        val granted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), RequestNotifications)
        }
    }

    private companion object {
        const val RequestNotifications = 1
    }
}
