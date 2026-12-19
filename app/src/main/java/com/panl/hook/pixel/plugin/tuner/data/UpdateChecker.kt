package com.panl.hook.pixel.plugin.tuner.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object GitHubProject {
    const val REPOSITORY_URL =
        "https://github.com/sakurakingfifth-debug/Pixel-Plugin-Tuner"
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/sakurakingfifth-debug/Pixel-Plugin-Tuner/releases/latest"
    private const val USER_AGENT = "Pixel-Plugin-Tuner"

    suspend fun checkForUpdates(currentVersion: String): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection)
                connection.requestMethod = "GET"
                connection.connectTimeout = 12_000
                connection.readTimeout = 15_000
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                connection.setRequestProperty("User-Agent", USER_AGENT)
                val status = connection.responseCode
                if (status == HttpURLConnection.HTTP_NOT_FOUND) {
                    return@withContext UpdateCheckResult.NoRelease(currentVersion)
                }
                if (status !in 200..299) {
                    return@withContext UpdateCheckResult.Error(
                        "GitHub API 暂时不可用（HTTP $status）",
                    )
                }
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val latestVersion = json.optString("tag_name")
                    .trim()
                    .removePrefix("v")
                    .removePrefix("V")
                if (latestVersion.isBlank()) {
                    return@withContext UpdateCheckResult.Error("GitHub Release 缺少版本号")
                }
                val releaseUrl = json.optString("html_url").ifBlank { REPOSITORY_URL }
                var apkUrl: String? = null
                var apkName: String? = null
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (index in 0 until assets.length()) {
                        val asset = assets.optJSONObject(index) ?: continue
                        val name = asset.optString("name")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url")
                            apkName = name
                            break
                        }
                    }
                }
                if (compareVersions(latestVersion, currentVersion) > 0) {
                    UpdateCheckResult.Available(
                        latestVersion = latestVersion,
                        currentVersion = currentVersion,
                        releaseUrl = releaseUrl,
                        downloadUrl = apkUrl,
                        releaseName = apkName,
                        releaseNotes = json.optString("body").trim(),
                    )
                } else {
                    UpdateCheckResult.UpToDate(
                        latestVersion = latestVersion,
                        currentVersion = currentVersion,
                        releaseNotes = json.optString("body").trim(),
                    )
                }
            } catch (error: IOException) {
                UpdateCheckResult.Error("网络连接失败：${error.message ?: "未知错误"}")
            } catch (error: Exception) {
                UpdateCheckResult.Error("检查更新失败：${error.message ?: "未知错误"}")
            } finally {
                connection?.disconnect()
            }
        }
}

sealed interface UpdateCheckResult {
    data class Available(
        val latestVersion: String,
        val currentVersion: String,
        val releaseUrl: String,
        val downloadUrl: String?,
        val releaseName: String?,
        val releaseNotes: String,
    ) : UpdateCheckResult

    data class UpToDate(
        val latestVersion: String,
        val currentVersion: String,
        val releaseNotes: String,
    ) : UpdateCheckResult

    data class NoRelease(val currentVersion: String) : UpdateCheckResult

    data class Error(val message: String) : UpdateCheckResult
}

internal fun compareVersions(left: String, right: String): Int {
    fun parts(value: String): List<Int> =
        value.trim().removePrefix("v").removePrefix("V")
            .split(Regex("[^0-9]+"))
            .filter { it.isNotEmpty() }
            .mapNotNull { it.toIntOrNull() }
    val a = parts(left)
    val b = parts(right)
    val length = maxOf(a.size, b.size)
    for (index in 0 until length) {
        val x = a.getOrElse(index) { 0 }
        val y = b.getOrElse(index) { 0 }
        if (x != y) return x.compareTo(y)
    }
    return 0
}
