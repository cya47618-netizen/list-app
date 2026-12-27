package com.evan.listapp

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class UpdateCheck(
    val currentVersion: String,
    val latestVersion: String?,
    val downloadUrl: String?,
    val message: String
) {
    val available: Boolean
        get() = latestVersion != null && downloadUrl != null
}

object AndroidUpdater {
    private const val RELEASE_API =
        "https://api.github.com/repos/cya47618-netizen/list-app/releases/latest"

    fun check(currentVersion: String = BuildConfig.VERSION_NAME): UpdateCheck {
        val connection = URL(RELEASE_API).openConnection() as HttpURLConnection
        connection.connectTimeout = 12_000
        connection.readTimeout = 12_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "List-Android-Updater")
        return try {
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_FOUND) {
                return UpdateCheck(currentVersion, null, null, "GitHub 还没有发布版本。")
            }
            if (status !in 200..299) {
                throw IllegalStateException("GitHub 返回 HTTP $status。")
            }
            val release = connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                JSONObject(it.readText())
            }
            val tag = release.optString("tag_name").removePrefix("v")
            if (compareVersions(tag, currentVersion) <= 0) {
                UpdateCheck(currentVersion, tag, null, "当前已是最新版本。")
            } else {
                val assets = release.optJSONArray("assets")
                    ?: throw IllegalStateException("Release 没有 APK 安装包。")
                val asset = (0 until assets.length())
                    .mapNotNull { assets.optJSONObject(it) }
                    .firstOrNull { it.optString("name") == "List.apk" }
                    ?: throw IllegalStateException("此版本缺少 List.apk。")
                val digest = asset.optString("digest")
                val download = asset.optString("browser_download_url")
                if (!digest.matches(Regex("(?i)^sha256:[0-9a-f]{64}$")) ||
                    !download.startsWith("https://github.com/")
                ) {
                    throw IllegalStateException("APK 缺少可信的 SHA-256 校验信息。")
                }
                UpdateCheck(currentVersion, tag, download, "发现新版本 v$tag。")
            }
        } finally {
            connection.disconnect()
        }
    }

    internal fun compareVersions(left: String, right: String): Int {
        fun parts(value: String): List<Int> {
            val match = Regex("^\\d+\\.\\d+\\.\\d+$").matchEntire(value)
                ?: throw IllegalArgumentException("版本号格式无效。")
            return match.value.split(".").map(String::toInt)
        }
        val a = parts(left)
        val b = parts(right)
        for (index in a.indices) {
            if (a[index] != b[index]) return a[index].compareTo(b[index])
        }
        return 0
    }
}
