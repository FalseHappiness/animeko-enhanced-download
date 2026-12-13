/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.domain.media.library

import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.io.files.Path
import me.him188.ani.app.data.models.preference.MediaCacheSettings
import me.him188.ani.app.data.repository.user.Settings
import me.him188.ani.app.domain.media.cache.MediaCacheState
import me.him188.ani.app.domain.media.resolver.EpisodeMetadata
import me.him188.ani.app.domain.media.download.MediaDownload
import me.him188.ani.app.domain.media.download.MediaDownloadManager
import me.him188.ani.datasources.api.Media
import me.him188.ani.datasources.api.MediaCacheMetadata
import me.him188.ani.datasources.api.source.MediaSourceKind
import me.him188.ani.datasources.api.topic.ResourceLocation
import me.him188.ani.utils.coroutines.childScope
import me.him188.ani.utils.io.SystemPath
import me.him188.ani.utils.io.absolutePath
import me.him188.ani.utils.io.exists
import me.him188.ani.utils.io.inSystem
import me.him188.ani.utils.io.resolve
import me.him188.ani.utils.logging.info
import me.him188.ani.utils.logging.logger
import me.him188.ani.utils.logging.warn

/**
 * 一次下载库整理的结果.
 */
data class DownloadLibraryReport(
    val exported: Int = 0,
    /** 硬链接写入的视频数量. */
    val linked: Int = 0,
    /** 复制写入的视频数量 (跨分区时的退路). */
    val copied: Int = 0,
    /** 直接从缓存移动到下载库的视频数量. */
    val moved: Int = 0,
    /** 已经存在且大小一致, 无需处理的视频数量. */
    val skipped: Int = 0,
    val failed: Int = 0,
    /** 已写入但校验不通过 (无法播放) 的视频数量. */
    val broken: Int = 0,
    /** 校验通过后删除的源缓存数量. */
    val deletedSources: Int = 0,
    /** 写入的元数据文件数量, 例如 `.nfo`. */
    val metadataFiles: Int = 0,
    val rootDir: String = "",
) {
    val total: Int get() = exported + skipped + failed
}

/**
 * 一个校验不通过 (下载后无法播放) 的剧集.
 *
 * 出现在这里意味着文件已经写进下载库, 但结构损坏; 源缓存被保留, 方便用户重试或换源.
 */
data class DownloadLibraryIssue(
    val cacheId: String,
    val subjectId: String,
    val episodeId: String,
    val subjectName: String,
    val episodeSort: String,
    val episodeName: String,
    /** 下载库中的文件路径. */
    val path: String,
    /** 来源名称, 例如字幕组或数据源 id. */
    val sourceName: String,
    /** 校验失败原因, 展示给用户. */
    val reason: String,
    val sizeBytes: Long = 0L,
) {
    val displayName: String
        get() = if (episodeName.isBlank() || episodeName == episodeSort) {
            "$subjectName $episodeSort"
        } else {
            "$subjectName $episodeSort $episodeName"
        }
}

/**
 * 累加两次整理的结果, 用于汇总批量整理的计数.
 */
operator fun DownloadLibraryReport.plus(other: DownloadLibraryReport): DownloadLibraryReport =
    DownloadLibraryReport(
        exported = exported + other.exported,
        linked = linked + other.linked,
        copied = copied + other.copied,
        moved = moved + other.moved,
        skipped = skipped + other.skipped,
        failed = failed + other.failed,
        broken = broken + other.broken,
        deletedSources = deletedSources + other.deletedSources,
        metadataFiles = metadataFiles + other.metadataFiles,
        rootDir = other.rootDir.ifEmpty { rootDir },
    )

/**
 * 把已下载完成的剧集整理进用户的下载库目录.
 *
 * 下载库是一个面向用户的目录, 与缓存目录相互独立: 缓存继续为 BT 做种和播放服务, 下载库里放的是按番剧/来源/集数
 * 命名好的文件. 默认用硬链接, 因此两份路径共享同一份数据, 不额外占用磁盘, 也不影响做种.
 *
 * 自动整理在每个剧集下载完成时触发一次, 也可以在设置页手动整理全部已完成下载. 整理是幂等的: 目标文件已存在且大小一致
 * 时跳过, 内容不同 (例如另一分辨率的同一集) 时改用带序号的文件名, 不覆盖已有文件.
 */
