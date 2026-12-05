/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.domain.media.library

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.him188.ani.utils.coroutines.IO_
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Android 与桌面端共用的 [LibraryFileLinker] 实现.
 *
 * 硬链接优先: 下载库与缓存通常位于同一分区 (桌面端下载库甚至可以就指向缓存目录),
 * 硬链接不复制数据, 秒级完成且不占额外空间; 跨分区或文件系统不支持硬链接 (例如 FAT32、部分 FUSE 挂载) 时自动退回复制.
 */
class JvmLibraryFileLinker : LibraryFileLinker {
    override suspend fun linkOrCopy(
        sourcePath: String,
        targetPath: String,
        preferHardLink: Boolean,
    ): LibraryLinkResult = withContext(Dispatchers.IO_) {
        try {
            val source: Path = Paths.get(sourcePath)
            val target: Path = Paths.get(targetPath)
            if (!Files.exists(source)) {
                return@withContext LibraryLinkResult.Failed("源文件不存在: $sourcePath")
            }

            target.parent?.let { Files.createDirectories(it) }

            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                val sameSize = runCatching { Files.size(target) == Files.size(source) }.getOrDefault(false)
                if (sameSize) return@withContext LibraryLinkResult.AlreadyPresent
                return@withContext LibraryLinkResult.Conflict
            }

            if (preferHardLink) {
                val linked = runCatching {
                    Files.createLink(target, Files.toRealPath(source))
                }.isSuccess
                if (linked) return@withContext LibraryLinkResult.Linked
            }

            Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES)
            LibraryLinkResult.Copied
        } catch (e: Exception) {
            LibraryLinkResult.Failed(e.message ?: e::class.simpleName)
        }
    }

    override suspend fun writeText(targetPath: String, content: String): Boolean = withContext(Dispatchers.IO_) {
        try {
            val target: Path = Paths.get(targetPath)
            target.parent?.let { Files.createDirectories(it) }
            Files.write(
                target,
                content.toByteArray(Charsets.UTF_8),
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING,
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun ensureDirectory(path: String): Boolean = withContext(Dispatchers.IO_) {
        try {
            val dir: Path = Paths.get(path)
            Files.createDirectories(dir)
            Files.isDirectory(dir) && Files.isWritable(dir)
        } catch (e: Exception) {
            false
        }
    }
}

actual fun createLibraryFileLinker(): LibraryFileLinker = JvmLibraryFileLinker()
