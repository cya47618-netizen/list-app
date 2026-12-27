package com.evan.listapp

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.webkit.JavascriptInterface
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class AndroidWebBridge(
    private val activity: MainActivity,
    private val store: LocalStore
) {
    private val dataLock = Any()

    @JavascriptInterface
    fun getState(): String = synchronized(dataLock) { store.loadState().toString() }

    @JavascriptInterface
    fun saveState(text: String): Boolean {
        return try {
            val parsed = JSONObject(text)
            synchronized(dataLock) { store.saveState(parsed) }
            true
        } catch (_: JSONException) {
            false
        } catch (_: IOException) {
            false
        }
    }

    @JavascriptInterface
    fun getPlanTemplate(): String = synchronized(dataLock) { store.loadTemplate().toString() }

    @JavascriptInterface
    fun importPlanTemplate(text: String): String {
        return try {
            synchronized(dataLock) { store.importTemplate(text) }
            JSONObject().put("ok", true).toString()
        } catch (error: IOException) {
            JSONObject().put("ok", false)
                .put("message", error.message ?: "计划文件无法导入。").toString()
        } catch (error: JSONException) {
            JSONObject().put("ok", false)
                .put("message", error.message ?: "计划文件格式无效。").toString()
        }
    }

    @JavascriptInterface
    fun getAppVersion(): String = BuildConfig.VERSION_NAME

    @JavascriptInterface
    fun checkUpdate(): String = try {
        val result = AndroidUpdater.check()
        JSONObject()
            .put("status", if (result.available) "available" else if (result.latestVersion == null) "unreleased" else "current")
            .put("current_version", result.currentVersion)
            .put("latest_version", result.latestVersion)
            .put("message", result.message)
            .toString()
    } catch (error: Exception) {
        JSONObject()
            .put("status", "error")
            .put("current_version", BuildConfig.VERSION_NAME)
            .put("message", error.message ?: "GitHub 更新检查失败。")
            .toString()
    }

    @JavascriptInterface
    fun installUpdate(version: String): String {
        return try {
            val result = AndroidUpdater.check()
            if (!result.available || result.latestVersion != version || result.downloadUrl.isNullOrBlank()) {
                JSONObject().put("ok", false).put("message", "更新版本已变化，请重新检查。").toString()
            } else if (!openExternal(result.downloadUrl)) {
                JSONObject().put("ok", false).put("message", "无法打开 GitHub 下载页。").toString()
            } else {
                JSONObject().put("ok", true)
                    .put("keep_open", true)
                    .put("message", "已打开 GitHub APK 下载页；安装需由 Android 系统确认。")
                    .toString()
            }
        } catch (error: Exception) {
            JSONObject().put("ok", false)
                .put("message", error.message ?: "更新下载页无法打开。").toString()
        }
    }

    @JavascriptInterface
    fun getAutostart(): Boolean = false

    @JavascriptInterface
    fun setAutostart(@Suppress("UNUSED_PARAMETER") enabled: Boolean): Boolean = false

    @JavascriptInterface
    fun setStatus(
        @Suppress("UNUSED_PARAMETER") text: String,
        @Suppress("UNUSED_PARAMETER") subtitle: String,
        @Suppress("UNUSED_PARAMETER") say: String
    ) = Unit

    @JavascriptInterface
    fun showMain() = Unit

    @JavascriptInterface
    fun quitApp(): Boolean {
        activity.runOnUiThread { activity.finish() }
        return true
    }

    @JavascriptInterface
    fun reloadApp(): Boolean {
        activity.reloadSharedPage()
        return true
    }

    @JavascriptInterface
    fun exportData(text: String): Boolean = activity.requestDataExport(text)

    @JavascriptInterface
    fun exportPlanTemplate(text: String): Boolean = activity.requestPlanExport(text)

    private fun openExternal(url: String): Boolean {
        val opened = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        activity.runOnUiThread {
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                opened.set(true)
            } catch (_: ActivityNotFoundException) {
                opened.set(false)
            } finally {
                latch.countDown()
            }
        }
        return latch.await(5, TimeUnit.SECONDS) && opened.get()
    }
}
