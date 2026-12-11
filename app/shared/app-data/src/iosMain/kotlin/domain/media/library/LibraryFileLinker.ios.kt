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
 * iOS 沙盒不允许把文件写到用户可见的下载目录, 因此不提供下载库整理.
 */
actual fun createLibraryFileLinker(): LibraryFileLinker = object : LibraryFileLinker {
    override suspend fun linkOrCopy(
        sourcePath: String,
        targetPath: String,
        preferHardLink: Boolean,
    ): LibraryLinkResult = LibraryLinkResult.Failed("Download library is not supported on iOS")

    override suspend fun moveFile(sourcePath: String, targetPath: String): LibraryLinkResult =
        LibraryLinkResult.Failed("Download library is not supported on iOS")

    override suspend fun writeText(targetPath: String, content: String): Boolean = false

    override suspend fun ensureDirectory(path: String): Boolean = false

    override suspend fun deleteFile(path: String): Boolean = false

    override suspend fun probeVideo(path: String, expectedExtension: String, expectedBytes: Long, deep: Boolean): VideoProbeResult =
        VideoProbeResult(false, 0L, "Download library is not supported on iOS")
}
