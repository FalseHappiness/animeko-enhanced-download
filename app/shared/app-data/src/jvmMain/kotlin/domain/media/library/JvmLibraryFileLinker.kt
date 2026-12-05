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
                    Files.createLink(target, source.toRealPath())
                }.isSuccess
                if (linked) return@withContext LibraryLinkResult.Linked
            }

            Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES)
            LibraryLinkResult.Copied
        } catch (e: Exception) {
            LibraryLinkResult.Failed(e.message ?: e::class.simpleName)
        }
    }

    override suspend fun moveFile(sourcePath: String, targetPath: String): LibraryLinkResult =
        withContext(Dispatchers.IO_) {
            try {
                val source: Path = Paths.get(sourcePath)
                val target: Path = Paths.get(targetPath)
                if (!Files.exists(source)) return@withContext LibraryLinkResult.Failed("源文件不存在: $sourcePath")
                // 源和目标就是同一个文件时不能"移动", 否则会把自己删掉
                if (runCatching { Files.isSameFile(source, target) }.getOrDefault(false)) {
                    return@withContext LibraryLinkResult.AlreadyPresent
                }
                target.parent?.let { Files.createDirectories(it) }

                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    val sameSize = runCatching { Files.size(target) == Files.size(source) }.getOrDefault(false)
                    if (sameSize) {
                        // 目标已就绪, 源文件是多余的一份, 直接删掉
                        runCatching { Files.delete(source) }
                        return@withContext LibraryLinkResult.AlreadyPresent
                    }
                    return@withContext LibraryLinkResult.Conflict
                }

                val moved = runCatching {
                    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
                }.isSuccess
                if (moved) return@withContext LibraryLinkResult.Moved

                // 跨分区: 复制后删除源
                val retried = runCatching {
                    Files.move(source, target)
                }.isSuccess
                if (retried) return@withContext LibraryLinkResult.Moved

                Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES)
                runCatching { Files.delete(source) }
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

    override suspend fun deleteFile(path: String): Boolean = withContext(Dispatchers.IO_) {
        try {
            val file: Path = Paths.get(path)
            Files.exists(file) && Files.deleteIfExists(file)
        } catch (e: Exception) {
            false
        }
    }

    override suspend fun probeVideo(path: String, expectedExtension: String): VideoProbeResult = withContext(Dispatchers.IO_) {
        try {
            val file: Path = Paths.get(path)
            if (!Files.exists(file)) {
                return@withContext VideoProbeResult(false, 0L, "文件不存在")
            }
            val size = Files.size(file)
            if (size < MIN_VIDEO_BYTES) {
                return@withContext VideoProbeResult(false, size, "文件过小 (${size / 1024} KB), 疑似未下载完整")
            }
            val head = readHead(file, 64 * 1024)
            val tail = readTail(file, 4L * 1024 * 1024)
            val ext = expectedExtension.lowercase()

            fun startsWith(vararg magic: Byte): Boolean =
                head.size >= magic.size && magic.indices.all { head[it] == magic[it] }

            fun contains(haystack: ByteArray, needle: String): Boolean {
                val n = needle.toByteArray(Charsets.ISO_8859_1)
                if (n.size > haystack.size) return false
                outer@ for (i in 0..haystack.size - n.size) {
                    for (j in n.indices) if (haystack[i + j] != n[j]) continue@outer
                    return true
                }
                return false
            }

            when {
                // MKV / WebM: EBML 头 1A 45 DF A3
                startsWith(0x1A.toByte(), 0x45.toByte(), 0xDF.toByte(), 0xA3.toByte()) -> {
                    return@withContext if (contains(head, "Segment")) {
                        VideoProbeResult(true, size)
                    } else {
                        VideoProbeResult(false, size, "MKV/WebM 容器缺少 Segment 段, 文件可能被截断")
                    }
                }
                // MP4 / MOV: 第 5-8 字节是 ftyp
                head.size >= 12 && contains(head.copyOfRange(0, 12), "ftyp") -> {
                    // 索引 moov 可能在文件头 (faststart) 也可能在尾部, 两处都找不到说明文件不完整
                    val hasMoov = contains(head, "moov") || contains(tail, "moov")
                    return@withContext if (hasMoov) {
                        VideoProbeResult(true, size)
                    } else {
                        VideoProbeResult(false, size, "MP4 缺少 moov 索引, 通常意味着下载中断或转码失败")
                    }
                }
                startsWith(0x46.toByte(), 0x4C.toByte(), 0x56.toByte()) -> return@withContext VideoProbeResult(true, size) // FLV
                head.isNotEmpty() && head[0] == 0x47.toByte() -> return@withContext VideoProbeResult(true, size) // MPEG-TS
                else -> {
                    return@withContext if (size >= 8L * 1024 * 1024) {
                        // 无法识别的容器但体积正常, 不阻断用户, 只记录
                        VideoProbeResult(true, size, "未能识别容器格式 (扩展名 .$ext)")
                    } else {
                        VideoProbeResult(false, size, "无法识别的视频容器, 且体积偏小")
                    }
                }
            }
        } catch (e: Exception) {
            VideoProbeResult(false, 0L, e.message ?: e::class.simpleName)
        }
    }

    private fun readHead(file: Path, length: Int): ByteArray =
        Files.newInputStream(file).use { input ->
            val buffer = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(buffer, read, length - read)
                if (n <= 0) break
                read += n
            }
            buffer.copyOf(read)
        }

    private fun readTail(file: Path, length: Long): ByteArray =
        java.io.RandomAccessFile(file.toFile(), "r").use { raf ->
            val size = raf.length()
            val start = (size - length).coerceAtLeast(0L)
            val buffer = ByteArray((size - start).toInt())
            raf.seek(start)
            raf.readFully(buffer)
            buffer
        }
}

actual fun createLibraryFileLinker(): LibraryFileLinker = JvmLibraryFileLinker()

private const val MIN_VIDEO_BYTES = 1024L * 1024L
