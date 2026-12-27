package com.evan.listapp

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

class MainActivity : Activity() {
    private val signatures = listOf(
        "步子不必很大，方向要一直向前。",
        "把今天过好，答案会慢慢出现。",
        "认真生活，也认真留白。",
        "山有顶峰，湖有彼岸，凡事皆有回转。",
        "不被一时的快慢定义，持续就是力量。",
        "愿你心里有光，脚下有路。",
        "先照顾好自己，再去完成想做的事。",
        "每一种坚持，都有自己的节奏。",
        "把复杂留给世界，把清爽留给自己。",
        "今天也可以从一个小小的开始。"
    )
    private val handler = Handler(Looper.getMainLooper())
    private val preferences by lazy { getSharedPreferences("list_settings", MODE_PRIVATE) }
    private lateinit var store: LocalStore
    private lateinit var template: JSONObject
    private lateinit var state: JSONObject
    private lateinit var rounds: List<RoundDefinition>
    private lateinit var planStart: LocalDate
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var clockText: TextView
    private lateinit var progressText: TextView
    private var selectedRoundDate = Plan.nowBeijing().toLocalDate()
    private var selectedPlanDate = Plan.nowBeijing().toLocalDate()
    private var planPeriod = "ten"
    private var tab = "today"
    private var updateStatus: TextView? = null
    private var focusTotal = 50 * 60L
    private var focusElapsed = 0L
    private var focusStartedAt = 0L
    private var focusMode = "down"
    private var focusFinished = false
    private var updateMessage = "启动时自动检查 GitHub Releases"

    private val ticker = object : Runnable {
        override fun run() {
            if (!::clockText.isInitialized) return
            refreshHeader()
            updateFocus()
            handler.postDelayed(this, 1000)
        }
    }

    private fun signatureIndex(): Int {
        val stored = state.optJSONObject("settings")?.optInt("signature_index", -1) ?: -1
        return if (stored in signatures.indices) stored else Plan.nowBeijing().dayOfMonth % signatures.size
    }

