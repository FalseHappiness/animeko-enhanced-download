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
 * 一集在"下载完成之后"的加工阶段: 校验 -> 转移(整理进下载库).
 *
 * 下载页的每一话横幅据此展示进度, 也据此决定顶部按钮该不该出现.
 */
enum class LibraryStage {
    /** 还没开始处理 (例如刚下载完, 自动整理还没轮到). */
    NONE,

    /** 正在校验 (解码抽样). */
    VERIFYING,

    /** 校验通过, 等待转移. */
    VERIFIED,

    /** 校验未通过: 数据损坏, 不转移, 等用户重下或强制转移. */
    VERIFY_FAILED,

    /** 正在转移进下载库. */
    TRANSFERRING,

    /** 已经转移进下载库. */
    TRANSFERRED,

    /** 转移失败 (权限/磁盘/跨分区复制出错等). */
    TRANSFER_FAILED,

    /** 用户关掉了"下载后校验"和自动整理, 不做处理. */
    SKIPPED,
}

/**
 * 单集的加工状态. [progress] 只描述当前阶段 (校验的第几段 / 转移的百分比).
 */
data class LibraryEpisodeState(
    val cacheId: String,
    val stage: LibraryStage,
    val progress: Float = 0f,
    val message: String? = null,
    val targetPath: String? = null,
) {
    val isBusy: Boolean get() = stage == LibraryStage.VERIFYING || stage == LibraryStage.TRANSFERRING
}

/**
 * 校验精度.
 *
 * - [SAMPLED] 沿时间轴均匀抽几段解码, 最快, 但只覆盖被抽中的那几秒
 * - [KEYFRAME] 全片只解关键帧 (I 帧): 覆盖整个文件, 速度约是全解码的 3 倍
 * - [FAST_SCAN] 不解码, 只把整个文件按包读一遍再丢弃 (remux 到 /dev/null),
 *   能看到截断/丢包/坏索引, 但看不到画面数据损坏
 * - [FULL_DECODE] 逐帧整片解码, 最彻底也最慢, 只有它能确认"每一帧都能解出来"
 */
enum class VerifyMode {
    SAMPLED,
    KEYFRAME,
    FAST_SCAN,
    FULL_DECODE,
}

/**
 * 批量整理 (例如"立即整理全部已完成下载"或按页批量校验/转移) 的总体进度.
 */
data class LibraryBulkProgress(
    val done: Int,
    val total: Int,
    val label: String,
    /** 失败数, 用于整理结束后提示. */
    val failed: Int = 0,
    /** 这次任务涉及哪些集. 下载页据此只在本条目显示进度, 不会串到别的番剧顶部. */
    val cacheIds: Set<String> = emptySet(),
    /** 这次任务用的校验精度, 用于文案. */
    val mode: VerifyMode? = null,
    /** 当前这一集自己的进度 (0~1). 只有一集在跑时, 没有它进度条会一直停在 0. */
    val current: Float = 0f,
) {
    val percent: Float
        get() = if (total <= 0) 0f else ((done + current.coerceIn(0f, 1f)) / total).coerceIn(0f, 1f)

    fun matches(ids: Collection<String>): Boolean =
        cacheIds.isEmpty() || ids.any { it in cacheIds }
}