class DownloadLibraryManager(
    private val downloads: MediaDownloadManager,
    private val mediaCacheSettings: Settings<MediaCacheSettings>,
    private val linker: LibraryFileLinker,
    /**
     * 设置为空 (`downloadLibraryDir == null`) 时使用的平台默认目录.
     */
    private val defaultLibraryDir: String,
    parentScope: CoroutineScope,
) {
    private val scope = parentScope.childScope()
    // 允许多部番剧同时校验/转移: 以前是一把全局锁, 第二个番剧只能干等,
    // 表现就是"点了校验却显示排队中, 进度一动不动".
    private val exportSlots = Semaphore(MAX_PARALLEL_LIBRARY_TASKS)

    /**
     * 正在跑的批量任务, 按"这次涉及哪些集"登记.
     *
     * 取消是中心化的: 不管任务是从下载页、详情页还是自动巡检发起的, 都能按集找到并取消,
     * 不然 UI 只能取消"自己起的那个 job", 换一个入口起的任务就取消不了.
     */
    private val runningTaskJobs = mutableMapOf<Set<String>, Job>()
    private val runningTaskLock = Mutex()

    /** 已成功整理过的 (缓存 id + 配置) 组合, 避免每秒刷新时重复检查文件系统. */
    private val exportedKeys: MutableSet<String> = mutableSetOf()

    /** 本次会话中整理失败过太多次的缓存, 不再自动重试, 等用户手动整理. */
    private val automaticFailures: MutableMap<String, Int> = mutableMapOf()

    private val runningExports = mutableSetOf<String>()

    /** 已下载完成但下载库里没有文件的集, 记录上次强制整理的时间, 避免频繁重试. */
    private val forcedExports = mutableMapOf<String, kotlin.time.TimeMark>()
    private val exportLock = Mutex()

    private val _lastReport = MutableStateFlow(DownloadLibraryReport())
    val lastReport: StateFlow<DownloadLibraryReport> = _lastReport.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** 下载后校验不通过, 无法播放的剧集. 用户在设置页可重试或删除. */
    private val _episodeStates = MutableStateFlow<Map<String, LibraryEpisodeState>>(emptyMap())

    /** 每集"校验/转移"的当前阶段与进度, 下载页横幅据此显示. */
    val episodeStates: StateFlow<Map<String, LibraryEpisodeState>> = _episodeStates.asStateFlow()

    private val _bulkProgress = MutableStateFlow<LibraryBulkProgress?>(null)

    /** 批量整理/校验/转移的总进度, `null` 表示没有在跑批量任务. */
    val bulkProgress: StateFlow<LibraryBulkProgress?> = _bulkProgress.asStateFlow()

    private val _tasks = MutableStateFlow<List<LibraryBulkProgress>>(emptyList())

    /**
     * 正在跑或排队中的批量任务. 每个番剧只关心自己那批 (按 cacheIds 过滤),
     * 这样在 A 番剧点校验、再去 B 番剧点校验时, 两边都能看到自己的状态 (B 显示"排队中").
     */
    val tasks: StateFlow<List<LibraryBulkProgress>> = _tasks.asStateFlow()

    private val _lastBulkResult = MutableStateFlow<LibraryBulkProgress?>(null)

    /**
     * 上一次批量任务跑完的结果. 跑完不清空, 让下载页能一直显示"校验完成 x/y · 失败 n",
     * 否则进度条一消失用户就不知道到底有没有校验、有没有成功.
     */
    val lastBulkResult: StateFlow<LibraryBulkProgress?> = _lastBulkResult.asStateFlow()

    private fun setStage(
        cacheId: String,
        stage: LibraryStage,
        progress: Float = 0f,
        message: String? = null,
        targetPath: String? = null,
    ) {
        val previous = _episodeStates.value[cacheId]
        _episodeStates.value = _episodeStates.value + (
                cacheId to LibraryEpisodeState(
                    cacheId = cacheId,
                    stage = stage,
                    progress = progress.coerceIn(0f, 1f),
                    message = message ?: if (stage == LibraryStage.VERIFY_FAILED) previous?.message else null,
                    targetPath = targetPath ?: if (stage == LibraryStage.TRANSFERRED) previous?.targetPath else null,
                )
                )
    }

    private val _issues = MutableStateFlow<List<DownloadLibraryIssue>>(emptyList())
    val issues: StateFlow<List<DownloadLibraryIssue>> = _issues.asStateFlow()

    private var started = false

    /**
     * 订阅下载状态, 开始自动整理. 只应在初始化时调用一次.
     */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            mediaCacheSettings.flow.collect { settings ->
                // 无论开关状态, 都要把下载库目录登记为受保护路径, 避免缓存清理误删
                val root = resolveRootDir(settings)
                DownloadLibraryLocations.setProtectedRoots(listOf(root))
                DownloadLibraryLocations.attachStore(libraryMapPath(root))
            }
        }
        startAutoVerifyLoop()
        scope.launch {
            downloads.snapshots().collect { snapshots ->
                // 有下载在进行时顶住前台服务, 顺便把进度放进通知栏, 避免切到后台后下载被系统掐断
                runCatching {
                    // 整部番已经全部下载完的 (比如紫罗兰永恒花园 14/14), 它的单集完全不参与总进度;
                    // 其余番剧里只算还没下完的集.
                    val fullyDoneSubjects = snapshots
                        .groupBy { it.metadata.subjectId }
                        .filterValues { group -> group.all { it.status == MediaCacheState.COMPLETED } }
                        .keys
                    val active = snapshots.filter {
                        it.metadata.subjectId !in fullyDoneSubjects &&
                            (it.status == MediaCacheState.IN_PROGRESS || it.status == MediaCacheState.PAUSED)
                    }
                    val percents = active.map { snapshot ->
                        ((snapshot.progress.getOrNull() ?: 0f) * 100).toInt().coerceIn(0, 100)
                    }
                    DownloadKeepAliveHolder.impl?.update(
                        DownloadProgressState(
                            activeCount = active.count { it.status == MediaCacheState.IN_PROGRESS },
                            completedCount = 0,
                            totalCount = active.size,
                            overallPercent = if (percents.isEmpty()) 0 else percents.sum() / percents.size,
                            speedBytesPerSecond = snapshots
                                .mapNotNull { it.downloadSpeed.takeIf { size -> !size.isUnspecified } }
                                .sumOf { it.inBytes }
                                .takeIf { it > 0 },
                            items = active.sortedByDescending { it.progress.getOrNull() ?: 0f }.map { snapshot ->
                                DownloadProgressItem(
                                    title = buildString {
                                        append(snapshot.metadata.episodeSort)
                                        if (snapshot.metadata.episodeName.isNotBlank()) {
                                            append(' ')
                                            append(snapshot.metadata.episodeName)
                                        }
                                    },
                                    percent = ((snapshot.progress.getOrNull() ?: 0f) * 100).toInt().coerceIn(0, 100),
                                    paused = snapshot.status == MediaCacheState.PAUSED,
                                )
                            },
                        ),
                    )
                }
                val settings = mediaCacheSettings.flow.first()
                val root = resolveRootDir(settings)
                DownloadLibraryLocations.setProtectedRoots(listOf(root))
                DownloadLibraryLocations.attachStore(libraryMapPath(root))
                // 删掉的集不该再留着"校验未通过"的提示, 这里按当前下载列表自愈一遍
                runCatching {
                    val alive = snapshots.mapTo(HashSet()) { it.id }
                    if (_issues.value.any { it.cacheId !in alive }) {
                        _issues.value = _issues.value.filter { it.cacheId in alive }
                    }
                    if (_episodeStates.value.keys.any { it !in alive }) {
                        _episodeStates.value = _episodeStates.value.filterKeys { it in alive }
                    }
                }
                if (!settings.downloadLibraryEnabled) return@collect
                for (snapshot in snapshots) {
                    if (snapshot.status != MediaCacheState.COMPLETED) {
                        // 重新下载 (删除后再次下载) 会先离开 COMPLETED. 这里必须同时清掉失败计数和
                        // "已整理"标记, 否则上一轮的记录会让这一轮被直接跳过, 文件就只留在缓存目录里.
                        automaticFailures.remove(snapshot.id)
                        exportedKeys.removeAll { it.startsWith(snapshot.id + "|") }
                        DownloadLibraryLocations.remove(snapshot.id)
                        continue
                    }
                    val download = downloads.findDownload(snapshot.id) ?: continue
                    // 进程重启后恢复"缓存 -> 下载库文件"的映射, 让播放可以直接读本地文件.
                    var mapped = DownloadLibraryLocations.pathFor(download.id)
                    if (mapped != null && !java.nio.file.Files.exists(java.nio.file.Paths.get(mapped))) {
                        // 记录还在但文件没了 (被手动删除, 或上一次搬到一半中断), 清掉记录重新整理
                        DownloadLibraryLocations.remove(download.id)
                        exportedKeys.removeAll { it.startsWith(download.id + "|") }
                        mapped = null
                    }
                    if (mapped == null) {
                        mapped = locateExistingLibraryFile(download, settings)?.also { path ->
                            DownloadLibraryLocations.put(download.id, path)
                        }
                    }
                    if (mapped == null) {
                        // 已下载完成却找不到下载库里的文件: 不管之前有没有"已整理"标记, 都强制再整理一次.
                        // 用冷却时间避免每秒快照都重复搬运同一个文件.
                        val lastForced = forcedExports[download.id]
                        if (lastForced == null || lastForced.elapsedNow() > FORCED_EXPORT_COOLDOWN) {
                            forcedExports[download.id] = TimeSource.Monotonic.markNow()
                            scheduleExport(download, settings, manual = true)
                        }
                    } else {
                        forcedExports.remove(download.id)
                        scheduleExport(download, settings, manual = false)
                    }
                }
            }
        }
    }

    /**
     * 后台自动巡检: 每隔 [MediaCacheSettings.downloadLibraryAutoVerifyIntervalMinutes] 分钟,
     * 挑最多 [MediaCacheSettings.downloadLibraryAutoVerifyBatch] 集还没转移的做一次校验.
     * 处理的是"手动点校验容易被忘掉"的情况, 关掉开关就完全不跑.
     */
    private fun startAutoVerifyLoop() {
        scope.launch {
            var lastRun = TimeSource.Monotonic.markNow()
            while (true) {
                delay(60.seconds)
                val settings = runCatching { mediaCacheSettings.flow.first() }.getOrNull() ?: continue
                if (!settings.downloadLibraryEnabled || !settings.downloadLibraryVerify) continue
                if (!settings.downloadLibraryAutoVerifyEnabled) continue
                val interval = settings.downloadLibraryAutoVerifyIntervalMinutes.coerceIn(5, 24 * 60).minutes
                if (lastRun.elapsedNow() < interval) continue
                lastRun = TimeSource.Monotonic.markNow()
                val states = _episodeStates.value
                val batchSize = settings.downloadLibraryAutoVerifyBatch.coerceIn(1, 50)
                val candidates = buildList {
                    for (download in downloads.downloads.value) {
                        if (size >= batchSize) break
                        if (states[download.id]?.stage == LibraryStage.TRANSFERRED) continue
                        val state = runCatching { download.cache.state.first() }.getOrNull() ?: continue
                        if (state == MediaCacheState.COMPLETED) add(download.id)
                    }
                }
                if (candidates.isEmpty()) continue
                runCatching {
                    runTasks(
                        candidates,
                        mode = settings.downloadLibraryVerifyMode,
                        sampleCount = settings.downloadLibraryVerifySamples,
                    )
                }
            }
        }
    }

    /**
     * 整理当前所有已完成的下载, 忽略"已整理"缓存, 用于设置页的手动整理.
     */
    suspend fun organizeAll(): DownloadLibraryReport {
        val settings = mediaCacheSettings.flow.first()
        _busy.value = true
        try {
            val targets = downloads.downloads.value.filter { it.cache.state.first() == MediaCacheState.COMPLETED }
            val targetIds = targets.mapTo(HashSet()) { it.id }
            _bulkProgress.value = LibraryBulkProgress(0, targets.size, "正在整理已完成下载", cacheIds = targetIds)
            val report = exportSlots.withPermit {
                var result = DownloadLibraryReport(rootDir = resolveRootDir(settings))
                exportedKeys.clear()
                automaticFailures.clear()
                var done = 0
                for (download in targets) {
                    currentCoroutineContext().ensureActive()
                    runCatching { exportOne(download, settings) }
                        .onSuccess { result = result + it }
                    done++
                    _bulkProgress.value = LibraryBulkProgress(
                        done, targets.size, "正在整理已完成下载", cacheIds = targetIds,
                    )
                }
                result
            }
            _lastReport.value = report
            _lastBulkResult.value = LibraryBulkProgress(
                done = targets.size,
                total = targets.size,
                label = "整理完成",
                failed = report.failed + report.broken,
                cacheIds = targetIds,
            )
            return report
        } finally {
            _bulkProgress.value = null
            _busy.value = false
        }
    }

    /**
     * 整理单个下载. 用于下载完成后的自动触发.
     */
    suspend fun exportNow(download: MediaDownload): DownloadLibraryReport {
        val settings = mediaCacheSettings.flow.first()
        val report = exportSlots.withPermit { exportOne(download, settings) }
        _lastReport.value = report
        return report
    }

    /**
     * 在下载库中查找这一集已经存在的文件 (扩展名未知, 依次尝试常见容器后缀).
     */
    private fun locateExistingLibraryFile(download: MediaDownload, settings: MediaCacheSettings): String? {
        val root = resolveRootDir(settings)
        val metadata = download.metadata
        val origin = download.cache.origin
        for (extension in CANDIDATE_EXTENSIONS) {
            val relative = DownloadLibraryPaths.relativePath(
                metadata = metadata,
                origin = origin,
                extension = extension,
                layout = settings.downloadLibraryLayout,
                naming = settings.downloadLibraryNaming,
            )
            val path = appendRelative(root, relative, 0)
            if (path.exists()) return path.absolutePath
        }
        return null
    }

    /**
     * 下载库根目录. 设置为空时使用平台默认目录.
     */
    private fun libraryMapPath(root: String): String =
        root.trimEnd('/', '\\') + "/.animeko-library-map.txt"

    fun resolveRootDir(settings: MediaCacheSettings): String =
        settings.downloadLibraryDir?.takeIf { it.isNotBlank() } ?: defaultLibraryDir

    /**
     * 当前设置下, 这一集在下载库中的目录与文件名, 供设置页预览.
     */
    fun previewPath(
        metadata: MediaCacheMetadata,
        origin: Media,
        settings: MediaCacheSettings,
    ): String {
        val root = resolveRootDir(settings)
        val relative = DownloadLibraryPaths.relativePath(
            metadata = metadata,
            origin = origin,
            extension = "mkv",
            layout = settings.downloadLibraryLayout,
            naming = settings.downloadLibraryNaming,
        )
        return (listOf(root) + relative).joinToString("/")
    }

    private fun scheduleExport(download: MediaDownload, settings: MediaCacheSettings, manual: Boolean) {
        val key = exportKey(download, settings)
        if (!manual && key in exportedKeys) return
        if (!manual && (automaticFailures[download.id] ?: 0) >= MAX_AUTOMATIC_FAILURES) return
        scope.launch {
            val allowed = exportLock.withLock {
                if (key in runningExports) false else {
                    runningExports.add(key)
                    true
                }
            }
            if (!allowed) return@launch
            try {
                val report = exportSlots.withPermit { exportOne(download, settings) }
                _lastReport.value = _lastReport.value + report
                if (report.failed == 0) {
                    exportedKeys.add(key)
                    automaticFailures.remove(download.id)
                } else {
                    automaticFailures[download.id] = (automaticFailures[download.id] ?: 0) + 1
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(e) { "Failed to export download ${download.id} to download library" }
                automaticFailures[download.id] = (automaticFailures[download.id] ?: 0) + 1
            } finally {
                exportLock.withLock { runningExports.remove(key) }
            }
        }
    }

    private suspend fun exportOne(
        download: MediaDownload,
        settings: MediaCacheSettings,
        skipVerify: Boolean = false,
        /// 用户手动要求再校验一次: 不管之前是否校验/转移过, 都重新解码抽样一遍.
        forceVerify: Boolean = false,
        /// 本次任务临时覆盖校验精度, `null` 表示跟设置走.
        mode: VerifyMode? = null,
        /// 本次任务临时覆盖抽样点数, `null` 表示跟设置走.
        sampleCountOverride: Int? = null,
    ): DownloadLibraryReport {
        val root = resolveRootDir(settings)
        val media = download.cache.origin
        val metadata = download.cache.metadata

        if (!linker.ensureDirectory(root)) {
            logger.warn { "Download library directory is not writable: $root" }
            return DownloadLibraryReport(failed = 1, rootDir = root)
        }

        val localFile = try {
            download.cache.getCachedMedia().download as? ResourceLocation.LocalFile
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(e) { "Cannot resolve local file of ${download.id}, skip library export" }
            null
        } ?: return DownloadLibraryReport(failed = 1, rootDir = root)

        // m3u8 合并出来的缓存文件往往没有扩展名 (形如 http-v2-<hash>), 这时按 mp4 命名,
        // 否则会出现 "SP05 xxx." 这种带尾点的文件名.
        val extension = localFile.filePath.substringAfterLast('.', "").lowercase().ifBlank { "mp4" }
        val expectedBytes = runCatching {
            val total = download.cache.fileStats.first().totalSize
            if (total.isUnspecified) -1L else total.inBytes
        }.getOrNull() ?: -1L

        // 先校验原始文件: 校验不过就不转移 (转移一个坏文件只是浪费空间), 并且不删缓存,
        // 这样"按原来源重试"还能复用; 用户想强行留着也可以选"强制转移".
        var sourceIssue: DownloadLibraryIssue? = null
        if (settings.downloadLibraryVerify && !skipVerify) {
            if (!forceVerify) {
                // 已经转移过的集不必重来 (用户想再校验一次时走 forceVerify)
                val existing = DownloadLibraryLocations.pathFor(download.id)
                if (existing != null && java.nio.file.Files.exists(java.nio.file.Paths.get(existing))) {
                    setStage(download.id, LibraryStage.TRANSFERRED, 1f, targetPath = existing)
                    return DownloadLibraryReport(skipped = 1, rootDir = root)
                }
            }
            var verifyProgress = 0f
            var verifyLabel: String? = null
            setStage(download.id, LibraryStage.VERIFYING, 0f)
            val sourceProbe = linker.probeVideoChecked(
                localFile.filePath, extension, expectedBytes,
                mode = mode ?: settings.downloadLibraryVerifyMode,
                sampleCount = sampleCountOverride ?: settings.downloadLibraryVerifySamples,
                onProgress = { progress ->
                    verifyProgress = progress
                    setStage(download.id, LibraryStage.VERIFYING, progress, message = verifyLabel)
                },
                onLabel = { label ->
                    verifyLabel = label
                    setStage(download.id, LibraryStage.VERIFYING, verifyProgress, message = label)
                },
            )
            if (!sourceProbe.ok) {
                sourceIssue = buildIssue(download, media, metadata, localFile.filePath, sourceProbe)
                setStage(download.id, LibraryStage.VERIFY_FAILED, 1f, message = sourceProbe.reason)
                upsertIssue(sourceIssue)
                logger.warn { "Video integrity check failed for ${download.id}: ${sourceIssue.reason}" }
                return DownloadLibraryReport(broken = 1, failed = 0, rootDir = root)
            }
            setStage(download.id, LibraryStage.VERIFIED, 1f)
        } else if (!skipVerify) {
            setStage(download.id, LibraryStage.SKIPPED, 1f)
        }
        setStage(download.id, LibraryStage.TRANSFERRING, 0f)
        val relative = DownloadLibraryPaths.relativePath(
            metadata = metadata,
            origin = media,
            extension = extension,
            layout = settings.downloadLibraryLayout,
            naming = settings.downloadLibraryNaming,
        )

        // BT 资源要留一份给做种, 只能用硬链接; 网页(m3u8/http)资源直接移动,
        // 缓存目录里不再留第二份, 播放也读下载库里的文件.
        val moveInsteadOfLink = settings.downloadLibraryDeleteSource &&
                media.kind != MediaSourceKind.BitTorrent

        var writtenTarget = appendRelative(root, relative, suffixIndex = 0)
        var result = transfer(localFile.filePath, writtenTarget.absolutePath, settings, moveInsteadOfLink)
        if (result is LibraryLinkResult.Conflict) {
            // 同一集已存在另一份内容 (不同分辨率/不同字幕), 换一个带序号的文件名, 不覆盖已有文件.
            var index = 2
            while (index <= MAX_NAME_VARIANTS) {
                val variant = appendRelative(root, relative, suffixIndex = index)
                val attempt = transfer(localFile.filePath, variant.absolutePath, settings, moveInsteadOfLink)
                if (attempt !is LibraryLinkResult.Conflict) {
                    result = attempt
                    writtenTarget = variant
                    break
                }
                index++
            }
        }

        var metadataFiles = 0
        if (settings.downloadLibraryMediaMetadata) {
            if (linker.writeText(
                    appendRelative(root, DownloadLibraryPaths.episodeNfoRelativePath(relative), 0).absolutePath,
                    DownloadLibraryPaths.episodeNfoContent(metadata),
                )
            ) {
                metadataFiles++
            }
            val tvShowNfo = appendRelative(root, DownloadLibraryPaths.tvShowNfoRelativePath(metadata), 0)
            if (!tvShowNfo.exists()) {
                if (linker.writeText(tvShowNfo.absolutePath, DownloadLibraryPaths.tvShowNfoContent(metadata))) {
                    metadataFiles++
                }
            }
        }

        val baseReport = when (result) {
            LibraryLinkResult.Linked -> DownloadLibraryReport(
                exported = 1,
                linked = 1,
                metadataFiles = metadataFiles,
                rootDir = root,
            )

            LibraryLinkResult.Copied -> DownloadLibraryReport(
                exported = 1,
                copied = 1,
                metadataFiles = metadataFiles,
                rootDir = root,
            )

            LibraryLinkResult.Moved -> DownloadLibraryReport(
                exported = 1,
                moved = 1,
                metadataFiles = metadataFiles,
                rootDir = root,
            )

            LibraryLinkResult.AlreadyPresent -> DownloadLibraryReport(
                skipped = 1,
                metadataFiles = metadataFiles,
                rootDir = root,
            )

            is LibraryLinkResult.Failed -> {
                logger.warn { "Failed to write ${writtenTarget.absolutePath} into download library: ${result.message}" }
                setStage(download.id, LibraryStage.TRANSFER_FAILED, 0f, message = result.message)
                DownloadLibraryReport(failed = 1, metadataFiles = metadataFiles, rootDir = root)
            }

            LibraryLinkResult.Conflict -> {
                logger.warn { "Too many conflicts for ${writtenTarget.absolutePath}, skip library export" }
                DownloadLibraryReport(failed = 1, metadataFiles = metadataFiles, rootDir = root)
            }
        }

        if (baseReport.failed > 0) {
            return baseReport
        }

        // 记录"这一集的缓存现在在哪", 播放时直接读这个本地文件.
        DownloadLibraryLocations.put(download.id, writtenTarget.absolutePath)

        // 跨分区复制出来的文件再验一次, 防止搬运过程中写坏.
        if (settings.downloadLibraryVerify && sourceIssue == null && result is LibraryLinkResult.Copied) {
            val probe = linker.probeVideoChecked(
                writtenTarget.absolutePath, extension, expectedBytes,
                mode = mode ?: settings.downloadLibraryVerifyMode,
                sampleCount = sampleCountOverride ?: settings.downloadLibraryVerifySamples,
            )
            if (!probe.ok) {
                linker.deleteFile(writtenTarget.absolutePath)
                DownloadLibraryLocations.remove(download.id)
                val issue = buildIssue(download, media, metadata, localFile.filePath, probe)
                upsertIssue(issue)
                setStage(download.id, LibraryStage.VERIFY_FAILED, 1f, message = probe.reason)
                logger.warn { "Copied file is broken for ${download.id}: ${issue.reason}" }
                return baseReport.copy(broken = 1)
            }
        }

        // 清掉同目录下遗留的无扩展名缓存残片 (形如 http-v2-<hash>): 老版本搬家中断时会留下,
        // 它们和刚写好的正式文件是同一集的内容, 留着只是白白占空间.
        runCatching {
            val targetPath = writtenTarget.absolutePath
            val dirPath = targetPath.substringBeforeLast('/')
            val targetName = targetPath.substringAfterLast('/')
            if (dirPath.isNotEmpty() && dirPath != targetPath) {
                for (name in linker.listFiles(dirPath)) {
                    if (name.startsWith("http-v2-") && !name.contains('.') && name != targetName) {
                        linker.deleteFile("$dirPath/$name")
                    }
                }
            }
        }

        setStage(download.id, LibraryStage.TRANSFERRED, 1f, targetPath = writtenTarget.absolutePath)
        removeIssue(download.id)

        // 校验通过. 网页资源已经在搬运时删除源文件, 这里不再动缓存记录, 以便播放继续使用下载库里的文件.
        var deletedSources = if (moveInsteadOfLink) 1 else 0
        if (!moveInsteadOfLink && settings.downloadLibraryDeleteSource) {
            // BT: 文件被硬链接共享, 删掉记录会停止做种, 交给用户自己决定; 这里只标记已处理.
            deletedSources = 0
        }

        return baseReport.copy(deletedSources = deletedSources).also {
            logger.info {
                "Download library export: ${download.id} -> ${writtenTarget.absolutePath}, " +
                        "linked=${it.linked}, copied=${it.copied}, skipped=${it.skipped}, " +
                        "broken=${it.broken}, deletedSources=${it.deletedSources}"
            }
        }
    }

    private fun buildIssue(
        download: MediaDownload,
        media: Media,
        metadata: MediaCacheMetadata,
        path: String,
        probe: VideoProbeResult,
    ): DownloadLibraryIssue = DownloadLibraryIssue(
        cacheId = download.id,
        subjectId = metadata.subjectId,
        episodeId = metadata.episodeId,
        subjectName = metadata.subjectNameCN ?: metadata.subjectNames.firstOrNull() ?: "未知番剧",
        episodeSort = metadata.episodeSort.toString(),
        episodeName = metadata.episodeName,
        path = path,
        sourceName = media.mediaSourceId,
        reason = probe.reason ?: "文件结构不完整",
        sizeBytes = probe.sizeBytes,
    )

    /**
     * 删除这些缓存对应的下载库文件 (视频与同名 `.nfo`).
     *
     * 用于用户在软件内删除下载时选择"同时删除下载目录里的文件". 返回实际删掉的视频数量.
     */
    suspend fun deleteEpisodeFiles(cacheIds: Collection<String>): Int {
        if (cacheIds.isEmpty()) return 0
        val settings = mediaCacheSettings.flow.first()
        var deleted = 0
        for (cacheId in cacheIds) {
            val path = DownloadLibraryLocations.pathFor(cacheId)
                ?: downloads.findDownload(cacheId)?.let { locateExistingLibraryFile(it, settings) }
            if (path != null) {
                if (linker.deleteFile(path)) deleted++
                // 同名 .nfo (含 tvshow.nfo 不动, 同目录可能还有别的集)
                linker.deleteFile(path.substringBeforeLast('.', path) + ".nfo")
            }
            DownloadLibraryLocations.remove(cacheId)
            removeIssue(cacheId)
            automaticFailures.remove(cacheId)
            exportedKeys.removeAll { it.startsWith(cacheId + "|") }
        }
        return deleted
    }

    fun forgetLocation(cacheId: String) {
        DownloadLibraryLocations.remove(cacheId)
    }

    private fun upsertIssue(issue: DownloadLibraryIssue) {
        _issues.value = _issues.value.filterNot { it.cacheId == issue.cacheId } + issue
    }

    /** 用户忽略某条问题, 或者重新下载成功后清除. */
    fun removeIssue(cacheId: String) {
        if (_issues.value.none { it.cacheId == cacheId }) return
        _issues.value = _issues.value.filterNot { it.cacheId == cacheId }
    }

    /**
     * 这些集已经从下载列表里删掉了, 顺手清掉它们的校验失败提示和阶段记录.
     * 否则用户删完还会看到"下载后校验未通过 / 文件不存在"的弹窗.
     */
    fun forgetEpisodes(cacheIds: Collection<String>) {
        if (cacheIds.isEmpty()) return
        val keys = cacheIds.toSet()
        removeIssues(keys)
        _episodeStates.value = _episodeStates.value.filterKeys { it !in keys }
        keys.forEach {
            automaticFailures.remove(it)
            forcedExports.remove(it)
            runningExports.remove(it)
        }
    }

    fun removeIssues(cacheIds: Collection<String>) {
        if (cacheIds.isEmpty()) return
        val keys = cacheIds.toSet()
        _issues.value = _issues.value.filterNot { it.cacheId in keys }
    }

    /**
     * 这一集在下载库里的文件路径, 没转移过返回 `null`. 供 UI 复制路径/打开所在文件夹.
     */
    suspend fun libraryPathOf(cacheId: String): String? {
        DownloadLibraryLocations.pathFor(cacheId)?.takeIf { java.nio.file.Files.exists(java.nio.file.Paths.get(it)) }
            ?.let { return it }
        val download = downloads.findDownload(cacheId) ?: return null
        val settings = mediaCacheSettings.flow.first()
        return locateExistingLibraryFile(download, settings)
    }

    /**
     * 忽略校验, 直接把这一集搬进下载库 (用户确认"文件我看着能播"时用).
     */
    suspend fun forceTransfer(cacheId: String): Boolean {
        val download = downloads.findDownload(cacheId) ?: return false
        val settings = mediaCacheSettings.flow.first()
        val report = exportSlots.withPermit { exportOne(download, settings, skipVerify = true) }
        _lastReport.value = _lastReport.value + report
        if (report.failed == 0 && report.broken == 0) {
            exportedKeys.add(exportKey(download, settings))
        }
        return report.failed == 0 && report.broken == 0
    }

    /**
     * 对指定集批量执行"校验 -> 转移" ([transferOnly] 为 `true` 时跳过校验直接转移, 用于强制转移).
     * 下载页顶部的"校验"/"转移"按钮和整理全部都走这里, 过程中通过 [bulkProgress] 报告进度.
     */
    /**
     * 取消涉及 [cacheIds] 里任意一集的批量任务. 返回是否真的取消了什么.
     *
     * 排队中的任务也会被取消 (它在等并发槽, 取消是即时生效的).
     */
    suspend fun cancelTasks(cacheIds: Collection<String>): Boolean {
        val targets = cacheIds.toSet()
        if (targets.isEmpty()) return false
        val victims = runningTaskLock.withLock {
            runningTaskJobs.filterKeys { key -> key.any { it in targets } }.values.toList()
        }
        victims.forEach { it.cancel() }
        return victims.isNotEmpty()
    }

    suspend fun runTasks(
        cacheIds: Collection<String>,
        transferOnly: Boolean = false,
        forceVerify: Boolean = false,
        mode: VerifyMode? = null,
        sampleCount: Int? = null,
    ): Int {
        if (cacheIds.isEmpty()) return 0
        val settings = mediaCacheSettings.flow.first()
        val targets = cacheIds.mapNotNull { id -> downloads.findDownload(id) }
        val ids = targets.mapTo(HashSet()) { it.id }
        // 重复点"校验": 这一批已经在跑/排队中, 就不要再起一个, 否则会把正在跑的进度条换成"排队中",
        // 而且取消按钮指向的是新任务, 旧任务看起来就"取消不了".
        val alreadyRunning = _tasks.value.any { it.cacheIds.isNotEmpty() && it.cacheIds.any { id -> id in ids } }
        if (alreadyRunning) {
            logger.info { "Library task for ${ids.size} episode(s) is already running, ignore duplicate request" }
            return 0
        }
        val effectiveMode = if (transferOnly) null else (mode ?: settings.downloadLibraryVerifyMode)
        _busy.value = true
        var failed = 0
        var done = 0
        val label = when {
            transferOnly -> "正在转移"
            effectiveMode == VerifyMode.FULL_DECODE -> "正在整片解码校验并转移"
            effectiveMode == VerifyMode.KEYFRAME -> "正在关键帧扫描校验并转移"
            effectiveMode == VerifyMode.FAST_SCAN -> "正在全片扫描校验并转移"
            else -> "正在校验并转移"
        }
        fun publish(text: String) {
            val progress = LibraryBulkProgress(
                done = done, total = targets.size, label = text,
                failed = failed, cacheIds = ids, mode = effectiveMode,
            )
            _tasks.value = _tasks.value.filterNot { it.cacheIds == ids } + progress
            _bulkProgress.value = progress
        }
        // 一集要校验几十秒, 顶部进度条只看"完成了几集"就会一直停在 0;
        // 这里把当前这一集的进度也并进去, 让总进度随单集进度一起走.
        fun publishCurrent(progress: Float) {
            val updated = _tasks.value.map {
                if (it.cacheIds == ids) it.copy(current = progress.coerceIn(0f, 1f)) else it
            }
            _tasks.value = updated
            updated.firstOrNull { it.cacheIds == ids }?.let { _bulkProgress.value = it }
        }
        publish("排队中")
        var cancelled = false
        val selfJob = currentCoroutineContext()[Job]
        if (selfJob != null) runningTaskLock.withLock { runningTaskJobs[ids] = selfJob }
        try {
            exportSlots.withPermit {
                publish(label)
                coroutineScope {
                    var currentId: String? = null
                    val watcher = launch {
                        while (true) {
                            delay(400)
                            val id = currentId ?: continue
                            val state = _episodeStates.value[id] ?: continue
                            if (state.isBusy) publishCurrent(state.progress)
                        }
                    }
                    try {
                        for (download in targets) {
                            // 用户点了"取消"就不用再跑下一集
                            currentCoroutineContext().ensureActive()
                            currentId = download.id
                            val report = runCatching {
                                exportOne(
                                    download, settings,
                                    skipVerify = transferOnly, forceVerify = forceVerify,
                                    mode = effectiveMode, sampleCountOverride = sampleCount,
                                )
                            }
                                .getOrElse {
                                    failed++
                                    DownloadLibraryReport(failed = 1, rootDir = resolveRootDir(settings))
                                }
                            if (report.failed > 0 || report.broken > 0) failed++
                            _lastReport.value = _lastReport.value + report
                            done++
                            currentId = null
                            publish(label)
                        }
                    } finally {
                        watcher.cancel()
                    }
                }
            }
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            _lastBulkResult.value = LibraryBulkProgress(
                done = done,
                total = targets.size,
                label = when {
                    cancelled -> "已取消"
                    transferOnly -> "转移完成"
                    else -> "校验完成"
                },
                failed = failed,
                cacheIds = ids,
                mode = effectiveMode,
            )
            _tasks.value = _tasks.value.filterNot { it.cacheIds == ids }
            if (_tasks.value.isEmpty()) _bulkProgress.value = null
            _busy.value = _tasks.value.isNotEmpty()
            runningTaskLock.withLock { runningTaskJobs.remove(ids) }
        }
        return failed
    }

    /**
     * 按原来的来源重新下载一集: 先删掉缓存记录与损坏的下载库文件, 再用同一个 [Media] 重新创建下载.
     */
    suspend fun retryIssue(issue: DownloadLibraryIssue, deleteLibraryFile: Boolean = true): Boolean {
        val download = downloads.findDownload(issue.cacheId)
        val media = download?.origin
        val metadata = download?.metadata
        if (deleteLibraryFile) {
            runCatching { linker.deleteFile(issue.path) }
        }
        if (download == null || media == null || metadata == null) {
            removeIssue(issue.cacheId)
            return false
        }
        downloads.delete(download)
        removeIssue(issue.cacheId)
        automaticFailures.remove(issue.cacheId)
        return try {
            downloads.createDownload(
                media = media,
                metadata = metadata,
                episodeMetadata = EpisodeMetadata(
                    title = metadata.episodeName,
                    ep = metadata.episodeEp,
                    sort = metadata.episodeSort,
                ),
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(e) { "Failed to retry download ${issue.cacheId}" }
            false
        }
    }

    /**
     * 批量按原来源重试, 返回成功的数量.
     */
    suspend fun retryIssues(issues: List<DownloadLibraryIssue>): Int {
        var succeeded = 0
        for (issue in issues) {
            if (retryIssue(issue)) succeeded++
        }
        return succeeded
    }

    /**
     * 只删除: 清掉缓存记录与下载库里的损坏文件, 不重新下载.
     */
    suspend fun deleteIssue(issue: DownloadLibraryIssue): Boolean {
        downloads.findDownload(issue.cacheId)?.let {
            runCatching { downloads.delete(it) }
        }
        val removed = runCatching { linker.deleteFile(issue.path) }.getOrDefault(false)
        DownloadLibraryLocations.remove(issue.cacheId)
        removeIssue(issue.cacheId)
        automaticFailures.remove(issue.cacheId)
        return removed
    }

    suspend fun deleteIssues(issues: List<DownloadLibraryIssue>): Int {
        var count = 0
        for (issue in issues) {
            if (deleteIssue(issue)) count++
        }
        return count
    }

    private suspend fun transfer(
        sourcePath: String,
        targetPath: String,
        settings: MediaCacheSettings,
        move: Boolean,
    ): LibraryLinkResult = if (move) {
        linker.moveFile(sourcePath, targetPath)
    } else {
        linker.linkOrCopy(sourcePath, targetPath, settings.downloadLibraryHardLink)
    }

    /**
     * 把相对路径拼接为绝对路径; [suffixIndex] 大于 0 时在文件名后追加 ` (n)`.
     */
    private fun appendRelative(root: String, relative: List<String>, suffixIndex: Int): SystemPath {
        val fileName = relative.last()
        val suffixed = if (suffixIndex <= 1) {
            fileName
        } else {
            val base = fileName.substringBeforeLast('.', fileName)
            val extension = fileName.substringAfterLast('.', "")
            if (extension.isEmpty()) "$base ($suffixIndex)" else "$base ($suffixIndex).$extension"
        }
        val dirs = relative.dropLast(1)
        return Path(root).resolve(*dirs.toTypedArray()).resolve(suffixed).inSystem
    }

    private fun exportKey(download: MediaDownload, settings: MediaCacheSettings): String =
        listOf(
            download.id,
            resolveRootDir(settings),
            settings.downloadLibraryLayout.name,
            settings.downloadLibraryNaming.name,
            settings.downloadLibraryMediaMetadata.toString(),
        ).joinToString("|")

    private companion object {
        private val logger = logger<DownloadLibraryManager>()
        private const val MAX_AUTOMATIC_FAILURES = 2
        private val FORCED_EXPORT_COOLDOWN = 20.seconds
        private const val MAX_NAME_VARIANTS = 20

        /** 同时进行的"校验+转移"批次数. 校验本身是 I/O + 单线程解码, 2 个并行足够快又不会互相拖死. */
        private const val MAX_PARALLEL_LIBRARY_TASKS = 2
        private val CANDIDATE_EXTENSIONS = listOf("mkv", "mp4", "ts", "webm", "avi", "flv")
    }
}
