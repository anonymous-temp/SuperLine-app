package com.superline.app.inbox

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import com.superline.app.Product
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.MainActivity

internal class InboxNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun prepareChannels() {
        manager.createNotificationChannels(listOf(
            NotificationChannel(SYNC, "SuperLine 在线", NotificationManager.IMPORTANCE_MIN),
            NotificationChannel(MESSAGES, "SuperLine 的消息", NotificationManager.IMPORTANCE_DEFAULT),
        ))
    }

    fun ongoing(): Notification = Notification.Builder(context, SYNC)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(Product.ASSISTANT)
        .setContentText("SuperLine 在，有消息会提醒你")
        .setVisibility(Notification.VISIBILITY_SECRET)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(openConversation())
        .build()

    @SuppressLint("MissingPermission")
    fun show(id: Long, tag: String) {
        if (!manager.areNotificationsEnabled() ||
            Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val notification = Notification.Builder(context, MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setLargeIcon(Icon.createWithResource(context, R.drawable.superline_launcher))
            .setContentTitle(Product.ASSISTANT)
            .setContentText("SuperLine 有一条新消息")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(openConversation(id))
            .build()
        manager.notify(tag, MESSAGE_ID, notification)
    }

    private fun openConversation(id: Long? = null): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction("com.superline.app.OPEN_INBOX")
            .setData(Uri.parse("superline://inbox/${id ?: "personal"}"))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, "personal-main")
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        private const val SYNC = "superline.inbox.sync"
        private const val MESSAGES = "superline.inbox.messages"
        private const val MESSAGE_ID = 30332
        const val SERVICE_ID = 30331
    }
}
