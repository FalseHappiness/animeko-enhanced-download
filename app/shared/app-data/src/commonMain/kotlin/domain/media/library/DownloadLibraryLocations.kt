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
    }

    fun remove(cacheId: String) {
        if (cacheId !in current.value) return
        current.value = current.value - cacheId
    }

    fun replaceAll(map: Map<String, String>) {
        current.value = map
    }

    fun snapshot(): Map<String, String> = current.value
}
