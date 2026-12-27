package com.evan.listapp

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val taskId = intent.getStringExtra(EXTRA_TASK_ID) ?: return
        try {
            val store = LocalStore(context)
            val state = store.loadState()
            val task = findTask(state, taskId) ?: return
            when (intent.action) {
                ACTION_LATER -> snooze(context, state, task)
                ACTION_IGNORE -> task.put("reminded", true).also { store.saveState(state) }
                ACTION_JOIN -> joinPlan(state, task).also { store.saveState(state) }
                else -> showReminder(context, state, task, store)
            }
            if (intent.action != ACTION_NOTIFY) {
                context.getSystemService(NotificationManager::class.java).cancel(taskId.hashCode())
            }
        } catch (error: Exception) {
            Toast.makeText(context, "提醒处理失败：${error.message ?: "本机数据无法保存"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun showReminder(
        context: Context,
        state: JSONObject,
        task: JSONObject,
        store: LocalStore
    ) {
        if (task.optBoolean("done") || task.optBoolean("reminded") ||
            task.optBoolean("notification_shown")
        ) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if ((Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) ||
            !manager.areNotificationsEnabled()
        ) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "List 日程提醒", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        task.put("notification_shown", true)
        store.saveState(state)
        val open = PendingIntent.getActivity(
            context, task.optString("id").hashCode(),
            Intent(context, MainActivity::class.java).putExtra("open_tab", "reminders"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.kit)
            .setContentTitle("日程提醒：${task.optString("title")}")
            .setContentText("${task.optString("when").replace('T', ' ')} · ${task.optString("type", "其他")}")
            .setContentIntent(open)
            .setAutoCancel(true)
        builder.addAction(action(context, task, ACTION_LATER, "稍后 10 分钟"))
        builder.addAction(action(context, task, ACTION_IGNORE, "忽略"))
        if (task.optString("planId").isBlank()) {
            builder.addAction(action(context, task, ACTION_JOIN, "加入计划"))
        }
        manager.notify(task.optString("id").hashCode(), builder.build())
    }

    private fun action(context: Context, task: JSONObject, action: String, label: String): Notification.Action {
        val id = task.optString("id")
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            this.action = action
            data = android.net.Uri.parse("list-reminder://$id/$action")
            putExtra(EXTRA_TASK_ID, id)
        }
        val pending = PendingIntent.getBroadcast(
            context, (id + action).hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Action.Builder(Icon.createWithResource(context, R.drawable.kit), label, pending).build()
    }

    private fun snooze(context: Context, state: JSONObject, task: JSONObject) {
        val old = LocalDateTime.parse(task.getString("when").replace('T', ' '), FORMAT)
        val next = old.plusMinutes(10)
        task.put("when", next.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")))
            .put("reminded", false)
            .put("notification_shown", false)
        val planId = task.optString("planId")
        val plans = state.optJSONArray("plans") ?: JSONArray()
        for (index in 0 until plans.length()) {
            val plan = plans.optJSONObject(index) ?: continue
            if (plan.optString("id") != planId) continue
            val oldEnd = LocalDateTime.parse(
                plan.getString("date") + " " + plan.getString("end"), FORMAT
            ).plusMinutes(10)
            plan.put("date", next.toLocalDate().toString())
                .put("start", next.format(DateTimeFormatter.ofPattern("HH:mm")))
                .put("end", oldEnd.format(DateTimeFormatter.ofPattern("HH:mm")))
            break
        }
        LocalStore(context).saveState(state)
        ReminderScheduler.schedule(context, task)
    }

    private fun joinPlan(state: JSONObject, task: JSONObject) {
        if (task.optString("planId").isNotBlank()) return
        val start = LocalDateTime.parse(task.getString("when").replace('T', ' '), FORMAT)
        val planId = "plan_${System.currentTimeMillis()}"
        val plan = JSONObject()
            .put("id", planId)
            .put("period", "day")
            .put("date", start.toLocalDate().toString())
            .put("start", start.format(DateTimeFormatter.ofPattern("HH:mm")))
            .put("end", start.plusMinutes(30).format(DateTimeFormatter.ofPattern("HH:mm")))
            .put("title", task.optString("title"))
            .put("detail", task.optString("note"))
            .put("done", false)
        val plans = state.optJSONArray("plans") ?: JSONArray().also { state.put("plans", it) }
        plans.put(plan)
        task.put("planId", planId).put("reminded", true)
    }

    private fun findTask(state: JSONObject, id: String): JSONObject? {
        val tasks = state.optJSONArray("custom_tasks") ?: return null
        return (0 until tasks.length()).mapNotNull { tasks.optJSONObject(it) }
            .firstOrNull { it.optString("id") == id }
    }

    companion object {
        const val EXTRA_TASK_ID = "task_id"
        const val ACTION_NOTIFY = "com.evan.listapp.REMIND"
        const val ACTION_LATER = "com.evan.listapp.REMIND_LATER"
        const val ACTION_IGNORE = "com.evan.listapp.REMIND_IGNORE"
        const val ACTION_JOIN = "com.evan.listapp.REMIND_JOIN"
        private const val CHANNEL_ID = "list_reminders"
        private val FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}
