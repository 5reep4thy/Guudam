package com.guudam.chat

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Notifications never say who wrote or what: other apps and the lock screen can show them. */
class Notices(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun prepare() {
        manager.createNotificationChannel(NotificationChannel(MESSAGES, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH).apply {
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        })
        manager.createNotificationChannel(NotificationChannel(REACH, context.getString(R.string.channel_reach), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
    }

    private fun build(channel: String, text: Int) = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notice).setContentTitle(context.getString(text))
        .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE))

    fun message() {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        manager.notify(1, build(MESSAGES, R.string.new_message).setAutoCancel(true).build())
    }
    fun clear() = manager.cancel(1)
    fun reach() = build(REACH, R.string.reachable).setOngoing(true).build()

    private companion object { const val MESSAGES = "messages"; const val REACH = "reach" }
}

/** Keeps the app running, and so the connection open, while it is not on screen. */
class ReachService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notice = GuudamApp.of(this).notices.reach()
        if (Build.VERSION.SDK_INT >= 34) startForeground(2, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING) else startForeground(2, notice)
        return START_STICKY
    }

    companion object {
        fun start(context: Context) { runCatching { context.startForegroundService(Intent(context, ReachService::class.java)) } }
        fun stop(context: Context) { context.stopService(Intent(context, ReachService::class.java)) }
    }
}
