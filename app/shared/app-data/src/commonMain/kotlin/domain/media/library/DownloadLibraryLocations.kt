/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.domain.media.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString

/**
 * 记录"某个缓存现在对应下载库里的哪个文件".
 *
 * 下载完成后视频会被移动到下载库并按剧集命名, 原始缓存路径不再存在. 播放器需要拿到真实可读路径,
 * 因此在内存里维护这份映射, 让 [me.him188.ani.app.domain.media.cache.MediaCache.getCachedMedia] 直接返回下载库里的文件.
 *
 * 这是进程内状态, 进程重启后由 [DownloadLibraryManager] 重建.
 */
object DownloadLibraryLocations {
    private val current = MutableStateFlow<Map<String, String>>(emptyMap())

    /** `cacheId` 对应的下载库文件路径, 未整理过时为 `null`. */
    fun pathFor(cacheId: String): String? = current.value[cacheId]

    fun put(cacheId: String, path: String) {
        val map = current.value
        if (map[cacheId] == path) return
        current.value = map + (cacheId to path)
        persist()
    }

    fun remove(cacheId: String) {
        if (cacheId !in current.value) return
        current.value = current.value - cacheId
        persist()
    }

    fun replaceAll(map: Map<String, String>) {
        current.value = map
    }

    fun snapshot(): Map<String, String> = current.value

    /**
     * 下载库根目录 (规范化后的绝对路径). 缓存清理时不能碰这些目录里的任何文件.
     *
     * 用户经常把下载库直接指向 `.../files/Movies/web-m3u` 这类缓存目录, 若不加保护,
     * 清理"未匹配缓存"时会把已经整理好的番剧文件夹当成垃圾整目录删掉, 表现为下载好的视频"损坏"或消失.
     */
    private val roots = MutableStateFlow<Set<String>>(emptySet())

    fun setProtectedRoots(newRoots: Collection<String>) {
        val normalized = newRoots.filter { it.isNotBlank() }.map { it.normalizedPath() }.toSet()
        if (roots.value == normalized) return
        roots.value = normalized
    }

    fun isProtectedPath(path: String): Boolean {
        val normalized = path.normalizedPath()
        return roots.value.any { root ->
            normalized == root || normalized.startsWith(if (root.endsWith('/')) root else "$root/")
        }
    }

    private fun String.normalizedPath(): String = trimEnd('/', '\\').replace('\\', '/')

    // ---- 持久化 ----

    /**
     * 映射文件所在的磁盘路径. 内容是一行一条 `cacheId<TAB>绝对路径`, 只在本进程内读写.
     *
     * 进程重启后如果没有这份文件, 播放会回落到已经被移走的缓存路径, 表现为"下载好了却播不了",
     * 所以每次写入都要落盘, 启动时先读回来再逐条回查.
     */
    private var storePath: String? = null

    fun attachStore(path: String) {
        if (storePath == path) return
        storePath = path
        load()
    }

    private fun load() {
        val file = storePath ?: return
        val path = Path(file)
        if (!SystemFileSystem.exists(path)) return
        val loaded = try {
            SystemFileSystem.source(path).buffered().use { it.readString() }
        } catch (_: Exception) {
            return
        }
        val map = LinkedHashMap<String, String>()
        for (line in loaded.lineSequence()) {
            if (line.isBlank()) continue
            val index = line.indexOf('\t')
            if (index <= 0) continue
            map[line.substring(0, index)] = line.substring(index + 1)
        }
        if (map.isEmpty()) return
        current.value = current.value + map
    }

    private fun persist() {
        val file = storePath ?: return
        try {
            val path = Path(file)
            path.parent?.let { parent ->
                if (!SystemFileSystem.exists(parent)) SystemFileSystem.createDirectories(parent)
            }
            val content = current.value.entries.joinToString("\n") { "${it.key}\t${it.value}" }
            SystemFileSystem.sink(path).buffered().use { it.writeString(content) }
        } catch (_: Exception) {
            // 写不了就退化为内存映射, 不影响主流程
        }
    }
}
