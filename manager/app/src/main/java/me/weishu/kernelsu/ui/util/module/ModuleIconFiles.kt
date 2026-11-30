package me.weishu.kernelsu.ui.util.module

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.weishu.kernelsu.ui.util.KsuCli

/**
 * Icon files a module ships inside its own directory.
 *
 * `module.prop` can point at one with `webuiIcon` / `actionIcon` (ksud resolves those to absolute
 * paths, see the module guide). When a module declares nothing, the conventional names below are
 * tried, so any module that ships an icon is shown with it -- the manager never needs to know the
 * module beforehand.
 */
object ModuleIconFiles {
    private const val MODULE_DIR = "/data/adb/modules"

    /** Conventional icon names, most specific first. */
    private val conventionalNames = listOf("icon.png", "icon.webp", "icon.jpg", "webroot/icon.png")

    /**
     * One `ls` over every module directory. `2>/dev/null` keeps the "no such file" noise of modules
     * without an icon out of the result.
     */
    private val listCommand =
        "ls -1d " + conventionalNames.joinToString(" ") { "$MODULE_DIR/*/$it" } + " 2>/dev/null"

    private val cache = LruCache<String, Bitmap>(24)

    /**
     * Icon file of every module in [moduleIds] that ships one, keyed by module id. A single root
     * shell call covers the whole list: the manager cannot read `/data/adb` on its own, so probing
     * per module while rendering would cost a shell round trip per list item.
     */
    suspend fun discoverPaths(moduleIds: Collection<String>): Map<String, String> =
        withContext(Dispatchers.IO) {
            if (moduleIds.isEmpty()) return@withContext emptyMap()
            val known = moduleIds.toSet()
            runCatching {
                val found = LinkedHashMap<String, String>()
                val ranks = HashMap<String, Int>()
                KsuCli.SHELL.newJob().add(listCommand).exec().out.forEach { line ->
                    val path = line.trim()
                    val rest = path.removePrefix("$MODULE_DIR/")
                    val id = rest.substringBefore('/')
                    if (id.isEmpty() || id !in known) return@forEach
                    // `ls` sorts the whole result, so the priority comes from [conventionalNames]
                    // rather than from the order the paths were printed in.
                    val rank = conventionalNames.indexOf(rest.substringAfter('/', ""))
                    if (rank < 0) return@forEach
                    val previous = ranks[id]
                    if (previous == null || rank < previous) {
                        ranks[id] = rank
                        found[id] = path
                    }
                }
                found
            }.getOrDefault(emptyMap())
        }

    /**
     * Bitmap of [path], read through the root shell and kept in [cache]. [cacheKey] must change
     * when the module changes (id + versionCode + path), so an updated module is read again.
     */
    fun loadBitmap(context: Context, path: String, cacheKey: String): Bitmap? {
        cache.get(cacheKey)?.let { if (!it.isRecycled) return it }
        val bitmap = Shortcut.loadShortcutBitmap(context, "su:$path") ?: return null
        cache.put(cacheKey, bitmap)
        return bitmap
    }
}
