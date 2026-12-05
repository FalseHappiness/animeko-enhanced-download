/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.data.models.preference

import kotlinx.serialization.Serializable

/**
 * 下载库的目录结构.
 *
 * - [GROUP_BY_SOURCE]: 按番剧与来源分文件夹, 适合人工浏览、排序与复制.
 * - [MEDIA_CENTER]: 按番剧与 Season 分文件夹, 并生成 Kodi/Jellyfin/Emby 可识别的文件名与 NFO.
 *
 * 具体的目录与文件名规则见 [me.him188.ani.app.domain.media.library.DownloadLibraryPaths].
 */
@Serializable
enum class DownloadLibraryLayoutMode {
    GROUP_BY_SOURCE,
    MEDIA_CENTER,
}

/**
 * 下载库中视频文件的命名方式.
 *
 * 目录结构本身与命名方式无关, 见 [DownloadLibraryLayoutMode] 与 [me.him188.ani.app.domain.media.library.DownloadLibraryPaths].
 */
@Serializable
enum class DownloadLibraryNamingMode {
    /**
     * 只使用补零的集数, 例如 `01.mkv`. 适合只看画面、不关心剧集标题的场景.
     */
    EPISODE_SORT_ONLY,

    /**
     * 集数加剧集名称, 例如 `01 第一话 孤独摇滚.mkv`. 集名缺失时退化为 `01.mkv`.
     */
    EPISODE_SORT_AND_NAME,
}
