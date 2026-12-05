/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.domain.media.library

import me.him188.ani.app.data.models.preference.DownloadLibraryLayoutMode
import me.him188.ani.app.data.models.preference.DownloadLibraryNamingMode
import me.him188.ani.datasources.api.Media
import me.him188.ani.datasources.api.MediaCacheMetadata

/**
 * 下载库的目录结构与文件名规则.
 *
 * 两种目录结构:
 *
 * 1. [DownloadLibraryLayoutMode.GROUP_BY_SOURCE] (默认), 同一番剧的同一来源放一个文件夹, 便于按来源查找与复制:
 *    ```
 *    下载库根目录/
 *      孤独摇滚！/
 *        ANi/
 *          01 第一话.mkv
 *          02 第二话.mkv
 *    ```
 *
 * 2. [DownloadLibraryLayoutMode.MEDIA_CENTER], 供 Kodi/Jellyfin/Emby 直接识别:
 *    ```
 *    下载库根目录/
 *      孤独摇滚！/
 *        tvshow.nfo
 *        Season 01/
 *          孤独摇滚！ S01E01 第一话.mkv
 *          孤独摇滚！ S01E01 第一话.nfo
 *    ```
 *
 * 文件名的第一段始终是补零的集数 ([EPISODE_SORT_AND_NAME] 时还会带上剧集名称), 因此按文件名排序等价于按集数排序.
 */
object DownloadLibraryPaths {
    /**
     * Windows 上非法的路径字符以及控制字符. 其余的字符 (包括中文标点) 都可以安全地用于跨平台文件名.
     */
    private val illegalFileNameChars = charArrayOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')

    private const val MAX_SEGMENT_LENGTH = 80
    private const val MAX_EPISODE_BASE_LENGTH = 120

    /**
     * 番剧文件夹名. 剧集元数据里可能同时存在中文名和原名, 优先使用其中的中文名, 其次第一个非空名称.
     */
    fun subjectFolderName(metadata: MediaCacheMetadata, fallback: String = "未知番剧"): String =
        sanitizeSegment(
            raw = metadata.subjectNameCN?.takeIf { it.isNotBlank() }
                ?: metadata.subjectNames.firstOrNull { it.isNotBlank() }
                ?: fallback,
            fallback = fallback,
        )

    /**
     * 来源文件夹名: 优先使用资源标题开头的字幕组标记 (例如 `[ANi]`), 没有时退化为数据源 id.
     *
     * 同一字幕组发布的同一番剧会落在同一个文件夹, 与"同一个番剧同一个源放一起"的预期一致;
     * 同一数据源下的不同字幕组各自独立, 不会混在一起.
     */
    fun sourceFolderName(origin: Media): String {
        val alliance = allianceFromTitle(origin.originalTitle)
            ?.takeIf { it.isNotBlank() }
        return sanitizeSegment(
            raw = alliance ?: origin.mediaSourceId,
            fallback = "未知来源",
        )
    }

    /**
     * 从 `[ANi] 孤独摇滚 - 01 [1080P]` 这类标题中取出开头的字幕组标记.
     */
    fun allianceFromTitle(title: String): String? {
        val trimmed = title.trimStart()
        if (!trimmed.startsWith('[')) return null
        val end = trimmed.indexOf(']')
        if (end <= 1) return null
        return trimmed.substring(1, end).trim().takeIf { it.isNotEmpty() }
    }

    /**
     * 剧集文件名 (不含扩展名). 例如 `01 第一话`, 集名缺失或是占位名称时只保留集数.
     */
    fun episodeBaseName(
        metadata: MediaCacheMetadata,
        naming: DownloadLibraryNamingMode = DownloadLibraryNamingMode.EPISODE_SORT_AND_NAME,
    ): String {
        val sort = metadata.episodeSort.toString()
        val name = metadata.episodeName.trim()
        val base = when (naming) {
            DownloadLibraryNamingMode.EPISODE_SORT_ONLY -> sort
            DownloadLibraryNamingMode.EPISODE_SORT_AND_NAME -> {
                if (name.isEmpty() || name == sort || name.equals("第${sort}话", ignoreCase = true) ||
                    name.equals("第${sort}集", ignoreCase = true)
                ) {
                    sort
                } else {
                    "$sort $name"
                }
            }
        }
        return sanitizeSegment(base, fallback = sort, maxLength = MAX_EPISODE_BASE_LENGTH)
    }

    /**
     * 媒体中心模式下的文件名, 例如 `孤独摇滚！ S01E01 第一话`.
     *
     * `S01E01` 形式是 Kodi、Jellyfin、Emby 都能识别的通用剧集命名.
     */
    fun mediaCenterEpisodeBaseName(
        metadata: MediaCacheMetadata,
        naming: DownloadLibraryNamingMode = DownloadLibraryNamingMode.EPISODE_SORT_AND_NAME,
        showName: String = subjectFolderName(metadata),
    ): String {
        val season = mediaCenterSeason(metadata)
        val episode = mediaCenterEpisode(metadata)
        val sort = metadata.episodeSort.toString()
        val name = metadata.episodeName.trim()
        val base = buildString {
            append(showName)
            append(" S")
            append(pad2(season))
            append("E")
            append(pad2(episode))
            if (naming == DownloadLibraryNamingMode.EPISODE_SORT_AND_NAME &&
                name.isNotEmpty() && name != sort
            ) {
                append(' ')
                append(name)
            }
        }
        return sanitizeSegment(base, fallback = showName, maxLength = MAX_EPISODE_BASE_LENGTH)
    }

