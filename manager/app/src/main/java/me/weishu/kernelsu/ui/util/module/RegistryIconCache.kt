package me.weishu.kernelsu.ui.util.module

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.data.registry.RegistryUrls
import me.weishu.kernelsu.ksuApp
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Bitmap cache for registry module icons, shared by the module page and the registry page.
 *
 * Two layers:
 * - memory: decoded bitmaps, keyed by URL;
 * - disk: the downloaded bytes, keyed by the SHA-256 of the URL, so the module page still shows its
 *   icons after a restart **without any network access**.
 *
 * The registry serves icons as content-hashed files, so a URL is immutable: an icon that changed
 * arrives under a new URL. That makes the URL the cache key and keeps a refresh incremental -- the
 * same URL is skipped, a changed icon is simply a cache miss.
 *
 * Only [load] and [prefetch] touch the network, and the module page calls them exclusively from its
 * manual "refresh icons" action ([me.weishu.kernelsu.ui.viewmodel.ModuleViewModel.refreshRegistryIcons]).
 * Rendering uses [get] / [loadCached], which never open a connection.
 */
object RegistryIconCache {
    private const val MAX_ICON_BYTES = 512L * 1024
    private const val ICON_DECODE_PX = 192
    private const val DISK_DIR = "registry-icons"
    private val cache = LruCache<String, ImageBitmap>(128)

    private val client: OkHttpClient by lazy {
        // Icons are content-hashed registry assets: no redirects, registry origin only.
        ksuApp.okhttpClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    /** Already decoded icon of [url], if it is still in memory. */
    fun get(url: String): ImageBitmap? = cache.get(url)

    /**
     * Compose state bumped after a refresh brought in new bitmaps. A row that resolved to "no icon"
     * before the manual refresh keeps the same URL, so without this its [loadCached] would never run
     * again and the freshly downloaded icon would stay invisible.
     */
    var revision by mutableIntStateOf(0)
        private set

    /**
     * Icon of [url] from memory or the on-disk copy; **never** from the network. This is what the
     * module list renders with, so a plain refresh stays local.
     */
    suspend fun loadCached(url: String): ImageBitmap? {
        cache.get(url)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                diskFile(url).takeIf { it.isFile }?.readBytes()?.let(::decode)
            }.getOrNull()
        }?.also { cache.put(url, it) }
    }

    /** Icon of [url] from memory or the network; okhttp revalidates its own on-disk copy. */
    suspend fun load(url: String): ImageBitmap? {
        cache.get(url)?.let { return it }
        return withContext(Dispatchers.IO) { fetch(url) }?.also { cache.put(url, it) }
    }

    /**
     * Fills the cache for [urls], returning how many icons had to be downloaded and decoded. URLs
     * already in memory are skipped, so calling this again only downloads icons that really changed.
     */
    suspend fun prefetch(urls: Collection<String>): Int = withContext(Dispatchers.IO) {
        var loaded = 0
        for (url in urls.distinct()) {
            if (cache.get(url) != null) continue
            val icon = fetch(url) ?: continue
            cache.put(url, icon)
            loaded++
        }
        if (loaded > 0) revision++
        loaded
    }

    private fun fetch(url: String): ImageBitmap? {
        if (!RegistryUrls.isAllowedRestrictedResource(url, RegistryUrls.DEFAULT_BASE_URL)) return null
        return runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val source = resp.body.source()
                if (source.request(MAX_ICON_BYTES + 1)) return null
                val bytes = source.readByteArray()
                decode(bytes)?.also { diskFile(url).store(bytes) }
            }
        }.getOrNull()
    }

    private fun decode(bytes: ByteArray): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        // Bound the larger side so very wide or tall images are downsampled too.
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= ICON_DECODE_PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.asImageBitmap()
    }

    private fun diskFile(url: String): File {
        val name = sha256Hex(url) + ".img"
        return File(File(ksuApp.cacheDir, DISK_DIR), name)
    }

    private fun File.store(bytes: ByteArray) {
        runCatching {
            parentFile?.mkdirs()
            writeBytes(bytes)
        }
    }

    private fun sha256Hex(value: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            out.append("0123456789abcdef"[v ushr 4]).append("0123456789abcdef"[v and 0xF])
        }
        return out.toString()
    }
}
