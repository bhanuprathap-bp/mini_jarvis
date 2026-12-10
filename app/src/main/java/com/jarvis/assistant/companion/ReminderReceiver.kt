package com.jarvis.assistant.companion

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.R

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra(EXTRA_TEXT).orEmpty().ifBlank { "Your planned task is due." }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_DEFAULT))
        manager.notify(text.hashCode(), NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle("Jarvis reminder")
            .setContentText(text)
            .setAutoCancel(true)
            .build())
    }

    companion object {
        const val ACTION = "com.jarvis.assistant.REMINDER"
        const val EXTRA_TEXT = "text"
        private const val CHANNEL = "jarvis_reminders"
    }
}