    /**
     * 媒体中心的季度号. 目前只能拿到剧集本身的序号, 无法区分总序号与季度内序号之外的季度信息,
     * 因此统一使用 1; 剧集数使用季度内序号 [MediaCacheMetadata.episodeEp], 缺失时退回总序号.
     */
    fun mediaCenterSeason(@Suppress("UNUSED_PARAMETER") metadata: MediaCacheMetadata): Int = 1

    /**
     * 媒体中心的集数: 优先季度内序号, 特殊集 (SP/OVA) 无法表示为数字时按 1 处理, 由文件名中的集数前缀区分.
     */
    fun mediaCenterEpisode(metadata: MediaCacheMetadata): Int {
        val ep = (metadata.episodeEp ?: metadata.episodeSort).number
        val sort = metadata.episodeSort.number
        return (ep ?: sort ?: 1f).toInt().coerceAtLeast(0)
    }

    /**
     * 剧集在下载库中的相对路径, 按目录层级返回.
     *
     * @param extension 视频扩展名, 例如 `mkv`, 不包含点号
     */
    fun relativePath(
        metadata: MediaCacheMetadata,
        origin: Media,
        extension: String,
        layout: DownloadLibraryLayoutMode,
        naming: DownloadLibraryNamingMode,
    ): List<String> {
        val show = subjectFolderName(metadata)
        val fileBase = when (layout) {
            DownloadLibraryLayoutMode.GROUP_BY_SOURCE -> episodeBaseName(metadata, naming)
            DownloadLibraryLayoutMode.MEDIA_CENTER -> mediaCenterEpisodeBaseName(metadata, naming, show)
        }
        val fileName = if (extension.isEmpty()) fileBase else "$fileBase.$extension"
        return when (layout) {
            DownloadLibraryLayoutMode.GROUP_BY_SOURCE -> listOf(show, sourceFolderName(origin), fileName)
            DownloadLibraryLayoutMode.MEDIA_CENTER -> listOf(
                show,
                "Season ${pad2(mediaCenterSeason(metadata))}",
                fileName,
            )
        }
    }

    /**
     * 该剧集在下载库中对应的 `.nfo` 文件相对路径 (与视频同名, 放在同一目录), 供 Kodi/Jellyfin/Emby 读取.
     */
    fun episodeNfoRelativePath(relativeVideoPath: List<String>): List<String> =
        relativeVideoPath.dropLast(1) + (relativeVideoPath.last().substringBeforeLast('.') + ".nfo")

    /**
     * 番剧级的 `tvshow.nfo` 相对路径: 放在番剧文件夹根目录.
     */
    fun tvShowNfoRelativePath(metadata: MediaCacheMetadata): List<String> =
        listOf(subjectFolderName(metadata), "tvshow.nfo")

    /**
     * 剧集 `.nfo` 内容, 兼容 Kodi (episodedetails)、Jellyfin 与 Emby.
     */
    fun episodeNfoContent(metadata: MediaCacheMetadata): String {
        val show = subjectFolderName(metadata)
        val season = mediaCenterSeason(metadata)
        val episode = mediaCenterEpisode(metadata)
        val title = metadata.episodeName.trim().ifEmpty { metadata.episodeSort.toString() }
        return buildString {
            appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
            appendLine("<episodedetails>")
            appendLine("  <title>${xml(title)}</title>")
            appendLine("  <showtitle>${xml(show)}</showtitle>")
            appendLine("  <season>$season</season>")
            appendLine("  <episode>$episode</episode>")
            appendLine("  <sorttitle>${xml(metadata.episodeSort.toString())}</sorttitle>")
            appendLine("  <uniqueid type=\"animeko\" default=\"true\">${xml(metadata.episodeId)}</uniqueid>")
            appendLine("  <uniqueid type=\"bangumi\">${xml(metadata.subjectId)}</uniqueid>")
            appendLine("</episodedetails>")
        }
    }

    /**
     * 番剧级 `tvshow.nfo` 内容. `uniqueid type="bangumi"` 便于 Jellyfin/Emby 的 Bangumi 插件继续在线补全封面、简介.
     */
    fun tvShowNfoContent(metadata: MediaCacheMetadata): String {
        val show = subjectFolderName(metadata)
        val originalName = metadata.subjectNames.firstOrNull { it.isNotBlank() && it != show }
        return buildString {
            appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
            appendLine("<tvshow>")
            appendLine("  <title>${xml(show)}</title>")
            if (originalName != null) {
                appendLine("  <originaltitle>${xml(originalName)}</originaltitle>")
            }
            appendLine("  <season>-1</season>")
            appendLine("  <episode>-1</episode>")
            appendLine("  <uniqueid type=\"bangumi\" default=\"true\">${xml(metadata.subjectId)}</uniqueid>")
            appendLine("  <uniqueid type=\"animeko\" default=\"false\">${xml(metadata.subjectId)}</uniqueid>")
            appendLine("</tvshow>")
        }
    }

    /**
     * 清理单个路径片段: 去掉跨平台非法字符与控制字符, 折叠空白, 并限制长度.
     *
     * 文件名由资源标题派生, 其中可能出现 `:`、`/` 等字符, 直接使用会导致在 Windows 上无法创建目录.
     */
    fun sanitizeSegment(raw: String, fallback: String, maxLength: Int = MAX_SEGMENT_LENGTH): String {
        val cleaned = buildString(raw.length) {
            for (ch in raw) {
                when {
                    ch in illegalFileNameChars -> append(' ')
                    ch.code < 0x20 -> append(' ')
                    ch == '\u007f' -> append(' ')
                    else -> append(ch)
                }
            }
        }
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
            .trim()
        val limited = if (cleaned.length > maxLength) cleaned.take(maxLength).trim() else cleaned
        return limited.ifEmpty { fallback }
    }

    private fun pad2(value: Int): String = if (value < 10) "0$value" else value.toString()

    private fun xml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
