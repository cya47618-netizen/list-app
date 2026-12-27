package com.evan.listapp

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object ReminderScheduler {
    private val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    fun schedule(context: Context, task: JSONObject) {
        val id = task.optString("id")
        val whenText = task.optString("when").replace('T', ' ')
        if (id.isBlank() || whenText.isBlank()) return
        val trigger = LocalDateTime.parse(whenText, format)
            .atZone(Plan.BEIJING).toInstant().toEpochMilli()
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ReminderReceiver.ACTION_NOTIFY
            data = Uri.parse("list-reminder://$id")
            putExtra(ReminderReceiver.EXTRA_TASK_ID, id)
        }
        val pending = PendingIntent.getBroadcast(
            context, id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarm = context.getSystemService(AlarmManager::class.java)
        alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(trigger, System.currentTimeMillis()), pending)
    }

    fun cancel(context: Context, id: String) {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ReminderReceiver.ACTION_NOTIFY
            data = Uri.parse("list-reminder://$id")
        }
        PendingIntent.getBroadcast(
            context, id.hashCode(), intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )?.let {
            context.getSystemService(AlarmManager::class.java).cancel(it)
            it.cancel()
        }
        context.getSystemService(NotificationManager::class.java).cancel(id.hashCode())
    }
}
