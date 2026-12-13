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
 * 把已下载完成的视频放进下载库时使用的文件操作.
 *
 * 下载库是面向用户的目录, 而缓存的原始文件仍需保留给 BT 做种与播放, 所以默认用硬链接:
 * 同一文件系统上两个路径指向同一份数据, 不额外占用空间, 重命名、排序、复制都不受影响.
 */
interface LibraryFileLinker {
    /**
     * 把 [sourcePath] 的内容放到 [targetPath].
     *
     * 目标已存在且大小一致时直接返回 [LibraryLinkResult.ALREADY_PRESENT], 使重复触发幂等.
     */
    suspend fun linkOrCopy(
        sourcePath: String,
        targetPath: String,
        preferHardLink: Boolean,
    ): LibraryLinkResult

    /**
     * 把 [sourcePath] 移动到 [targetPath]: 同分区直接重命名 (瞬时完成), 跨分区时退回复制后删除源文件.
     *
     * 用于"不再保留第二份"的下载库: 视频最终只存在于下载库, 缓存目录里不会再有副本.
     */
    suspend fun moveFile(sourcePath: String, targetPath: String): LibraryLinkResult

    /**
     * 写入一个文本文件 (例如 `.nfo`). 已存在时覆盖, 内容短小, 每次导出都重写没有问题.
     */
    suspend fun writeText(targetPath: String, content: String): Boolean

    /**
     * 创建目录, 返回是否可写.
     */
    suspend fun ensureDirectory(path: String): Boolean

    /**
     * 删除一个文件 (用于清理损坏的下载库文件). 文件不存在时返回 `false`.
     */
    suspend fun deleteFile(path: String): Boolean

    /**
     * 带抽样点数的校验: 快速模式下从"距片尾 N 秒"里随机抽 [sampleCount] 段各解码几秒,
     * 用来抓"中后段某处坏"的情况. 平台不支持抽样时退化为普通 [probeVideo].
     */
    /**
     * 按 [mode] 校验. 默认实现退化为"抽样/整片解码", 平台可覆盖以支持不解码的全片扫描.
     */
    suspend fun probeVideoChecked(
        path: String,
        expectedExtension: String,
        expectedBytes: Long,
        mode: VerifyMode,
        sampleCount: Int,
        onProgress: ((Float) -> Unit)? = null,
        onLabel: ((String) -> Unit)? = null,
    ): VideoProbeResult = probeVideoSampled(
        path, expectedExtension, expectedBytes,
        deep = mode == VerifyMode.FULL_DECODE,
        sampleCount = sampleCount,
        onProgress = onProgress,
    )

    suspend fun probeVideoSampled(
        path: String,
        expectedExtension: String,
        expectedBytes: Long,
        deep: Boolean,
        sampleCount: Int,
        onProgress: ((Float) -> Unit)? = null,
    ): VideoProbeResult {
        onProgress?.invoke(0f)
        val result = probeVideo(path, expectedExtension, expectedBytes, deep)
        onProgress?.invoke(1f)
        return result
    }

    /**
     * 列出目录下的文件名 (不含路径). 用于清理搬家中断留下的残留文件, 平台不支持时返回空列表.
     */
    suspend fun listFiles(directoryPath: String): List<String> = emptyList()

    /**
     * 校验一个视频文件的结构是否完整、能否正常播放.
     *
     * 做容器级的结构完整性检查, 不解码, 因此很快:
     * - MP4/MOV: 逐个读取顶层 box, 校验声明的长度与文件实际长度一致 (能被截断检测捕获), 并要求存在 `moov` 与 `mdat`
     * - MKV/WebM: 校验 EBML 头与 `Segment` 元素声明的长度
     * - MPEG-TS: 按 188 字节包对齐抽样校验同步字节, 并要求文件长度是包长的整数倍
     * - [expectedBytes] 大于 0 时, 还会比对实际文件大小, 明显偏小视为截断
     * - [deep] 为 `true` 时用 ffmpeg 完整解码一遍 (不解码就无法发现"前面能播, 后面坏掉"的那种损坏),
     *   耗时约等于一次全片扫描, 但能定位到解码阶段才暴露的错误
     */
    suspend fun probeVideo(
        path: String,
        expectedExtension: String,
        expectedBytes: Long = -1L,
        deep: Boolean = false,
    ): VideoProbeResult
}

/**
 * 视频文件结构校验结果.
 */
data class VideoProbeResult(
    val ok: Boolean,
    val sizeBytes: Long = 0L,
    /** 校验失败时的简短原因, 展示给用户. */
    val reason: String? = null,
)

sealed class LibraryLinkResult {
    /** 硬链接成功, 未额外占用空间. */
    data object Linked : LibraryLinkResult()

    /** 复制成功 (跨文件系统硬链接不可用时). */
    data object Copied : LibraryLinkResult()

    /** 源文件已移动到目标位置 (同分区重命名). */
    data object Moved : LibraryLinkResult()

    /** 目标已存在且大小与原文件一致, 无需处理. */
    data object AlreadyPresent : LibraryLinkResult()

    /**
     * 目标已存在但内容不同 (例如另一个分辨率的同一集). 调用方应换一个文件名, 不要覆盖已有文件.
     */
    data object Conflict : LibraryLinkResult()

    data class Failed(val message: String?) : LibraryLinkResult()
}
