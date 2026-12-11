/*
 * Copyright (C) 2024-2025 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.update

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.appendPathSegments
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.him188.ani.app.data.network.protocol.ReleaseClass
import me.him188.ani.app.data.network.protocol.ReleaseUpdatesDetailedResponse
import me.him188.ani.app.platform.currentAniBuildConfig
import me.him188.ani.app.tools.TimeFormatter
import me.him188.ani.utils.coroutines.withExceptionCollector
import me.him188.ani.utils.ktor.getPlatformKtorEngine
import me.him188.ani.utils.logging.error
import me.him188.ani.utils.logging.info
import me.him188.ani.utils.logging.logger
import me.him188.ani.utils.platform.Platform
import me.him188.ani.utils.platform.currentPlatform
import me.him188.ani.utils.platform.isAndroidTv

/**
 * @param serverUrls 版本 API 的服务器, 按顺序尝试, 前一个失败才用下一个. 端到端测试用它指向本机 mock 的服务器.
 */
class UpdateChecker(
    private val serverUrls: List<String> = DEFAULT_SERVER_URLS,
) {
    /**
     * 检查是否有更新的版本. 返回最新版本的信息, 或者 `null` 表示没有新版本.
     */
    suspend fun checkLatestVersion(
        releaseClass: ReleaseClass,
        currentVersion: String = currentAniBuildConfig.versionName,
    ): NewVersion? {
        // 增强版: 官方服务器只会下发官方包, 更新信息必须来自我们自己的 Release
        if (currentAniBuildConfig.enhancedVersion.isNotBlank()) {
            return checkLatestEnhancedVersion(currentVersion)
        }
        require(serverUrls.isNotEmpty()) { "serverUrls must not be empty" }
        HttpClient(getPlatformKtorEngine()) {
            expectSuccess = true
        }.use { client ->
            withExceptionCollector {
                for (baseUrl in serverUrls) {
                    try {
                        return client.getVersionFromAniServer(baseUrl, currentVersion, releaseClass).also {
                            logger.info { "Got latest version from $baseUrl: ${it?.name}" }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        collect(e)
                    }
                }
                val finalException = getLast()!!
                if (finalException !is IOException) {
                    logger.error(finalException) { "Failed to get latest version" }
                }
                throwLast()
            }
        }
    }


    /**
     * 从本仓库的 GitHub Releases 里找最新的增强版.
     *
     * tag 形如 `v4.9.0-dev-enhanced.14`, 比较时先比上游版本号 (4.9.0), 相同再比增强版序号.
     * `-windows` 之类的附属 release 不参与比较.
     */
    suspend fun checkLatestEnhancedVersion(
        currentVersion: String = currentAniBuildConfig.versionName,
        currentEnhancedBuild: Int = currentAniBuildConfig.enhancedVersion.toIntOrNull() ?: 0,
    ): NewVersion? {
        val releases = try {
            HttpClient(getPlatformKtorEngine()) {
                expectSuccess = true
            }.use { client ->
                client.get("https://api.github.com/repos/$ENHANCED_REPO/releases") {
                    parameter("per_page", 50)
                    header("Accept", "application/vnd.github+json")
                    header("User-Agent", "animeko-enhanced")
                }.bodyAsText().let {
                    json.decodeFromString(ListSerializer(GitHubRelease.serializer()), it)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger.info { "Failed to check enhanced updates from GitHub: $e" } // 不打印堆栈
            throw e
        }

        val currentKey = VersionKey.parse(currentVersion, currentEnhancedBuild)
            ?: return null

        val candidates = releases.asSequence()
            .filterNot { it.draft }
            .mapNotNull { release -> VersionKey.parse(release.tagName, 0)?.let { it to release } }
            .filter { (key, release) -> key.enhanced >= 0 && release.tagName.contains(ENHANCED_TAG_MARKER) }
            .sortedWith { a, b ->
                when {
                    a.first.isNewerThan(b.first) -> 1
                    b.first.isNewerThan(a.first) -> -1
                    else -> 0
                }
            }
            .toList()

        val (latestKey, latest) = candidates.lastOrNull() ?: return null
        if (!latestKey.isNewerThan(currentKey)) {
            return null
        }

        val changelogs = candidates.asReversed()
            .filter { (key, _) -> key.isNewerThan(currentKey) }
            .take(10)
            .map { (key, release) ->
                Changelog(release.tagName.removePrefix("v"), release.publishedAt, release.body)
            }

        return NewVersion(
            name = latest.tagName.removePrefix("v"),
            changelogs = changelogs,
            downloadUrlAlternatives = latest.assets.mapNotNull { asset ->
                if (asset.url.isBlank() || !asset.name.isAnUpdateAssetForCurrentPlatform()) null else asset.url
            },
            publishedAt = latest.publishedAt,
            releasePageUrl = "$ENHANCED_RELEASES_PAGE/tag/${latest.tagName}",
        )
    }

    /**
     * 桌面端发布的是 zip 包, 无法像安装器那样自动安装, 因此不提供直链, 由 UI 引导到 Release 页面.
     */
    private fun String.isAnUpdateAssetForCurrentPlatform(): Boolean {
        val platform = currentPlatform()
        return platform == Platform.Android && endsWith(".apk", ignoreCase = true)
    }

    private class VersionKey(
        val upstream: List<Int>,
        val enhanced: Int,
    ) {
        fun isNewerThan(other: VersionKey): Boolean {
            val common = minOf(upstream.size, other.upstream.size)
            for (i in 0 until common) {
                if (upstream[i] != other.upstream[i]) return upstream[i] > other.upstream[i]
            }
            if (upstream.size != other.upstream.size) return upstream.size > other.upstream.size
            return enhanced > other.enhanced
        }

        companion object {
            /**
             * @return 解析失败返回 null; 非增强版 tag (没有 `-enhanced.N`) 返回 enhanced = -1
             */
            fun parse(tag: String, defaultEnhanced: Int): VersionKey? {
                val trimmed = tag.removePrefix("v")
                if (trimmed.contains("-windows", ignoreCase = true) || trimmed.contains("-macos", ignoreCase = true)) {
                    return null
                }
                val index = trimmed.lastIndexOf(ENHANCED_TAG_MARKER)
                val upstreamPart: String
                val enhanced: Int
                if (index < 0) {
                    upstreamPart = trimmed.substringBefore("-")
                    enhanced = -1
                } else {
                    upstreamPart = trimmed.substring(0, index).substringBefore("-")
                    enhanced = trimmed.substring(index + ENHANCED_TAG_MARKER.length).toIntOrNull() ?: return null
                }
                val numbers = upstreamPart.split(".").map { it.toIntOrNull() ?: return null }
                if (numbers.isEmpty()) return null
                return VersionKey(numbers, if (enhanced >= 0) enhanced else defaultEnhanced)
            }
        }
    }

    private suspend fun HttpClient.getVersionFromAniServer(
        baseUrl: String,
        currentVersion: String = currentAniBuildConfig.versionName,
        releaseClass: ReleaseClass,
    ): NewVersion? {
//        val versions = get(baseUrl) {
//            url {
//                appendPathSegments("v1/updates/incremental")
//            }
//            val platform = currentPlatform
//            parameter("clientVersion", currentAniBuildConfig.versionName)
//            parameter("clientArch", platform.arch.displayName)
//            parameter("releaseClass", "beta")
//        }.bodyAsChannel().toInputStream().use {
//            json.decodeFromStream(UpdatesIncrementalResponse.serializer(), it)
//        }.versions
//
//        val newestVersion = versions.lastOrNull() ?: return null
        val updates = get(baseUrl) {
            url {
                appendPathSegments("v1/updates/incremental/details")
            }
            val platform = currentPlatform()
            parameter("clientVersion", currentAniBuildConfig.versionName)
            parameter("clientPlatform", platform.updateClientPlatform())
            parameter("clientArch", platform.arch.displayName)
            parameter("releaseClass", releaseClass.name)
        }.bodyAsText().let {
            json.decodeFromString(ReleaseUpdatesDetailedResponse.serializer(), it)
        }.updates

        if (updates.isEmpty()) {
            return null
        }

        return updates.last().let { latest ->
            NewVersion(
                name = latest.version,
                changelogs = updates.asReversed().asSequence().take(10).filter { it.version != currentVersion }.map {
                    Changelog(it.version, formatTime(it.publishTime), it.description)
                }.toList(),
                downloadUrlAlternatives = latest.downloadUrlAlternatives,
                publishedAt = formatTime(latest.publishTime),
            )
        }
    }

    companion object {
        private val logger = logger<UpdateChecker>()

        const val ENHANCED_REPO = "FalseHappiness/animeko-enhanced-download"
        private const val ENHANCED_RELEASES_PAGE = "https://github.com/FalseHappiness/animeko-enhanced-download/releases"
        internal const val ENHANCED_TAG_MARKER = "-enhanced."

        val DEFAULT_SERVER_URLS = listOf(
            "https://danmaku-global.myani.org/",
            "https://danmaku-cn.myani.org/",
        )
        private val json = Json {
            ignoreUnknownKeys = true
        }

        private fun formatTime(
            seconds: Long,
        ): String = kotlin.runCatching { TimeFormatter().format(seconds * 1000) }.getOrElse { seconds.toString() }
    }
}

@Serializable
private data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    @SerialName("name") val name: String = "",
    @SerialName("body") val body: String = "",
    @SerialName("draft") val draft: Boolean = false,
    @SerialName("published_at") val publishedAt: String = "",
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
private data class GitHubAsset(
    val name: String = "",
    @SerialName("browser_download_url") val url: String = "",
)

internal fun Platform.updateClientPlatform(): String =
    if (isAndroidTv()) "androidtv" else name.lowercase()
