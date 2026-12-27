package com.evan.listapp

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId

class LocalStore(context: Context) {
    private val appContext = context.applicationContext
    private val dataDir = File(appContext.filesDir, "data")
    private val stateFile = AtomicFile(File(dataDir, "state.json"))
    private val templateFile = File(dataDir, "plans.json")

    @Throws(IOException::class, JSONException::class)
    fun loadTemplate(): JSONObject {
        if (!templateFile.exists()) {
            val template = appContext.assets.open("plans.example.json").bufferedReader().use {
                JSONObject(it.readText())
            }
            template.put("start_date", LocalDate.now(ZoneId.of("Asia/Shanghai")).toString())
            writeText(templateFile, template.toString(2))
        }
        val template = try {
            JSONObject(templateFile.readText(Charsets.UTF_8))
        } catch (error: JSONException) {
            throw IOException("本机计划配置无法读取；原文件未修改。", error)
        }
        validateTemplate(template)
        return template
    }

    @Throws(IOException::class, JSONException::class)
    fun importTemplate(text: String) {
        val template = try {
            JSONObject(text)
        } catch (error: JSONException) {
            throw IOException("计划文件不是有效的 JSON。", error)
        }
        validateTemplate(template)

        val state = loadState()
        removeGeneratedPlans(state)
        ensureTenDayPlan(state, template)
        saveState(state)
        writeText(templateFile, template.toString(2))
    }

