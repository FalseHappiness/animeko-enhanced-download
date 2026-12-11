/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.domain.media.library

/**
 * 下载通知里一集的进度, 只包含还没下载完的集.
 */
data class DownloadProgressItem(
    val title: String,
    /** 0..100, 未知进度时取 0. */
    val percent: Int,
    val paused: Boolean,
)

/**
 * 一次通知刷新所需的全部信息.
 */
data class DownloadProgressState(
    val activeCount: Int,
    val completedCount: Int,
    val totalCount: Int,
    /** 整体进度 0..100, 按每一集的进度平均. */
    val overallPercent: Int,
    /** 每秒字节数, 未知时为 `null`. */
    val speedBytesPerSecond: Long?,
    /** 未完成的集, 按进度从高到低. */
    val items: List<DownloadProgressItem>,
) {
    val isIdle: Boolean get() = activeCount == 0
}

/**
 * 下载进行时保持进程存活, 并在系统通知里显示下载进度.
 *
 * 安卓上系统会在应用退到后台后限制甚至冻结进程, 导致下载变慢或干脆停住; 用前台服务顶住,
 * 顺便把进度放进通知栏, 用户切出去也能看到总进度和每一集的进度.
 */
interface DownloadKeepAlive {
    fun update(state: DownloadProgressState)
}

/**
 * 平台实现的挂载点, 应用启动时由各平台注册; 没有注册时什么也不做.
 */
object DownloadKeepAliveHolder {
    @Volatile
    var impl: DownloadKeepAlive? = null
}
