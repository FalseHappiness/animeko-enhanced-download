/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.download

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import me.him188.ani.app.data.repository.player.EpisodePlayHistoryRepository
import me.him188.ani.app.data.repository.subject.OfflineSubjectDisplayInfo
import me.him188.ani.app.data.repository.subject.SubjectCollectionRepository
import me.him188.ani.app.domain.media.download.DownloadOperation
import kotlinx.coroutines.launch
import me.him188.ani.app.domain.media.download.DownloadOperations
import me.him188.ani.app.domain.media.library.DownloadLibraryIssue
import me.him188.ani.app.domain.media.library.LibraryBulkProgress
import me.him188.ani.app.domain.media.library.VerifyMode
import me.him188.ani.app.domain.media.library.LibraryEpisodeState
import me.him188.ani.app.domain.media.library.DownloadLibraryManager
import me.him188.ani.app.domain.media.download.MediaDownloadManager
import me.him188.ani.app.ui.download.components.DownloadItem
import me.him188.ani.app.ui.download.components.SubjectDownloadGroup
import me.him188.ani.app.ui.download.components.toDownloadItem
import me.him188.ani.app.ui.download.subject.SubjectDownloadsPresenter
import me.him188.ani.app.ui.download.subject.SubjectDownloadsPresenterFactory
import me.him188.ani.app.ui.foundation.AbstractViewModel
import me.him188.ani.datasources.api.topic.UnifiedCollectionType
import me.him188.ani.utils.coroutines.sampleWithInitial

/**
 * 全局下载管理页面: 所有存储中的下载按条目分组展示.
 *
 * @param coroutineContext [backgroundScope] 的额外 context, 测试时传入测试调度器.
 */