    private fun requestExport() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "List-记录.txt")
        }
        startActivityForResult(intent, REQUEST_EXPORT)
    }

    private fun exportText(): String {
        val output = mutableListOf("List 打卡记录导出", "")
        val checkins = state.optJSONObject("checkins") ?: JSONObject()
        val checkinDates = checkins.keys().asSequence().toList().sorted()
        checkinDates.forEach { date ->
            val completed = checkins.optJSONArray(date) ?: JSONArray()
            val keys = (0 until completed.length()).map { completed.optString(it) }
            output.add("$date：完成 ${keys.size} 轮（${keys.joinToString(", ")}）")
        }
        output.addAll(listOf("", "自定义日程："))
        val tasks = state.optJSONArray("custom_tasks") ?: JSONArray()
        for (index in 0 until tasks.length()) {
            val task = tasks.optJSONObject(index) ?: continue
            output.add("${if (task.optBoolean("done")) "[x]" else "[ ]"} " +
                "${task.optString("when").replace('T', ' ')} ${task.optString("title")}")
        }
        output.addAll(listOf("", "日 / 周 / 月计划："))
        val plans = state.optJSONArray("plans") ?: JSONArray()
        for (index in 0 until plans.length()) {
            val plan = plans.optJSONObject(index) ?: continue
            val time = if (plan.optString("start").isBlank()) "全天"
                else "${plan.optString("start")}–${plan.optString("end")}"
            output.add("${if (planDone(plan)) "[x]" else "[ ]"} " +
                "${plan.optString("period")}计划 ${plan.optString("date")} $time ${plan.optString("title")}" +
                if (plan.optString("detail").isBlank()) "" else " · ${plan.optString("detail")}")
        }
        return output.joinToString("\n")
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT || resultCode != RESULT_OK || data?.data == null) return
        try {
            contentResolver.openOutputStream(data.data!!)?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(exportText())
            } ?: throw IOException("无法创建导出文件。")
            toast("记录已导出到你选择的位置。")
        } catch (error: IOException) {
            toast("导出失败：${error.message ?: "文件无法写入"}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            store = LocalStore(this)
            template = store.loadTemplate()
            state = store.loadState()
            rounds = readRounds(template)
            planStart = LocalDate.parse(template.getString("start_date"))
            migratePreviousCheckins()
            store.ensureTenDayPlan(state, template)
            store.saveState(state)
            loadFocusSettings()
            scheduleReminders()
            tab = intent.getStringExtra("open_tab") ?: "today"
            buildShell()
            renderTab()
            requestNotificationPermission()
            checkUpdatesOnLaunch()
            handler.post(ticker)
        } catch (error: Exception) {
            showStartupError(error)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::clockText.isInitialized) handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        if (::state.isInitialized && ::store.isInitialized) {
            try {
                store.saveState(state)
            } catch (_: IOException) {
                Toast.makeText(this, "本机数据保存失败，请检查存储空间。", Toast.LENGTH_LONG).show()
            }
        }
        super.onDestroy()
    }

    private fun buildShell() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(247, 243, 234))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(10))
            setBackgroundColor(Color.rgb(255, 253, 248))
        }
        header.addView(label("List · 计划与打卡", 21f, Color.rgb(43, 43, 46), true))
        clockText = label("", 15f, Color.rgb(128, 101, 21), true)
        header.addView(clockText)
        progressText = label("", 13f, Color.rgb(119, 114, 99))
        header.addView(progressText)
        root.addView(header)

        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(18))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val nav = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
            setBackgroundColor(Color.rgb(255, 253, 248))
        }
        listOf("today" to "今日", "plan" to "10天规划", "stats" to "统计", "reminders" to "提醒")
            .forEach { (name, title) ->
                nav.addView(button(title) { tab = name; renderTab() },
                    LinearLayout.LayoutParams(0, -2, 1f))
            }
        root.addView(nav)
        setContentView(root)
    }

    private fun renderTab() {
        content.removeAllViews()
        updateStatus = null
        when (tab) {
            "plan" -> renderPlansTab()
            "stats" -> renderStatsTab()
            "reminders" -> renderRemindersTab()
            else -> renderTodayTab()
        }
        refreshHeader()
    }

    private fun renderTodayTab() {
        val dateCard = card("今日学习安排")
        val dateRow = row()
        dateRow.addView(button("‹") { selectedRoundDate = selectedRoundDate.minusDays(1); renderTab() })
        dateRow.addView(button(dateLabel(selectedRoundDate)) {
            DatePickerDialog(this, { _, year, month, day ->
                selectedRoundDate = LocalDate.of(year, month + 1, day)
                renderTab()
            }, selectedRoundDate.year, selectedRoundDate.monthValue - 1, selectedRoundDate.dayOfMonth).show()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        dateRow.addView(button("›") { selectedRoundDate = selectedRoundDate.plusDays(1); renderTab() })
        dateRow.addView(button("今天") { selectedRoundDate = Plan.nowBeijing().toLocalDate(); renderTab() })
        dateCard.addView(dateRow)
        val signatureRow = row()
        val signatureIndex = signatureIndex()
        signatureRow.addView(label(signatures[signatureIndex], 13f, Color.rgb(119, 114, 99)),
            LinearLayout.LayoutParams(0, -2, 1f))
        signatureRow.addView(button("换一句") {
            val settings = state.optJSONObject("settings") ?: JSONObject().also {
                state.put("settings", it)
            }
            settings.put("signature_index", (signatureIndex() + 1) % signatures.size)
            saveState()
            renderTab()
        })
        dateCard.addView(signatureRow)
        val isFuture = selectedRoundDate.isAfter(Plan.nowBeijing().toLocalDate())
        val selectedKey = selectedRoundDate.toString()
        val checks = state.optJSONObject("checkins")?.optJSONArray(selectedKey) ?: JSONArray()
        val now = Plan.nowBeijing()
        for (round in rounds) {
            val details = roundForDate(round, selectedRoundDate)
            val done = contains(checks, round.key)
            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setBackgroundColor(Color.WHITE)
            }
            val check = CheckBox(this).apply {
                text = "${details.title} · ${details.start}–${details.end} · ${minutes(details.start, details.end)} 分钟"
                isChecked = done
                isEnabled = !isFuture
                setOnCheckedChangeListener { _, checked ->
                    setRoundDone(round.key, selectedKey, checked)
                    saveState()
                    renderTab()
                }
            }
            rowView.addView(check)
            rowView.addView(label(details.task, 14f, Color.rgb(43, 43, 46)))
            rowView.addView(label("完成标准：${details.standard}", 13f, Color.rgb(119, 114, 99)))
            val note = EditText(this).apply {
                hint = "本轮备注（错题/卡点）"
                setText(state.optJSONObject("slot_notes")?.optJSONObject(selectedKey)?.optString(round.key, "") ?: "")
                setSingleLine(false)
                minLines = 1
                maxLines = 3
                setOnFocusChangeListener { _, hasFocus ->
                    if (!hasFocus) saveRoundNote(selectedKey, round.key, text.toString())
                }
            }
            rowView.addView(note)
            val current = selectedRoundDate == now.toLocalDate() &&
                Plan.roundAt(now, rounds)?.key == round.key
            if (current) rowView.setBackgroundColor(Color.rgb(255, 249, 233))
            dateCard.addView(rowView, spacedParams())
        }
        content.addView(dateCard)
        content.addView(card("Kit 专注时钟").apply { renderFocus(this) })
        content.addView(card("Kit 悬浮挂件").apply {
            addView(button("启动 Kit 桌面挂件") { startOverlay() })
            addView(button("关闭 Kit 挂件") {
                stopService(Intent(this@MainActivity, OverlayService::class.java))
            })
            addView(label("首次使用需要允许“显示在其他应用上层”。挂件可拖动、展开查看进度并启动专注。", 13f,
                Color.rgb(119, 114, 99)))
        })
    }

    private fun renderFocus(parent: LinearLayout) {
        parent.addView(label(focusClockText(), 32f, Color.rgb(43, 43, 46), true).apply {
            gravity = Gravity.CENTER
            tag = "focus_clock"
        })
        parent.addView(label(
            (if (focusMode == "down") "逆时针倒计时" else "顺时针正计时") +
                " · 共 ${focusTotal / 60} 分钟", 13f, Color.rgb(119, 114, 99)
        ).apply { gravity = Gravity.CENTER })
        val presets = row()
        listOf(25, 50, 90).forEach { value ->
            presets.addView(button("$value 分钟") { setFocusMinutes(value) },
                LinearLayout.LayoutParams(0, -2, 1f))
        }
        parent.addView(presets)
        val customRow = row()
        val custom = EditText(this).apply {
            hint = "自定义分钟 (1–600)"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        customRow.addView(custom, LinearLayout.LayoutParams(0, -2, 1f))
        customRow.addView(button("应用") {
            val value = custom.text.toString().toIntOrNull()
            if (value == null || value !in 1..600) toast("请输入 1–600 分钟。")
            else setFocusMinutes(value)
        })
        parent.addView(customRow)
        val actions = row()
        actions.addView(button(if (focusStartedAt == 0L) "开始/继续" else "暂停") { toggleFocus() },
            LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(button("重置") { focusElapsed = 0; focusFinished = false; focusStartedAt = 0; renderTab() },
            LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(button("切换方向") {
            focusMode = if (focusMode == "down") "up" else "down"
            state.optJSONObject("settings")?.put("focus_mode", focusMode)
            saveState()
            renderTab()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        parent.addView(actions)
    }

    private fun renderPlansTab() {
        val card = card("10天规划 · 周历 · 月历")
        val periodRow = row()
        listOf("ten" to "10天", "week" to "周", "month" to "月").forEach { (key, title) ->
            periodRow.addView(button(if (planPeriod == key) "● $title" else title) {
                planPeriod = key
                renderTab()
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        card.addView(periodRow)
        val dateRow = row()
        dateRow.addView(button("‹") { shiftPlanRange(-1) })
        dateRow.addView(button(dateLabel(selectedPlanDate)) {
            DatePickerDialog(this, { _, year, month, day ->
                selectedPlanDate = LocalDate.of(year, month + 1, day)
                renderTab()
            }, selectedPlanDate.year, selectedPlanDate.monthValue - 1, selectedPlanDate.dayOfMonth).show()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        dateRow.addView(button("›") { shiftPlanRange(1) })
        dateRow.addView(button("今天") { selectedPlanDate = Plan.nowBeijing().toLocalDate(); renderTab() })
        card.addView(dateRow)
        renderCalendar(card)
        card.addView(label("${dateLabel(selectedPlanDate)} 安排", 17f, Color.rgb(43, 43, 46), true))
        val plans = plansForDate(selectedPlanDate)
        if (plans.isEmpty()) card.addView(label("这一天还没有安排。", 14f, Color.rgb(119, 114, 99)))
        plans.forEach { plan -> renderPlanItem(card, plan) }
        card.addView(button("＋ 添加计划 / 定时提醒") { showAddPlanDialog() })
        content.addView(card)
    }

    private fun renderCalendar(parent: LinearLayout) {
        val grid = GridLayout(this).apply { columnCount = 7 }
        val dates = when (planPeriod) {
            "week" -> {
                val start = selectedPlanDate.minusDays(selectedPlanDate.dayOfWeek.value % 7L)
                (0..6).map { start.plusDays(it.toLong()) }
            }
            "month" -> {
                val first = selectedPlanDate.withDayOfMonth(1)
                val start = first.minusDays(first.dayOfWeek.value % 7L)
                (0..41).map { start.plusDays(it.toLong()) }
            }
            else -> {
                val start = tenDayStart(selectedPlanDate)
                (0..9).map { start.plusDays(it.toLong()) }
            }
        }
        dates.forEach { date ->
            val count = state.optJSONObject("checkins")?.optJSONArray(date.toString())?.length() ?: 0
            val dayText = when (planPeriod) {
                "ten" -> "第${ChronoUnit.DAYS.between(planStart, date) + 1}天\n${date.monthValue}/${date.dayOfMonth}\n$count/${rounds.size}"
                else -> "${date.dayOfMonth}\n${plansForDate(date).size}项"
            }
            val cell = button(dayText) {
                selectedPlanDate = date
                renderTab()
            }.apply {
                textSize = 11f
                minHeight = dp(54)
                if (date == selectedPlanDate) setBackgroundColor(Color.rgb(243, 231, 195))
                else if (planPeriod == "month" && date.month != selectedPlanDate.month) alpha = 0.45f
            }
            grid.addView(cell, GridLayout.LayoutParams().apply {
                width = 0
                height = -2
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(1), dp(1), dp(1), dp(1))
            })
        }
        parent.addView(grid)
    }

    private fun renderPlanItem(parent: LinearLayout, plan: JSONObject) {
        val date = LocalDate.parse(plan.getString("date"))
        val done = planDone(plan)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setBackgroundColor(Color.WHITE)
        }
        val title = plan.optString("title")
        val start = plan.optString("start")
        val end = plan.optString("end")
        box.addView(label("${if (start.isBlank()) "全天" else "$start–$end"} · $title", 15f,
            Color.rgb(43, 43, 46), true))
        val detail = plan.optString("detail")
        if (detail.isNotBlank()) box.addView(label(detail, 13f, Color.rgb(119, 114, 99)))
        val actions = row()
        val canCheck = !date.isAfter(Plan.nowBeijing().toLocalDate())
        actions.addView(button(if (done) "撤销完成" else "标记完成") {
            if (!canCheck) return@button
            togglePlan(plan)
        }.apply { isEnabled = canCheck }, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(button("删除") { deletePlan(plan) }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(actions)
        parent.addView(box, spacedParams())
    }

    private fun renderRemindersTab() {
        val card = card("日程提醒")
        card.addView(label("定时日程会在到点时通知；可稍后 10 分钟、忽略或加入计划。数据仅保存在本机。",
            13f, Color.rgb(119, 114, 99)))
        val tasks = state.optJSONArray("custom_tasks") ?: JSONArray()
        val ordered = (0 until tasks.length()).mapNotNull { tasks.optJSONObject(it) }
            .sortedBy { it.optString("when") }
        if (ordered.isEmpty()) card.addView(label("暂无提醒。在 10天规划 中添加定时计划即可。", 14f,
            Color.rgb(119, 114, 99)))
        ordered.forEach { task ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setBackgroundColor(Color.WHITE)
            }
            val done = task.optBoolean("done")
            item.addView(label("${if (done) "✓ " else ""}${task.optString("title")}", 15f,
                Color.rgb(43, 43, 46), true))
            item.addView(label("${task.optString("when").replace('T', ' ')} · ${task.optString("type", "其他")}\n${task.optString("note")}",
                13f, Color.rgb(119, 114, 99)))
            val actions = row()
            actions.addView(button(if (done) "撤销完成" else "完成") {
                toggleReminder(task)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (task.optString("planId").isBlank()) {
                actions.addView(button("加入计划") {
                    joinReminder(task)
                    saveState()
                    renderTab()
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            actions.addView(button("稍后 10 分钟") { snoozeTask(task) },
                LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(button("删除") { deleteReminder(task) },
                LinearLayout.LayoutParams(0, -2, 1f))
            item.addView(actions)
            card.addView(item, spacedParams())
        }
        content.addView(card)
    }

    private fun renderStatsTab() {
        val stats = card("学习统计")
        val checkins = state.optJSONObject("checkins") ?: JSONObject()
        var total = 0
        val keys = checkins.keys()
        while (keys.hasNext()) total += checkins.optJSONArray(keys.next())?.length() ?: 0
        var streak = 0
        var day = Plan.nowBeijing().toLocalDate()
        if ((checkins.optJSONArray(day.toString())?.length() ?: 0) < 4) day = day.minusDays(1)
        while ((checkins.optJSONArray(day.toString())?.length() ?: 0) >= 4) {
            streak++
            day = day.minusDays(1)
        }
        val elapsed = ChronoUnit.DAYS.between(planStart, Plan.nowBeijing().toLocalDate()).toInt() + 1
        val progress = if (elapsed < 1) 0 else (elapsed.coerceAtMost(10) * 10)
        stats.addView(label("累计完成 $total 轮 · 连续达标 $streak 天 · 10天进度 $progress%", 16f,
            Color.rgb(43, 43, 46), true))
        stats.addView(label("4 轮达标 · 5 轮优秀 · 6 轮拉满", 13f, Color.rgb(119, 114, 99)))
        for (index in 0 until 10) {
            val date = planStart.plusDays(index.toLong())
            val count = checkins.optJSONArray(date.toString())?.length() ?: 0
            stats.addView(label("第${index + 1}天  ${dateLabel(date)}  $count/${rounds.size} 轮" +
                if (count >= 4) " · 达标" else "", 13f, Color.rgb(43, 43, 46)))
        }
        renderSubjectStats(stats)
        content.addView(stats)

        val review = card("艾宾浩斯复习 · 1/3/7/15/30 天")
        val today = Plan.nowBeijing().toLocalDate()
        var any = false
        for ((gap, date) in Plan.reviewDates(today)) {
            val items = state.optJSONObject("study_log")?.optJSONArray(date.toString()) ?: continue
            if (items.length() == 0) continue
            any = true
            review.addView(label("$gap 天前 · ${dateLabel(date)}", 14f, Color.rgb(128, 101, 21), true))
            for (index in 0 until items.length()) {
                review.addView(label("· ${items.optString(index)}", 13f, Color.rgb(43, 43, 46)))
            }
        }
        if (!any) review.addView(label("今天没有到期复习；完成的轮次和计划会自动加入复习曲线。",
            14f, Color.rgb(119, 114, 99)))
        content.addView(review)

        val settings = card("应用设置")
        val auto = CheckBox(this).apply {
            text = "开机后尝试恢复 Kit 悬浮挂件"
            isChecked = preferences.getBoolean("autostart_overlay", false)
            setOnCheckedChangeListener { _, checked ->
                preferences.edit().putBoolean("autostart_overlay", checked).apply()
                if (checked && !Settings.canDrawOverlays(this@MainActivity)) {
                    toast("请先允许 List 显示在其他应用上层。")
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")))
                }
            }
        }
        settings.addView(auto)
        settings.addView(label("Android 可能限制开机后台启动；此开关只尝试恢复挂件。", 12f,
            Color.rgb(119, 114, 99)))
        settings.addView(label("版本 v${BuildConfig.VERSION_NAME} · 计划和打卡保存在应用私有目录，不参与系统备份。",
            13f, Color.rgb(119, 114, 99)))
        updateStatus = label(updateMessage, 13f, Color.rgb(119, 114, 99))
        settings.addView(updateStatus)
        settings.addView(button("检查更新") { checkUpdates(showErrors = true) })
        settings.addView(button("查看 GitHub Release") {
            startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("https://github.com/cya47618-netizen/list-app/releases/latest")))
        })
        settings.addView(button("导出打卡和计划记录") { requestExport() })
        content.addView(settings)
    }

    private fun renderSubjectStats(parent: LinearLayout) {
        val subjects = template.optJSONArray("subjects") ?: return
        parent.addView(label("科目完成率", 16f, Color.rgb(43, 43, 46), true))
        for (i in 0 until subjects.length()) {
            val subject = subjects.optJSONObject(i) ?: continue
            val roundKeys = subject.optJSONArray("keys") ?: JSONArray()
            var possible = 0
            var completed = 0
            for (dayIndex in 0 until 10) {
                val date = planStart.plusDays(dayIndex.toLong()).toString()
                val checked = state.optJSONObject("checkins")?.optJSONArray(date) ?: JSONArray()
                for (roundIndex in 0 until roundKeys.length()) {
                    possible++
                    if (contains(checked, roundKeys.optString(roundIndex))) completed++
                }
                val dayTemplate = template.optJSONArray("days")?.optJSONObject(dayIndex)
                if (subject.optString("rotation").isNotBlank() &&
                    dayTemplate?.optString("rotation") == subject.optString("rotation") &&
                    subject.optString("rotation_key").isNotBlank()
                ) {
                    possible++
                    if (contains(checked, subject.optString("rotation_key"))) completed++
                }
            }
            val rate = if (possible == 0) 0 else completed * 100 / possible
            parent.addView(label("${subject.optString("label")}  $completed / $possible · $rate%",
                13f, Color.rgb(43, 43, 46)))
        }
    }

    private fun showAddPlanDialog() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val title = EditText(this).apply { hint = "计划内容（必填）" }
        val detail = EditText(this).apply { hint = "备注 / 完成标准" }
        val start = EditText(this).apply {
            hint = "开始时间 HH:mm（留空为全天）"
            inputType = InputType.TYPE_CLASS_DATETIME
        }
        val end = EditText(this).apply {
            hint = "结束时间 HH:mm"
            inputType = InputType.TYPE_CLASS_DATETIME
        }
        val reminder = CheckBox(this).apply { text = "到点提醒" }
        form.addView(title)
        form.addView(detail)
        form.addView(start)
        form.addView(end)
        form.addView(reminder)
        AlertDialog.Builder(this)
            .setTitle("添加 ${dateLabel(selectedPlanDate)} 计划")
            .setView(form)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val planTitle = title.text.toString().trim()
                        val startText = start.text.toString().trim()
                        val endText = end.text.toString().trim()
                        if (planTitle.isBlank()) {
                            title.error = "请填写计划内容"
                            return@setOnClickListener
                        }
                        if ((startText.isBlank()) != (endText.isBlank())) {
                            end.error = "请填写开始和结束时间，或都留空"
                            return@setOnClickListener
                        }
                        if (startText.isNotBlank()) {
                            try {
                                if (!LocalTime.parse(startText).isBefore(LocalTime.parse(endText))) {
                                    end.error = "结束时间必须晚于开始时间"
                                    return@setOnClickListener
                                }
                            } catch (_: Exception) {
                                start.error = "时间格式应为 HH:mm"
                                return@setOnClickListener
                            }
                        }
                        val id = "plan_${System.currentTimeMillis()}"
                        val plan = JSONObject()
                            .put("id", id)
                            .put("period", planPeriodForSave())
                            .put("date", selectedPlanDate.toString())
                            .put("start", startText)
                            .put("end", endText)
                            .put("title", planTitle)
                            .put("detail", detail.text.toString().trim())
                            .put("done", false)
                        stateArray("plans").put(plan)
                        if (reminder.isChecked && startText.isNotBlank()) {
                            val task = JSONObject()
                                .put("id", "reminder_$id")
                                .put("planId", id)
                                .put("title", planTitle)
                                .put("when", "${selectedPlanDate}T$startText")
                                .put("type", "计划")
                                .put("note", detail.text.toString().trim())
                                .put("done", false)
                                .put("reminded", false)
                                .put("notification_shown", false)
                            stateArray("custom_tasks").put(task)
                            ReminderScheduler.schedule(this, task)
                        }
                        saveState()
                        dialog.dismiss()
                        renderTab()
                    }
                }
                dialog.show()
            }
    }

    private fun roundForDate(round: RoundDefinition, date: LocalDate): RoundDefinition {
        val imported = importedRoundPlan(round.key, date.toString()) ?: return round
        val task = if (round.kind == "review" || round.key == "review") {
            reviewTaskForDate(date)
        } else imported.optString("task", imported.optString("detail", round.task))
        return round.copy(
            title = imported.optString("title", round.title),
            start = imported.optString("start", round.start),
            end = imported.optString("end", round.end),
            task = task,
            standard = imported.optString("standard", round.standard)
        )
    }

    private fun setRoundDone(key: String, date: String, done: Boolean) {
        val checks = state.optJSONObject("checkins") ?: JSONObject().also { state.put("checkins", it) }
        val list = checks.optJSONArray(date) ?: JSONArray().also { checks.put(date, it) }
        if (done && !contains(list, key)) list.put(key)
        if (!done) checks.put(date, JSONArray((0 until list.length()).map { list.optString(it) }.filter { it != key }))
        val finalList = checks.optJSONArray(date) ?: JSONArray()
        if (finalList.length() == 0) checks.remove(date)
        importedRoundPlan(key, date)?.put("done", done)
        val round = rounds.firstOrNull { it.key == key }
        if (round != null) {
            val resolved = roundForDate(round, LocalDate.parse(date))
            val label = "${resolved.title}：${if (key == "review") "到期内容复习" else resolved.task}"
            recordStudy(date, label, done)
        }
        if (done) maybeCelebrate(date)
    }

    private fun togglePlan(plan: JSONObject) {
        val date = LocalDate.parse(plan.getString("date"))
        if (date.isAfter(Plan.nowBeijing().toLocalDate())) return
        val done = !planDone(plan)
        val roundKey = plan.optString("roundKey")
        if (plan.optString("importId").isNotBlank() && roundKey.isNotBlank()) {
            setRoundDone(roundKey, date.toString(), done)
        } else {
            plan.put("done", done)
            syncPlanReminder(plan, done)
            recordStudy(date.toString(), "日程：${plan.optString("title")}" +
                if (plan.optString("detail").isBlank()) "" else "：${plan.optString("detail")}", done)
        }
        saveState()
        renderTab()
    }

    private fun setPlanDone(plan: JSONObject, done: Boolean) {
        plan.put("done", done)
        syncPlanReminder(plan, done)
        recordStudy(plan.optString("date"), "日程：${plan.optString("title")}", done)
    }

    private fun syncPlanReminder(plan: JSONObject, done: Boolean) {
        val tasks = state.optJSONArray("custom_tasks") ?: return
        for (index in 0 until tasks.length()) {
            val task = tasks.optJSONObject(index) ?: continue
            if (task.optString("planId") == plan.optString("id")) {
                task.put("done", done).put("reminded", done)
                if (done) ReminderScheduler.cancel(this, task.optString("id"))
                else ReminderScheduler.schedule(this, task)
            }
        }
    }

    private fun recordStudy(date: String, label: String, done: Boolean) {
        val logs = state.optJSONObject("study_log") ?: JSONObject().also { state.put("study_log", it) }
        val items = logs.optJSONArray(date) ?: JSONArray().also { logs.put(date, it) }
        val values = (0 until items.length()).map { items.optString(it) }.toMutableList()
        if (done && label !in values) values.add(label)
        if (!done) values.remove(label)
        if (values.isEmpty()) logs.remove(date) else logs.put(date, JSONArray(values))
    }

    private fun saveRoundNote(date: String, key: String, value: String) {
        val notes = state.optJSONObject("slot_notes") ?: JSONObject().also { state.put("slot_notes", it) }
        val dayNotes = notes.optJSONObject(date) ?: JSONObject().also { notes.put(date, it) }
        if (value.isBlank()) dayNotes.remove(key) else dayNotes.put(key, value)
        saveState()
    }

    private fun plansForDate(date: LocalDate): List<JSONObject> {
        val plans = state.optJSONArray("plans") ?: return emptyList()
        return (0 until plans.length()).mapNotNull { plans.optJSONObject(it) }
            .filter { it.optString("date") == date.toString() }
            .sortedBy { it.optString("start").ifBlank { "00:00" } }
    }

    private fun planDone(plan: JSONObject): Boolean {
        val date = plan.optString("date")
        val key = plan.optString("roundKey")
        return if (plan.optString("importId").isNotBlank() && key.isNotBlank()) {
            val checks = state.optJSONObject("checkins")?.optJSONArray(date) ?: JSONArray()
            contains(checks, key)
        } else {
            plan.optBoolean("done") || reminderForPlan(plan.optString("id"))?.optBoolean("done") == true
        }
    }

    private fun importedRoundPlan(key: String, date: String): JSONObject? {
        val plans = state.optJSONArray("plans") ?: return null
        for (index in 0 until plans.length()) {
            val plan = plans.optJSONObject(index) ?: continue
            if (plan.optString("importId") == template.optString("template_id") &&
                plan.optString("roundKey") == key && plan.optString("date") == date
            ) return plan
        }
        return null
    }

    private fun reviewTaskForDate(date: LocalDate): String {
        val due = Plan.reviewDates(date).mapNotNull { (gap, sourceDate) ->
            val items = state.optJSONObject("study_log")?.optJSONArray(sourceDate.toString()) ?: return@mapNotNull null
            if (items.length() == 0) return@mapNotNull null
            val names = (0 until minOf(2, items.length())).map { items.optString(it) }.joinToString("、")
            "$gap 天前（$sourceDate）：$names${if (items.length() > 2) " 等 ${items.length()} 项" else ""}"
        }
        return if (due.isEmpty()) "复习到期内容：暂无到期条目；整理当天重点并完成复盘"
        else "复习到期内容：${due.joinToString("；")}；完成后复盘"
    }

    private fun deletePlan(plan: JSONObject) {
        val id = plan.optString("id")
        val plans = state.optJSONArray("plans") ?: return
        val kept = (0 until plans.length()).mapNotNull { plans.optJSONObject(it) }
            .filter { it.optString("id") != id }
        state.put("plans", JSONArray(kept))
        val tasks = state.optJSONArray("custom_tasks") ?: JSONArray()
        val related = mutableListOf<String>()
        val remaining = (0 until tasks.length()).mapNotNull { tasks.optJSONObject(it) }
            .filter {
                val matches = it.optString("planId") == id
                if (matches) related.add(it.optString("id"))
                !matches
            }
        related.forEach { ReminderScheduler.cancel(this, it) }
        state.put("custom_tasks", JSONArray(remaining))
        saveState()
        renderTab()
    }

    private fun toggleReminder(task: JSONObject) {
        val done = !task.optBoolean("done")
        task.put("done", done)
        if (done) {
            task.put("reminded", true)
            ReminderScheduler.cancel(this, task.optString("id"))
        } else {
            task.put("reminded", false).put("notification_shown", false)
            ReminderScheduler.schedule(this, task)
        }
        val planId = task.optString("planId")
        if (planId.isNotBlank()) {
            findPlan(planId)?.let { plan ->
                if (plan.optString("importId").isNotBlank()) {
                    setRoundDone(plan.optString("roundKey"), plan.optString("date"), done)
                } else setPlanDone(plan, done)
            }
        } else {
            recordStudy(task.optString("when").take(10),
                "日程：${task.optString("title")}" +
                    if (task.optString("note").isBlank()) "" else "：${task.optString("note")}", done)
        }
        saveState()
        renderTab()
    }

    private fun snoozeTask(task: JSONObject) {
        try {
            val next = LocalDateTime.parse(task.getString("when").replace('T', ' '),
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")).plusMinutes(10)
            task.put("when", next.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")))
                .put("reminded", false).put("notification_shown", false)
            findPlan(task.optString("planId"))?.let { plan ->
                val end = LocalDateTime.parse(
                    plan.getString("date") + " " + plan.getString("end"),
                    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                ).plusMinutes(10)
                plan.put("date", next.toLocalDate().toString())
                    .put("start", next.format(DateTimeFormatter.ofPattern("HH:mm")))
                    .put("end", end.format(DateTimeFormatter.ofPattern("HH:mm")))
            }
            saveState()
            ReminderScheduler.schedule(this, task)
            renderTab()
        } catch (error: Exception) {
            toast("稍后提醒失败：${error.message}")
        }
    }

    private fun deleteReminder(task: JSONObject) {
        val tasks = state.optJSONArray("custom_tasks") ?: return
        val id = task.optString("id")
        state.put("custom_tasks", JSONArray(
            (0 until tasks.length()).mapNotNull { tasks.optJSONObject(it) }
                .filter { it.optString("id") != id }
        ))
        ReminderScheduler.cancel(this, id)
        saveState()
        renderTab()
    }

    private fun joinReminder(task: JSONObject) {
        if (task.optString("planId").isNotBlank()) return
        val whenText = task.optString("when").replace('T', ' ')
        val start = LocalDateTime.parse(whenText, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        val id = "plan_${System.currentTimeMillis()}"
        stateArray("plans").put(JSONObject()
            .put("id", id)
            .put("period", "day")
            .put("date", start.toLocalDate().toString())
            .put("start", start.format(DateTimeFormatter.ofPattern("HH:mm")))
            .put("end", start.plusMinutes(30).format(DateTimeFormatter.ofPattern("HH:mm")))
            .put("title", task.optString("title"))
            .put("detail", task.optString("note"))
            .put("done", task.optBoolean("done")))
        task.put("planId", id).put("reminded", true)
    }

    private fun reminderForPlan(planId: String): JSONObject? {
        val tasks = state.optJSONArray("custom_tasks") ?: return null
        for (index in 0 until tasks.length()) {
            val task = tasks.optJSONObject(index) ?: continue
            if (task.optString("planId") == planId) return task
        }
        return null
    }

    private fun findPlan(id: String): JSONObject? {
        if (id.isBlank()) return null
        val plans = state.optJSONArray("plans") ?: return null
        for (index in 0 until plans.length()) {
            val plan = plans.optJSONObject(index) ?: continue
            if (plan.optString("id") == id) return plan
        }
        return null
    }

    private fun scheduleReminders() {
        val tasks = state.optJSONArray("custom_tasks") ?: return
        for (index in 0 until tasks.length()) {
            val task = tasks.optJSONObject(index) ?: continue
            if (!task.optBoolean("done") && !task.optBoolean("reminded") &&
                !task.optBoolean("notification_shown")
            ) ReminderScheduler.schedule(this, task)
        }
    }

    private fun refreshHeader() {
        if (!::clockText.isInitialized) return
        val beijing = Plan.nowBeijing()
        val tokyo = Plan.nowTokyo()
        clockText.text = "北京（计划） ${beijing.format(DateTimeFormatter.ofPattern("HH:mm:ss"))}   " +
            "东京（对照） ${tokyo.format(DateTimeFormatter.ofPattern("HH:mm:ss"))}\n" +
            Plan.statusText(beijing, rounds)
        val today = beijing.toLocalDate()
        val done = state.optJSONObject("checkins")?.optJSONArray(today.toString())?.length() ?: 0
        progressText.text = "今日进度 $done/${rounds.size} 轮 · ${Plan.verdict(done)}"
        content.findViewWithTag<TextView>("focus_clock")?.text = focusClockText()
    }

    private fun updateFocus() {
        if (focusStartedAt == 0L || focusFinished) return
        if (focusElapsed + (System.currentTimeMillis() - focusStartedAt) / 1000 >= focusTotal) {
            focusElapsed = focusTotal
            focusStartedAt = 0
            focusFinished = true
            state.optJSONObject("settings")?.put("focus_elapsed", focusElapsed)
            saveState()
            toast("专注完成，休息一下再开下一轮。")
        }
    }

    private fun focusClockText(): String {
        val elapsed = minOf(focusTotal, focusElapsed +
            if (focusStartedAt == 0L) 0 else (System.currentTimeMillis() - focusStartedAt) / 1000)
        val seconds = if (focusMode == "down") focusTotal - elapsed else elapsed
        val hours = seconds / 3600
        val minutes = seconds % 3600 / 60
        val remainder = seconds % 60
        return if (hours > 0) "%02d:%02d:%02d".format(hours, minutes, remainder)
        else "%02d:%02d".format(minutes, remainder)
    }

    private fun toggleFocus() {
        if (focusFinished) {
            focusElapsed = 0
            focusFinished = false
        }
        if (focusStartedAt == 0L) focusStartedAt = System.currentTimeMillis()
        else {
            focusElapsed += (System.currentTimeMillis() - focusStartedAt) / 1000
            focusStartedAt = 0
        }
        saveFocusSettings()
        renderTab()
    }

    private fun setFocusMinutes(minutes: Int) {
        focusTotal = minutes * 60L
        focusElapsed = 0
        focusStartedAt = 0
        focusFinished = false
        saveFocusSettings()
        renderTab()
    }

    private fun loadFocusSettings() {
        val settings = state.optJSONObject("settings") ?: JSONObject().also { state.put("settings", it) }
        focusTotal = settings.optInt("focus_minutes", 50).coerceIn(1, 600) * 60L
        focusMode = settings.optString("focus_mode", "down").let { if (it == "up") "up" else "down" }
        focusElapsed = settings.optLong("focus_elapsed", 0).coerceIn(0, focusTotal)
    }

    private fun saveFocusSettings() {
        val settings = state.optJSONObject("settings") ?: JSONObject().also { state.put("settings", it) }
        settings.put("focus_minutes", (focusTotal / 60).toInt())
            .put("focus_mode", focusMode)
            .put("focus_elapsed", focusElapsed)
        saveState()
    }

    private fun startOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先允许 List 显示在其他应用上层。", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")))
            return
        }
        val intent = Intent(this, OverlayService::class.java)
            .putExtra(OverlayService.EXTRA_FOCUS_MINUTES, (focusTotal / 60).toInt())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
        moveTaskToBack(true)
    }

    private fun checkUpdatesOnLaunch() {
        checkUpdates(showErrors = false)
    }

    private fun checkUpdates(showErrors: Boolean) {
        updateStatus?.text = "正在连接 GitHub 检查更新…"
        Thread {
            try {
                val result = AndroidUpdater.check()
                runOnUiThread {
                    updateMessage = result.message
                    updateStatus?.text = updateMessage
                    if (result.available) {
                        AlertDialog.Builder(this)
                            .setTitle("发现 List 新版本 v${result.latestVersion}")
                            .setMessage("Release 中有可下载的 Android APK。打开下载页面获取安装包。")
                            .setNegativeButton("稍后", null)
                            .setPositiveButton("打开下载页") { _, _ ->
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.downloadUrl)))
                            }.show()
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    updateMessage = "检查更新失败：${error.message ?: "请稍后重试"}"
                    updateStatus?.text = updateMessage
                    if (showErrors) toast("检查更新失败：${error.message ?: "请稍后重试"}")
                }
            }
        }.start()
    }

    private fun migratePreviousCheckins() {
        val old = getSharedPreferences("list_state", MODE_PRIVATE)
        val checkins = state.optJSONObject("checkins") ?: JSONObject().also { state.put("checkins", it) }
        for ((name, value) in old.all) {
            if (!name.startsWith("checkin_") || value != true) continue
            val entry = name.removePrefix("checkin_")
            val split = entry.lastIndexOf('_')
            if (split <= 0) continue
            val date = entry.substring(0, split)
            val oldKey = entry.substring(split + 1)
            val key = when (oldKey) {
                "math1" -> "block1"
                "eng1" -> "block2"
                "pol" -> "block3"
                "it" -> "block4"
                "math2" -> "block5"
                else -> oldKey
            }
            val list = checkins.optJSONArray(date) ?: JSONArray().also { checkins.put(date, it) }
            if (!contains(list, key)) list.put(key)
        }
        old.getInt("focus_minutes", -1).takeIf { it > 0 }?.let {
            state.optJSONObject("settings")?.put("focus_minutes", it.coerceIn(1, 600))
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    private fun maybeCelebrate(date: String) {
        if (date != Plan.nowBeijing().toLocalDate().toString()) return
        val count = state.optJSONObject("checkins")?.optJSONArray(date)?.length() ?: 0
        if (count == 4 || count == 5 || count == 6) {
            toast(when (count) {
                6 -> "6 轮拉满！今天全部拿下。"
                5 -> "5 轮优秀！超过底线了。"
                else -> "4 轮达标！今天的底线守住了。"
            })
        }
    }

    private fun tenDayStart(date: LocalDate): LocalDate {
        val offset = ChronoUnit.DAYS.between(planStart, date).toInt()
        val group = Math.floorDiv(offset, 10)
        return planStart.plusDays((group * 10).toLong())
    }

    private fun shiftPlanRange(direction: Int) {
        selectedPlanDate = when (planPeriod) {
            "week" -> selectedPlanDate.plusWeeks(direction.toLong())
            "month" -> selectedPlanDate.plusMonths(direction.toLong())
            else -> selectedPlanDate.plusDays(direction * 10L)
        }
        renderTab()
    }

    private fun planPeriodForSave(): String = when (planPeriod) {
        "week" -> "week"
        "month" -> "month"
        else -> "day"
    }

    private fun readRounds(template: JSONObject): List<RoundDefinition> {
        val items = template.getJSONArray("rounds")
        return (0 until items.length()).map { index ->
            val item = items.getJSONObject(index)
            RoundDefinition(
                item.getString("key"), item.getString("title"),
                item.getString("start"), item.getString("end"),
                item.getString("task"), item.getString("standard"),
                item.optString("kind")
            )
        }
    }

    private fun stateArray(key: String): JSONArray =
        state.optJSONArray(key) ?: JSONArray().also { state.put(key, it) }

    private fun contains(array: JSONArray, value: String): Boolean =
        (0 until array.length()).any { array.optString(it) == value }

    private fun minutes(start: String, end: String): Long =
        ChronoUnit.MINUTES.between(LocalTime.parse(start), LocalTime.parse(end))

    private fun dateLabel(date: LocalDate): String =
        date.format(DateTimeFormatter.ofPattern("yyyy年M月d日 E", java.util.Locale.CHINA))

    private fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun card(title: String): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Color.rgb(255, 253, 248))
        }
        box.addView(label(title, 18f, Color.rgb(43, 43, 46), true))
        return box
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(3), 0, dp(3))
        }

    private fun button(text: String, action: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 13f
            setOnClickListener { action() }
        }

    private fun spacedParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(6)) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun saveState() {
        try {
            store.saveState(state)
        } catch (error: IOException) {
            toast("保存失败：${error.message ?: "请检查手机存储空间"}")
        }
        refreshHeader()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQUEST_EXPORT = 2
    }

    private fun showStartupError(error: Exception) {
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(label("List 无法加载本机计划或数据", 20f, Color.rgb(142, 47, 50), true))
            addView(label(error.message ?: error.javaClass.simpleName, 15f, Color.rgb(43, 43, 46)))
        })
    }
}
