package me.weishu.kernelsu.ui.util.module

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.data.registry.RegistryUrls
import me.weishu.kernelsu.ksuApp
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Bitmap cache for registry module icons, shared by the module page (which refills it on refresh)
 * and the registry page (which renders from it).
 *
 * The registry serves icons as content-hashed files, so a URL is immutable: an icon that changed
 * arrives under a new URL. That makes the URL the cache key and keeps a refresh incremental -- the
 * same URL is skipped, a changed icon is simply a cache miss.
 */
object RegistryIconCache {
    private const val MAX_ICON_BYTES = 512L * 1024
    private const val ICON_DECODE_PX = 192
    private val cache = LruCache<String, ImageBitmap>(128)

    private val client: OkHttpClient by lazy {
        // Icons are content-hashed registry assets: no redirects, registry origin only.
        ksuApp.okhttpClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    /** Already decoded icon of [url], if it is still in memory. */
    fun get(url: String): ImageBitmap? = cache.get(url)

    /** Icon of [url] from memory or the network; okhttp revalidates its own on-disk copy. */
    suspend fun load(url: String): ImageBitmap? {
        cache.get(url)?.let { return it }
        return withContext(Dispatchers.IO) { fetch(url) }?.also { cache.put(url, it) }
    }

    /**
     * Fills the cache for [urls], returning how many icons had to be decoded. URLs already in memory
     * are skipped, so calling this on every refresh only downloads icons the registry really changed.
     */
    suspend fun prefetch(urls: Collection<String>): Int = withContext(Dispatchers.IO) {
        var loaded = 0
        for (url in urls.distinct()) {
            if (cache.get(url) != null) continue
            val icon = fetch(url) ?: continue
            cache.put(url, icon)
            loaded++
        }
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
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sample = 1
                // Bound the larger side so very wide or tall images are downsampled too.
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= ICON_DECODE_PX) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?.asImageBitmap()
            }
        }.getOrNull()
    }
}
