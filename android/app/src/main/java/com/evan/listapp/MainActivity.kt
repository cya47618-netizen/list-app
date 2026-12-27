package com.evan.listapp

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import java.io.IOException

class MainActivity : Activity() {
    private lateinit var store: LocalStore
    private lateinit var webView: WebView
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingExport: String? = null
    private var pendingExportMimeType = "text/plain"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = LocalStore(this)
        try {
            val template = store.loadTemplate()
            val state = store.loadState()
            migratePreviousCheckins(state)
            store.ensureTenDayPlan(state, template)
            store.saveState(state)
        } catch (error: Exception) {
            showStartupError(error)
            return
        }

        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = true
        webView.addJavascriptInterface(AndroidWebBridge(this, store), "ListAndroid")
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (uri.scheme == "file") return false
                if (uri.scheme == "https" || uri.scheme == "http") {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (error: Exception) {
                        Toast.makeText(this@MainActivity, "无法打开链接：${error.message}", Toast.LENGTH_LONG).show()
                    }
                }
                return true
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = callback
                return try {
                    val intent = params?.createIntent()
                        ?: Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "application/json"
                        }
                    startActivityForResult(intent, REQUEST_FILE)
                    true
                } catch (_: Exception) {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = null
                    Toast.makeText(this@MainActivity, "无法打开计划文件选择器。", Toast.LENGTH_LONG).show()
                    false
                }
            }
        }
        setContentView(webView)
        webView.loadDataWithBaseURL(
            "file:///android_asset/",
            sharedPageWithBridge(),
            "text/html",
            "UTF-8",
            null
        )
    }

    internal fun requestDataExport(text: String): Boolean =
        requestExport(text, "text/plain", "List-记录.txt")

    internal fun requestPlanExport(text: String): Boolean =
        requestExport(text, "application/json", "plans.json")

    private fun requestExport(text: String, mimeType: String, fileName: String): Boolean {
        if (pendingExport != null) return false
        pendingExport = text
        pendingExportMimeType = mimeType
        runOnUiThread {
            try {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = mimeType
                    putExtra(Intent.EXTRA_TITLE, fileName)
                }
                startActivityForResult(intent, REQUEST_EXPORT)
            } catch (error: Exception) {
                pendingExport = null
                pendingExportMimeType = "text/plain"
                Toast.makeText(this, "无法打开文件保存窗口：${error.message}", Toast.LENGTH_LONG).show()
            }
        }
        return true
    }

    internal fun reloadSharedPage() {
        runOnUiThread {
            try {
                webView.loadDataWithBaseURL(
                    "file:///android_asset/",
                    sharedPageWithBridge(),
                    "text/html",
                    "UTF-8",
                    null
                )
            } catch (error: IOException) {
                Toast.makeText(this, "重新加载界面失败：${error.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    @Deprecated("Deprecated in Android API; retained for the document picker callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_FILE) {
            val result = if (resultCode == RESULT_OK && data?.data != null) {
                arrayOf(data.data!!)
            } else {
                null
            }
            fileChooserCallback?.onReceiveValue(result)
            fileChooserCallback = null
            return
        }
        if (requestCode == REQUEST_EXPORT) {
            val text = pendingExport
            val mimeType = pendingExportMimeType
            pendingExport = null
            pendingExportMimeType = "text/plain"
            if (resultCode != RESULT_OK || data?.data == null || text == null) return
            try {
                contentResolver.openOutputStream(data.data!!)?.bufferedWriter(Charsets.UTF_8).use { writer ->
                    if (writer == null) throw IOException("无法写入所选文件。")
                    writer.write(text)
                }
                Toast.makeText(
                    this,
                    if (mimeType == "application/json") "计划备份已导出。" else "记录已导出。",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (error: Exception) {
                Toast.makeText(this, "导出失败：${error.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }

    private fun sharedPageWithBridge(): String {
        val html = assets.open("index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val closeHead = html.indexOf("</head>", ignoreCase = true)
        if (closeHead < 0) throw IOException("共享界面缺少 head 区域。")
        return html.substring(0, closeHead) + BRIDGE_SCRIPT + html.substring(closeHead)
    }

    private fun migratePreviousCheckins(state: org.json.JSONObject) {
        val old = getSharedPreferences("list_state", MODE_PRIVATE)
        val checkins = state.optJSONObject("checkins")
            ?: org.json.JSONObject().also { state.put("checkins", it) }
        for ((name, value) in old.all) {
            if (!name.startsWith("checkin_") || value != true) continue
            val entry = name.removePrefix("checkin_")
            val split = entry.lastIndexOf('_')
            if (split <= 0) continue
            val date = entry.substring(0, split)
            val key = when (entry.substring(split + 1)) {
                "math1" -> "block1"
                "eng1" -> "block2"
                "pol" -> "block3"
                "it" -> "block4"
                "math2" -> "block5"
                else -> entry.substring(split + 1)
            }
            val day = checkins.optJSONArray(date)
                ?: org.json.JSONArray().also { checkins.put(date, it) }
            if ((0 until day.length()).none { day.optString(it) == key }) day.put(key)
        }
        val focusMinutes = old.getInt("focus_minutes", -1)
        if (focusMinutes > 0) {
            val settings = state.optJSONObject("settings")
                ?: org.json.JSONObject().also { state.put("settings", it) }
            settings.put("focus_minutes", focusMinutes.coerceIn(1, 600))
        }
    }

    private fun showStartupError(error: Exception) {
        setContentView(TextView(this).apply {
            text = "List 无法加载本机计划或数据。\n${error.message ?: error.javaClass.simpleName}"
            textSize = 16f
            setPadding(32, 32, 32, 32)
        })
    }

    companion object {
        private const val REQUEST_FILE = 31
        private const val REQUEST_EXPORT = 32

        private val BRIDGE_SCRIPT = """
            <script>
            (function () {
              var listNative = window.ListAndroid;
              var parse = function (text) { return JSON.parse(text); };
              window.pywebview = {api: {
                get_state: function () { return Promise.resolve(listNative.getState()); },
                save_state: function (text) { return Promise.resolve(listNative.saveState(text)); },
                get_plan_template: function () { return Promise.resolve(parse(listNative.getPlanTemplate())); },
                import_plan_template: function (text) { return Promise.resolve(parse(listNative.importPlanTemplate(text))); },
                get_app_version: function () { return Promise.resolve(listNative.getAppVersion()); },
                check_update: function () { return Promise.resolve(parse(listNative.checkUpdate())); },
                install_update: function (version) { return Promise.resolve(parse(listNative.installUpdate(version))); },
                get_autostart: function () { return Promise.resolve(listNative.getAutostart()); },
                set_autostart: function (enabled) { return Promise.resolve(listNative.setAutostart(enabled)); },
                set_status: function (text, subtitle, say) { listNative.setStatus(text, subtitle, say); },
                show_main: function () { listNative.showMain(); },
                quit_app: function () { return Promise.resolve(listNative.quitApp()); },
                reload_app: function () { return listNative.reloadApp(); },
                export_data: function (text) { return Promise.resolve(listNative.exportData(text)); },
                export_plan_template: function (text) { return Promise.resolve(listNative.exportPlanTemplate(text)); }
              };};
              document.addEventListener("DOMContentLoaded", function () {
                window.dispatchEvent(new Event("pywebviewready"));
              }, {once: true});
            })();
            </script>
        """.trimIndent()
    }
}
