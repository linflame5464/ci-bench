package me.weishu.kernelsu.ui.util

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.data.registry.ExpectedFile
import me.weishu.kernelsu.ksuApp
import me.weishu.kernelsu.ui.util.module.LatestVersionInfo
import okhttp3.Request

/**
 * @author weishu
 * @date 2023/6/22.
 */
suspend fun download(
    url: String,
    fileName: String,
    onDownloaded: (Uri) -> Unit = {},
    onDownloading: () -> Unit = {},
    onProgress: (Int) -> Unit = {},
    expected: ExpectedFile? = null,
    onFailed: (DownloadManager.DownloadState) -> Unit = {},
) {
    onDownloading()

    val downloadId = DownloadManager.enqueue(
        context = ksuApp,
        url = url,
        fileName = fileName,
        onCompleted = onDownloaded,
        expected = expected,
    )

    val finalState = DownloadManager.downloads
        .onEach { map -> map[downloadId]?.let { onProgress(it.progress) } }
        .first { map ->
            val status = map[downloadId]?.status
            status == DownloadManager.Status.COMPLETED ||
                status == DownloadManager.Status.FAILED
        }[downloadId]
    if (finalState?.status == DownloadManager.Status.FAILED) {
        withContext(Dispatchers.Main) { onFailed(finalState) }
    }
}

internal suspend fun isDownloadAvailable(uri: Uri): Boolean = withContext(Dispatchers.IO) {
    runCatching {
        ksuApp.contentResolver.openFileDescriptor(uri, "r").use { it != null }
    }.getOrDefault(false)
}

suspend fun checkNewVersion(): LatestVersionInfo = runCatching {
    // 这个 fork 的构建由自己的 CI 发在固定 tag `nightly` 上；不能用 releases/latest —— 那是
    // "最新正式版"，nightly 是 prerelease，永远拿不到。
    val url = "https://api.github.com/repos/linflame5464/ci-bench/releases/tags/nightly"
    val request = Request.Builder().url(url).build()
    val json = ksuApp.updateHttpClient.newCall(request).readJson(timeoutMillis = 5_000)
    val changelog = json.optString("body")

    // 补丁版本在文件名里（KernelSU_nightly_32753-release.apk）。滚动更新时旧资源可能还在，
    // 所以取 versionCode 最大的那个，而不是列表里的第一个。
    var best = LatestVersionInfo()
    val assets = json.getJSONArray("assets")
    for (i in 0 until assets.length()) {
        val asset = assets.getJSONObject(i)
        val name = asset.getString("name")
        if (!name.endsWith(".apk")) continue

        val match = Regex("_(\\d+)-").find(name) ?: continue
        val versionCode = match.groupValues[1].toIntOrNull() ?: continue
        if (versionCode > best.versionCode) {
            best = LatestVersionInfo(
                versionCode = versionCode,
                downloadUrl = asset.getString("browser_download_url"),
                changelog = changelog,
            )
        }
    }
    best
}.getOrElse {
    if (it is CancellationException) throw it
    LatestVersionInfo()
}
