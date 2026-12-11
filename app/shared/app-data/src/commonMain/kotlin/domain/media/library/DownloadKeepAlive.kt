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
 * 下载进行时保持进程存活, 并在系统通知里显示下载进度.
 *
 * 安卓上系统会在应用退到后台后限制甚至冻结进程, 导致下载变慢或干脆停住; 用前台服务顶住,
 * 顺便把进度放进通知栏, 用户切出去也能看到还剩多少.
 */
interface DownloadKeepAlive {
    /**
     * @param activeCount 正在下载(含排队)的集数, 为 0 时应当收起通知并结束前台服务
     * @param completedCount 已完成的集数
     * @param totalCount 全部集数
     */
    fun update(activeCount: Int, completedCount: Int, totalCount: Int)
}

/**
 * 平台实现的挂载点, 应用启动时由各平台注册; 没有注册时什么也不做.
 */
object DownloadKeepAliveHolder {
    @Volatile
    var impl: DownloadKeepAlive? = null
}