class DownloadManagementViewModel(
    downloadManager: MediaDownloadManager,
    subjects: SubjectCollectionRepository,
    histories: EpisodePlayHistoryRepository,
    operations: DownloadOperations,
    private val presenters: SubjectDownloadsPresenterFactory,
    private val libraryManager: DownloadLibraryManager? = null,
    coroutineContext: CoroutineContext = EmptyCoroutineContext,
) : AbstractViewModel(coroutineContext) {
    private val operationRunner = DownloadOperationRunner(operations, backgroundScope)

    private val currentSubjectPresenter = MutableStateFlow<SubjectDownloadsPresenter?>(null)

    /**
     * 详情栏展示的条目, `null` 表示未展示.
     */
    val subjectPresenter: StateFlow<SubjectDownloadsPresenter?> = currentSubjectPresenter.asStateFlow()

    /**
     * 上一条目的实例被关闭, 其选源会话随之取消; 相同条目不做任何事.
     * @param subjectName 已知的条目名, 在条目信息加载完成前作为标题
     */
    fun selectSubject(subjectId: Int?, subjectName: String? = null) {
        val previous = currentSubjectPresenter.value
        if (previous?.subjectId == subjectId) return
        currentSubjectPresenter.value = subjectId?.let { presenters.create(it, backgroundScope, subjectName) }
        previous?.close()
    }
    private val downloads = downloadManager.snapshots().shareInBackground()

    /**
     * 数据库返回前以 `null` 占位, 列表不必等待条目信息.
     */
    private val subjectMetadata = downloads
        .map { list -> list.mapTo(hashSetOf()) { it.metadata.subjectId.toIntOrNull() ?: 0 } }
        .distinctUntilChanged()
        .flatMapLatest { ids ->
            if (ids.isEmpty()) {
                flowOf(emptyMap())
            } else {
                combine(
                    ids.map { id ->
                        combine(
                            subjects.getSubjectCollectionTypeOffline(id).onStart { emit(null) },
                            subjects.getSubjectDisplayInfoOffline(id).onStart { emit(null) },
                        ) { type, info -> id to SubjectMetadata(type, info) }
                    },
                ) { it.toMap() }
            }
        }
    private val overallStats = downloadManager.overallStats.sampleWithInitial(1.seconds)

    val uiState = combine(downloads, subjectMetadata, histories.flow, overallStats) { downloads, metadata, histories, stats ->
        val historyByEpisode = histories.associateBy { it.episodeId }
        val groups = downloads.groupBy { it.metadata.subjectId.toIntOrNull() ?: 0 }.map { (subjectId, snapshots) ->
            val subject = metadata[subjectId]
            val entries = snapshots.map { snapshot ->
                val history = snapshot.metadata.episodeId.toIntOrNull()?.let { historyByEpisode[it] }
                snapshot.toDownloadItem(subject?.type, history)
            }
            SubjectDownloadGroup(
                subjectId = subjectId,
                subjectName = subject?.info?.displayName ?: entries.first().subjectName,
                entries = entries,
                collectionType = subject?.type,
                imageUrl = subject?.info?.imageThumb,
                totalEpisodeCount = subject?.info?.totalEpisodes?.takeIf { it > 0 },
            )
        }.sortedWith(
            // 有未完成下载的条目在前, 其余按最新一条下载的创建时间降序.
            compareByDescending<SubjectDownloadGroup> { it.hasUnfinished }
                .thenByDescending { it.entries.maxOfOrNull { entry -> entry.creationTime ?: 0 } },
        )
        DownloadManagementUiState(stats, groups, isLoading = false)
    }.stateInBackground(DownloadManagementUiState.Placeholder)

    fun pauseDownload(item: DownloadItem) = operationRunner.run(setOf(item.id), DownloadOperation.Pause)
    fun resumeDownload(item: DownloadItem) = operationRunner.run(setOf(item.id), DownloadOperation.Resume)
    fun deleteDownload(item: DownloadItem, deleteLibraryFiles: Boolean = false) {
        deleteDownloads(setOf(item.id), deleteLibraryFiles)
    }

    /**
     * @param deleteLibraryFiles 是否同时删除下载库 (用户指定目录) 里的视频文件
     */
    fun deleteDownloads(ids: Set<String>, deleteLibraryFiles: Boolean = false) {
        if (ids.isEmpty()) return
        val manager = libraryManager
        if (!deleteLibraryFiles || manager == null) {
            // 删掉的集不该再留着"校验未通过"的提示, 否则删完了还会弹这个弹窗
            manager?.forgetEpisodes(ids)
            operationRunner.run(ids, DownloadOperation.Delete)
            return
        }
        backgroundScope.launch {
            runCatching { manager.deleteEpisodeFiles(ids) }
            runCatching { manager.forgetEpisodes(ids) }
            operationRunner.run(ids, DownloadOperation.Delete)
        }
    }

    /**
     * 批量操作累计的失败数, [dismissOperationFailures] 后归零.
     */
    val operationFailures: StateFlow<Int> get() = operationRunner.failedCount

    fun dismissOperationFailures() = operationRunner.dismissFailures()

    // ---- 下载后校验 ----
    // 校验状态直接放在下载页, 用户点开"下载"就能看到哪一集不完整, 不用再去设置里的存储找.

    /** 校验不通过 (无法播放) 的剧集. */
    val libraryIssues: StateFlow<List<DownloadLibraryIssue>> =
        libraryManager?.issues ?: MutableStateFlow(emptyList())

    /** 正在整理/校验中. */
    val libraryBusy: StateFlow<Boolean> = libraryManager?.busy ?: MutableStateFlow(false)

    /** 每集"校验 -> 转移"的阶段与进度, 下载页横幅据此显示. */
    val libraryStates: StateFlow<Map<String, LibraryEpisodeState>> =
        libraryManager?.episodeStates ?: MutableStateFlow(emptyMap())

    /** 批量任务的总体进度, `null` 表示没在跑. */
    val libraryBulkProgress: StateFlow<LibraryBulkProgress?> =
        libraryManager?.bulkProgress ?: MutableStateFlow(null)

    /** 上一次批量任务的结果, 跑完后仍保留, 让用户看得到校验是否成功. */
    val libraryLastResult: StateFlow<LibraryBulkProgress?> =
        libraryManager?.lastBulkResult ?: MutableStateFlow(null)

    /**
     * @param transferOnly 为 `true` 时跳过校验直接转移 (强制转移)
     * @param deepVerify 本次任务的校验精度: `true` 整片解码, `false` 抽样, `null` 跟设置走
     */
    /** 每一批任务一个 Job, 这样 A 番剧在跑时也能给 B 番剧排队, 取消只影响自己那批. */
    private val libraryTaskJobs = mutableMapOf<Set<String>, Job>()

    /** 正在跑/排队中的批量任务, 每批一条, 按集匹配后显示在对应番剧页. */
    val libraryTasks: StateFlow<List<LibraryBulkProgress>> =
        libraryManager?.tasks ?: MutableStateFlow(emptyList())

    fun runLibraryTasks(
        ids: Set<String>,
        transferOnly: Boolean = false,
        forceVerify: Boolean = false,
        mode: VerifyMode? = null,
        sampleCount: Int? = null,
    ) {
        val manager = libraryManager ?: return
        if (ids.isEmpty()) return
        // 这一批已经在跑: 再点一次不该重启, 否则正在跑的进度会被换成"排队中", 取消按钮还会指向新任务
        val existing = libraryTaskJobs[ids]
        if (existing != null && existing.isActive) return
        libraryTaskJobs[ids] = backgroundScope.launch {
            try {
                runCatching { manager.runTasks(ids, transferOnly, forceVerify, mode, sampleCount) }
            } finally {
                libraryTaskJobs.remove(ids)
            }
        }
    }

    /** 取消这一批校验/转移 (整片解码很慢, 用户可能中途不要了). */
    fun cancelLibraryTasks(ids: Set<String>? = null) {
        val manager = libraryManager
        if (ids == null) {
            libraryTaskJobs.values.forEach { it.cancel() }
            libraryTaskJobs.clear()
            if (manager != null) backgroundScope.launch { manager.cancelTasks(allLibraryTaskIds()) }
            return
        }
        // 只取消"完全相同的键"是不行的: 任务可能是从详情页或自动巡检起的, 或者只选了其中几集.
        // 这里既取消本地 job, 也交给管理器按集匹配, 保证取消按钮一定有效.
        libraryTaskJobs.filterKeys { key -> key.any { it in ids } }.values.forEach { it.cancel() }
        libraryTaskJobs.keys.removeAll { key -> key.any { it in ids } }
        if (manager != null) backgroundScope.launch { manager.cancelTasks(ids) }
    }

    private fun allLibraryTaskIds(): Set<String> =
        libraryTasks.value.flatMapTo(HashSet()) { it.cacheIds }

    /** 某一集在下载库里的路径, 用于复制路径/打开所在文件夹. */
    suspend fun libraryPathOf(id: String): String? = libraryManager?.libraryPathOf(id)

    fun forceTransferEpisode(id: String) = runLibraryTasks(setOf(id), transferOnly = true)

    suspend fun retryLibraryIssues(issues: List<DownloadLibraryIssue>): Int =
        libraryManager?.retryIssues(issues) ?: 0

    suspend fun deleteLibraryIssues(issues: List<DownloadLibraryIssue>): Int =
        libraryManager?.deleteIssues(issues) ?: 0

    fun ignoreLibraryIssue(issue: DownloadLibraryIssue) {
        libraryManager?.removeIssue(issue.cacheId)
    }

    private data class SubjectMetadata(val type: UnifiedCollectionType?, val info: OfflineSubjectDisplayInfo?)
}
