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
 * 下载库的平台默认目录. 用户在设置中未指定 [me.him188.ani.app.data.models.preference.MediaCacheSettings.downloadLibraryDir] 时使用.
 */
interface DownloadLibraryDirProvider {
    val defaultDir: String
}

/**
 * 创建当前平台的 [LibraryFileLinker]. 硬链接与复制只在 JVM 平台上可用, 其余平台返回不支持的实现.
 */
expect fun createLibraryFileLinker(): LibraryFileLinker