    @Throws(IOException::class, JSONException::class)
    fun loadState(): JSONObject {
        if (!File(dataDir, "state.json").exists()) return newState()
        return try {
            JSONObject(stateFile.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
        } catch (error: JSONException) {
            throw IOException("本机打卡数据无法读取；原文件未修改。", error)
        }
    }

    @Throws(IOException::class)
    fun saveState(state: JSONObject) {
        dataDir.mkdirs()
        var stream: java.io.FileOutputStream? = null
        try {
            stream = stateFile.startWrite()
            stream.write(state.toString(2).toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            stateFile.finishWrite(stream)
        } catch (error: IOException) {
            if (stream != null) stateFile.failWrite(stream)
            throw error
        }
    }

    fun ensureTenDayPlan(state: JSONObject, template: JSONObject) {
        val templateId = template.getString("template_id")
        val existingImports = state.optJSONArray("plan_imports") ?: JSONArray().also {
            state.put("plan_imports", it)
        }
        if ((0 until existingImports.length()).any { existingImports.optString(it) == templateId }) return
        removeGeneratedPlans(state)
        val imported = JSONArray()
        state.put("plan_imports", imported)

        val plans = state.optJSONArray("plans") ?: JSONArray().also { state.put("plans", it) }
        val start = LocalDate.parse(template.getString("start_date"))
        val rounds = template.getJSONArray("rounds")
        val days = template.getJSONArray("days")
        for (dayIndex in 0 until days.length()) {
            val day = days.getJSONObject(dayIndex)
            val date = start.plusDays(dayIndex.toLong()).toString()
            val overrides = day.optJSONObject("overrides") ?: JSONObject()
            for (roundIndex in 0 until rounds.length()) {
                val round = rounds.getJSONObject(roundIndex)
                val key = round.getString("key")
                val override = overrides.optJSONObject(key) ?: JSONObject()
                val task = if (round.optString("kind") == "review" && day.has("review")) {
                    day.getString("review")
                } else {
                    round.getString("task")
                }
                plans.put(JSONObject()
                    .put("id", "${templateId}_${date}_$key")
                    .put("importId", templateId)
                    .put("period", "day")
                    .put("date", date)
                    .put("roundKey", key)
                    .put("start", override.optString("start", round.getString("start")))
                    .put("end", override.optString("end", round.getString("end")))
                    .put("title", override.optString("title", round.getString("title")))
                    .put("detail", override.optString("task", task))
                    .put("task", override.optString("task", task))
                    .put("standard", override.optString("standard", round.getString("standard")))
                    .put("kind", round.optString("kind"))
                    .put("done", false))
            }
        }
        imported.put(templateId)
    }

    private fun removeGeneratedPlans(state: JSONObject) {
        val plans = state.optJSONArray("plans") ?: JSONArray()
        val retained = JSONArray()
        for (index in 0 until plans.length()) {
            val plan = plans.optJSONObject(index) ?: continue
            if (!plan.has("importId")) retained.put(plan)
        }
        state.put("plans", retained)
        state.put("plan_imports", JSONArray())
    }

    private fun validateTemplate(template: JSONObject) {
        val rounds = template.optJSONArray("rounds")
        val days = template.optJSONArray("days")
        if (template.optString("template_id").isBlank() || rounds == null || rounds.length() == 0 ||
            days == null || days.length() != 10 || template.optJSONArray("subjects") == null
        ) {
            throw IOException("本机计划配置格式无效；需要轮次、科目和 10 天安排。")
        }
        try {
            LocalDate.parse(template.getString("start_date"))
            val keys = mutableSetOf<String>()
            for (i in 0 until rounds.length()) {
                val round = rounds.getJSONObject(i)
                val key = round.getString("key")
                if (!keys.add(key)) throw IOException("本机计划轮次标识重复。")
                for (field in listOf("title", "task", "standard")) {
                    if (round.getString(field).isBlank()) {
                        throw IOException("本机计划轮次缺少必要内容：$field")
                    }
                }
                val start = java.time.LocalTime.parse(round.getString("start"))
                val end = java.time.LocalTime.parse(round.getString("end"))
                if (!start.isBefore(end)) {
                    throw IOException("本机计划轮次内容无效。")
                }
            }
            for (i in 0 until days.length()) {
                val day = days.getJSONObject(i)
                if (day.has("overrides") && day.optJSONObject("overrides") == null) {
                    throw IOException("本机每日计划覆盖配置无效。")
                }
                val overrides = day.optJSONObject("overrides") ?: JSONObject()
                val overrideKeys = overrides.keys()
                while (overrideKeys.hasNext()) {
                    val key = overrideKeys.next()
                    val override = overrides.optJSONObject(key)
                        ?: throw IOException("本机计划轮次覆盖项格式无效。")
                    if (key !in keys) throw IOException("本机每日计划包含未知轮次。")
                    for (field in listOf("title", "task", "standard", "start", "end")) {
                        if (override.has(field) && override.optString(field).isBlank()) {
                            throw IOException("本机计划覆盖项无效：$field")
                        }
                    }
                }
            }
            val subjects = template.getJSONArray("subjects")
            for (i in 0 until subjects.length()) {
                val subject = subjects.getJSONObject(i)
                val subjectKeys = subject.getJSONArray("keys")
                if (subject.getString("label").isBlank()) {
                    throw IOException("本机科目名称不能为空。")
                }
                for (j in 0 until subjectKeys.length()) {
                    if (subjectKeys.optString(j) !in keys) {
                        throw IOException("本科目统计配置包含未知轮次。")
                    }
                }
                if (subject.optString("rotation_key").isNotBlank() &&
                    subject.optString("rotation_key") !in keys
                ) {
                    throw IOException("轮换统计配置引用了未知轮次。")
                }
            }
        } catch (error: JSONException) {
            throw IOException("本机计划配置缺少必要字段。", error)
        } catch (error: java.time.DateTimeException) {
            throw IOException("本机计划日期或时间格式无效。", error)
        }
    }

    private fun writeText(file: File, text: String) {
        dataDir.mkdirs()
        val temporary = File(dataDir, ".${file.name}.tmp")
        try {
            temporary.writeText(text, Charsets.UTF_8)
            if (!temporary.renameTo(file)) throw IOException("无法保存本机计划配置。")
        } finally {
            temporary.delete()
        }
    }

    companion object {
        fun newState(): JSONObject = JSONObject()
            .put("checkins", JSONObject())
            .put("custom_tasks", JSONArray())
            .put("plans", JSONArray())
            .put("plan_imports", JSONArray())
            .put("study_log", JSONObject())
            .put("slot_notes", JSONObject())
            .put("settings", JSONObject().put("focus_minutes", 50).put("focus_mode", "down"))
    }
}
