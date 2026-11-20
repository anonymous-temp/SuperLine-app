package com.superline.app.inbox

import android.app.Activity
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.settings.FeatureFlags

/** Holds the process inbox open after the activity leaves the foreground. */
class InboxService : Service() {
    private val installation get() = (application as MikaApp).managedInstallation

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notifications = InboxNotifier(this)
        notifications.prepareChannels()
        try {
            startForeground(InboxNotifier.SERVICE_ID, notifications.ongoing(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (_: IllegalStateException) {
            stopSelf()
            return START_NOT_STICKY
        } catch (_: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!installation.medicalEnabled.value || FeatureFlags.get(this).quitRequested()) stopDelivery()
        else installation.inboxService(active = true)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopDelivery()

    override fun onDestroy() {
        installation.inboxService(active = false)
        super.onDestroy()
    }

    private fun stopDelivery() {
        installation.inboxService(active = false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        internal fun startFrom(activity: Activity) {
            try {
                activity.startForegroundService(Intent(activity, InboxService::class.java))
            } catch (_: IllegalStateException) {
                // The activity can lose visibility just before the platform receives the request.
            } catch (_: SecurityException) {
                // The foreground activity can still run the inbox.
            }
        }
    }
}
