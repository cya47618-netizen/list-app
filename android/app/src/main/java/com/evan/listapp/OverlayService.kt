package com.evan.listapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import kotlin.math.abs

/**
 * Kit 桌面挂件：无边框悬浮窗（SYSTEM_ALERT_WINDOW / TYPE_APPLICATION_OVERLAY），
 * 前台服务保活。主程序最小化后挂件常驻桌面，显示当前轮次/专注剩余时间；
 * 拖动移动，单击展开面板（专注时间、剩余、今日进度），可最小化回小挂件。
 */
class OverlayService : Service() {

    companion object {
        const val EXTRA_FOCUS_MINUTES = "focus_minutes"
        private const val CHANNEL_ID = "list_overlay"
        private const val NOTIFY_ID = 1001
    }

    private lateinit var windowManager: WindowManager
    private lateinit var rootView: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var panel: LinearLayout
    private lateinit var panelText: TextView
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var localStore: LocalStore
    private lateinit var rounds: List<RoundDefinition>
    private var focusEndAtMillis: Long = 0L   // 0 = 未在专注计时
    private var expanded = false

    private val ticker = object : Runnable {
        override fun run() {
            updateStatus()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        localStore = LocalStore(this)
        val template = localStore.loadTemplate()
        val roundArray = template.getJSONArray("rounds")
        rounds = (0 until roundArray.length()).map { index ->
            val round = roundArray.getJSONObject(index)
            RoundDefinition(
                round.getString("key"), round.getString("title"),
                round.getString("start"), round.getString("end"),
                round.getString("task"), round.getString("standard"),
                round.optString("kind")
            )
        }
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(NOTIFY_ID, buildNotification())
        buildOverlay()
        handler.post(ticker)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val minutes = intent?.getIntExtra(EXTRA_FOCUS_MINUTES, 0) ?: 0
        if (minutes > 0) {
            focusEndAtMillis = System.currentTimeMillis() + minutes * 60_000L
        }
        return START_STICKY  // 被系统杀掉后尽量自动恢复挂件
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        if (::rootView.isInitialized) windowManager.removeView(rootView)
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "List Kit 挂件", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Kit 陪你专注")
            .setContentText("List 挂件运行中，点开回到打卡")
            .setSmallIcon(R.drawable.kit)
            .setContentIntent(openIntent)
            .build()
    }

    private fun buildOverlay() {
        val kit = ImageView(this).apply {
            setImageResource(R.drawable.kit)  // 原图形象，不改
            layoutParams = LinearLayout.LayoutParams(240, 240)
        }
        statusText = TextView(this).apply {
            setBackgroundColor(Color.parseColor("#2B2B2B"))
            setTextColor(Color.parseColor("#F3E9CF"))
            textSize = 14f
            setPadding(24, 10, 24, 10)
        }
        panelText = TextView(this).apply { textSize = 14f }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#FAF6EE"))
            setPadding(28, 20, 28, 20)
            visibility = View.GONE
            addView(panelText)
            addView(Button(this@OverlayService).apply {
                text = "开始/重开专注"
                setOnClickListener {
                    val minutes = localStore.loadState().optJSONObject("settings")
                        ?.optInt("focus_minutes", 50) ?: 50
                    focusEndAtMillis = System.currentTimeMillis() + minutes * 60_000L
                    updateStatus()
                }
            })
            addView(Button(this@OverlayService).apply {
                text = "打开 List"
                setOnClickListener {
                    startActivity(Intent(this@OverlayService, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
            })
            addView(Button(this@OverlayService).apply {
                text = "最小化挂件"
                setOnClickListener { setExpanded(false) }
            })
            addView(Button(this@OverlayService).apply {
                text = "关闭挂件"
                setOnClickListener { stopSelf() }
            })
        }
        rootView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(kit)
            addView(statusText)
            addView(panel)
        }

        // minSdk 26 起统一用 TYPE_APPLICATION_OVERLAY
        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24; y = 160
        }
        attachDragAndTap(kit, params)
        attachDragAndTap(statusText, params)
        windowManager.addView(rootView, params)
        updateStatus()
    }

    /** 拖动移动挂件；位移很小视为单击 -> 展开/收起面板。 */
    private fun attachDragAndTap(view: View, params: WindowManager.LayoutParams) {
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    startX = params.x; startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - downX).toInt()
                    params.y = startY + (event.rawY - downY).toInt()
                    windowManager.updateViewLayout(rootView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (abs(event.rawX - downX) < 12 && abs(event.rawY - downY) < 12) {
                        setExpanded(!expanded)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun setExpanded(value: Boolean) {
        expanded = value
        panel.visibility = if (value) View.VISIBLE else View.GONE
        updateStatus()
    }

    private fun updateStatus() {
        val now = System.currentTimeMillis()
        val focusLeft = if (focusEndAtMillis > now) (focusEndAtMillis - now) / 1000 else 0L
        statusText.text = if (focusLeft > 0) {
            "专注中 · 剩余 ${Plan.fmtDuration(focusLeft)}"
        } else {
            if (focusEndAtMillis in 1..now) focusEndAtMillis = 0L
            Plan.statusText(Plan.nowBeijing(), rounds)
        }
        if (expanded) {
            val bj = Plan.nowBeijing()
            val state = localStore.loadState()
            val checks = state.optJSONObject("checkins")
            val today = bj.toLocalDate().toString()
            val checked = checks?.optJSONArray(today) ?: JSONArray()
            val done = rounds.count { round ->
                (0 until checked.length()).any { checked.optString(it) == round.key }
            }
            panelText.text = buildString {
                append("北京 ${bj.toLocalTime().withNano(0)} · 东京 ${Plan.nowTokyo().toLocalTime().withNano(0)}\n")
                append("${Plan.statusText(bj, rounds)}\n")
                if (focusLeft > 0) append("专注剩余 ${Plan.fmtDuration(focusLeft)}\n")
                append("今日进度 $done/${rounds.size} 轮 · ${Plan.verdict(done)}\n")
                for (r in rounds) {
                    val mark = if ((0 until checked.length()).any { checked.optString(it) == r.key }) "✓" else "○"
                    append("$mark ${r.start} ${r.title}\n")
                }
            }
        }
    }
}
