/*
 * Copyright (C) 2024-2025 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.data.models.preference

import kotlinx.serialization.Serializable
import me.him188.ani.app.domain.media.library.VerifyMode
import kotlinx.serialization.Transient


@Serializable
data class MediaCacheSettings(
    val enabled: Boolean = false,
    val maxCountPerSubject: Int = 1,

    val mostRecentOnly: Boolean = false,
    val mostRecentCount: Int = 8,

    /**
     * Use system default if `null`.
     * @since 3.4.0
     */
    val saveDir: String? = null,

    /**
     * 是否把下载完成的剧集自动整理进[下载库][downloadLibraryDir].
     *
     * 下载库是面向用户的目录, 与 [saveDir] 的缓存目录相互独立: 缓存继续为做种与播放服务, 下载库里是按番剧/来源/集数
     * 命名好的文件. 默认开启, 缓存清理不会影响已整理的文件.
     */
    val downloadLibraryEnabled: Boolean = true,

    /**
     * 下载库根目录. 为 `null` 时使用平台默认目录.
     */
    val downloadLibraryDir: String? = null,

    /**
     * 下载库的目录结构.
     */
    val downloadLibraryLayout: DownloadLibraryLayoutMode = DownloadLibraryLayoutMode.GROUP_BY_SOURCE,

    /**
     * 下载库的文件命名方式.
     */
    val downloadLibraryNaming: DownloadLibraryNamingMode = DownloadLibraryNamingMode.EPISODE_SORT_AND_NAME,

    /**
     * 是否生成 Kodi/Jellyfin/Emby 可识别的 `.nfo` 元数据.
     *
     * 剧集级 `.nfo` 与视频同名同目录, 番剧级 `tvshow.nfo` 放在番剧文件夹根目录.
     */
    val downloadLibraryMediaMetadata: Boolean = false,

    /**
     * 优先用硬链接写入下载库, 同一分区上不额外占用空间. 关闭或跨分区时退回复制.
     */
    val downloadLibraryHardLink: Boolean = true,

    /**
     * 整理进下载库后校验视频文件结构是否完整, 损坏的会在设置页标出并允许重试.
     */
    val downloadLibraryVerify: Boolean = true,

    /**
     * 校验通过后删除缓存里的原始文件, 避免同一集存两份. 默认开启.
     *
     * 开启后 BT 做种会停止, 播放改由下载库中的文件提供.
     */
    val downloadLibraryDeleteSource: Boolean = true,
    /**
     * 下载完成后会解码片尾一段做快速校验 (能发现"前面能播、后面损坏"), 一集通常 1~2 秒.
     */
    /**
     * 打开后整片解码, 更彻底但慢得多 (约等于一次全片扫描). 默认关闭, 只解码片尾一段.
     */
    val downloadLibraryDeepVerify: Boolean = false,
    /**
     * 快速校验时随机抽样的段数 (每段解码 3 秒). 默认 5 段, 覆盖中后段.
     */
    val downloadLibraryVerifySamples: Int = 5,

    /**
     * 默认校验精度.
     *
     * [VerifyMode.SAMPLED] 抽样解码最快; [VerifyMode.FAST_SCAN] 不解码, 只把整个文件读一遍,
     * 能发现截断/丢包; [VerifyMode.FULL_DECODE] 分段整片解码, 最彻底也最慢.
     */
    val downloadLibraryVerifyMode: VerifyMode = VerifyMode.SAMPLED,

    /**
     * 后台自动巡检: 每隔一段时间抽几集做一次校验, 不用手动点"校验 N 集".
     */
    val downloadLibraryAutoVerifyEnabled: Boolean = false,

    /** 自动巡检间隔 (分钟). */
    val downloadLibraryAutoVerifyIntervalMinutes: Int = 30,

    /** 每次自动巡检校验几集. */
    val downloadLibraryAutoVerifyBatch: Int = 3,

    /**
     * 弹幕缓存策略
     * @since 5.3.0
     */
    val danmakuCacheStrategy: DanmakuCacheStrategy = DanmakuCacheStrategy.CACHE_ON_MEDIA_CACHE,

    @Suppress("PropertyName") @Transient val _placeholder: Int = 0,
) {
    companion object {
        val Default = MediaCacheSettings()
    }
}

/**
 * 弹幕缓存策略
 */
enum class DanmakuCacheStrategy {
    /**
     * 不缓存弹幕, 每次进入播放页都从网络获取弹幕
     */
    DON_NOT_CACHE,

    /**
     * 播放正在追番的剧集时缓存, 已看完或者取消追番删除缓存
     */
    CACHE_ON_COLLECTION_DOING_MEDIA_PLAY,

    /**
     * 在缓存媒体时缓存弹幕, 删除媒体缓存时一并删除弹幕缓存
     */
    CACHE_ON_MEDIA_CACHE
}