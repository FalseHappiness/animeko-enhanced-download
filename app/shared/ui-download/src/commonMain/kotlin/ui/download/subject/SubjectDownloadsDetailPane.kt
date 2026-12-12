/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.download.subject

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.RectangleShape
import kotlinx.coroutines.flow.flowOf
import me.him188.ani.app.domain.media.library.DownloadLibraryIssue
import me.him188.ani.app.domain.media.library.LibraryBulkProgress
import me.him188.ani.app.domain.media.library.LibraryEpisodeState
import me.him188.ani.app.domain.media.library.LibraryStage
import me.him188.ani.app.ui.download.components.DownloadItem
import me.him188.ani.app.ui.download.rememberOpenPathOpener
import me.him188.ani.app.ui.download.components.DownloadSelectionState
import me.him188.ani.app.ui.mediafetch.MediaSourceInfoProvider

/**
 * [presenter] 为 `null` 时显示以 [loadingTitle] 为标题的加载态, 与实例就绪后的首个状态一致; 全局页切换条目时用它填补实例创建前的那一帧.
 */
@Composable
fun SubjectDownloadsDetailPane(
    presenter: SubjectDownloadsPresenter?,
    loadingTitle: String?,
    selectionState: DownloadSelectionState,
    onPlay: (DownloadItem) -> Unit,
    onViewDetail: ((DownloadItem) -> Unit)?,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    singlePane: Boolean = false,
    /** 本条目下校验不通过 (下载后无法播放) 的集, 显示在这一页顶部. */
    issues: List<DownloadLibraryIssue> = emptyList(),
    onClickIssues: (() -> Unit)? = null,
    /** 每集"校验 -> 转移"的阶段. */
    libraryStates: Map<String, LibraryEpisodeState> = emptyMap(),
    /** 批量任务的总体进度. */
    libraryBulkProgress: LibraryBulkProgress? = null,
    /** 批量校验/转移 (transferOnly 为 true 时跳过校验直接转移). */
    /** (ids, transferOnly, forceVerify, deepVerify) */
    onRunLibraryTasks: ((Set<String>, Boolean, Boolean, Boolean?) -> Unit)? = null,
    /** 上一次批量校验/转移的结果, 跑完后仍显示, 让用户知道有没有成功. */
    libraryLastResult: LibraryBulkProgress? = null,
    /** 取消正在跑的批量校验/转移. */
    onCancelLibraryTasks: (() -> Unit)? = null,
) {
    if (issues.isNotEmpty()) {
        Column(modifier) {
            LibraryIssuesStrip(issues.size, onClickIssues)
            Box(Modifier.weight(1f)) {
                PaneBody(
                    presenter, loadingTitle, selectionState, onPlay, onViewDetail,
                    modifier = Modifier.fillMaxSize(), contentPadding = contentPadding, singlePane = singlePane,
                    libraryStates = libraryStates, libraryBulkProgress = libraryBulkProgress,
                    onRunLibraryTasks = onRunLibraryTasks,
                    libraryLastResult = libraryLastResult,
                    onCancelLibraryTasks = onCancelLibraryTasks,
                )
            }
        }
        return
    }
    PaneBody(
        presenter, loadingTitle, selectionState, onPlay, onViewDetail,
        modifier = modifier, contentPadding = contentPadding, singlePane = singlePane,
        libraryStates = libraryStates, libraryBulkProgress = libraryBulkProgress,
        onRunLibraryTasks = onRunLibraryTasks,
        libraryLastResult = libraryLastResult,
        onCancelLibraryTasks = onCancelLibraryTasks,
    )
}

@Composable
private fun PaneBody(
    presenter: SubjectDownloadsPresenter?,
    loadingTitle: String?,
    selectionState: DownloadSelectionState,
    onPlay: (DownloadItem) -> Unit,
    onViewDetail: ((DownloadItem) -> Unit)?,
    modifier: Modifier,
    contentPadding: PaddingValues,
    singlePane: Boolean,
    libraryStates: Map<String, LibraryEpisodeState>,
    libraryBulkProgress: LibraryBulkProgress?,
    onRunLibraryTasks: ((Set<String>, Boolean, Boolean, Boolean?) -> Unit)?,
    libraryLastResult: LibraryBulkProgress?,
    onCancelLibraryTasks: (() -> Unit)?,
) {
    if (presenter == null) {
        SubjectDownloadsDetailPaneContent(
            state = SubjectDownloadsUiState(title = loadingTitle),
            actions = SubjectDownloadActions.None,
            sourceInfoProvider = remember { MediaSourceInfoProvider(getSourceInfoFlow = { flowOf(null) }) },
            selectionState = selectionState,
            onPlay = onPlay,
            onViewDetail = onViewDetail,
            modifier = modifier,
            contentPadding = contentPadding,
            singlePane = singlePane,
            libraryStates = libraryStates,
            libraryBulkProgress = libraryBulkProgress,
            onRunLibraryTasks = onRunLibraryTasks,
            libraryLastResult = libraryLastResult,
            onCancelLibraryTasks = onCancelLibraryTasks,
        )
    } else {
        SubjectDownloadsHost(presenter) { state, actions, sourceInfo ->
            SubjectDownloadsDetailPaneContent(
                state = state,
                actions = actions,
                sourceInfoProvider = sourceInfo,
                selectionState = selectionState,
                onPlay = onPlay,
                onViewDetail = onViewDetail,
                modifier = modifier,
                contentPadding = contentPadding,
                singlePane = singlePane,
                libraryStates = libraryStates,
                libraryBulkProgress = libraryBulkProgress,
                onRunLibraryTasks = onRunLibraryTasks,
                libraryLastResult = libraryLastResult,
                onCancelLibraryTasks = onCancelLibraryTasks,
            )
        }
    }
}

@Composable
private fun SubjectDownloadsDetailPaneContent(
    state: SubjectDownloadsUiState,
    actions: SubjectDownloadActions,
    sourceInfoProvider: MediaSourceInfoProvider,
    selectionState: DownloadSelectionState,
    onPlay: (DownloadItem) -> Unit,
    onViewDetail: ((DownloadItem) -> Unit)?,
    modifier: Modifier,
    contentPadding: PaddingValues,
    singlePane: Boolean,
    libraryStates: Map<String, LibraryEpisodeState>,
    libraryBulkProgress: LibraryBulkProgress?,
    onRunLibraryTasks: ((Set<String>, Boolean, Boolean, Boolean?) -> Unit)?,
    libraryLastResult: LibraryBulkProgress?,
    onCancelLibraryTasks: (() -> Unit)?,
) {
    SubjectDownloadsContent(
        state = state,
        selection = selectionState,
        actions = actions,
        sourceInfoProvider = sourceInfoProvider,
        onPlay = onPlay,
        onViewDetail = onViewDetail,
        modifier = modifier,
        rowShape = if (singlePane) RectangleShape else MaterialTheme.shapes.medium,
        contentPadding = contentPadding,
        libraryStates = libraryStates,
        header = {
            Column(Modifier.fillMaxWidth()) {
            SubjectDownloadsLibraryTaskBar(
                downloads = state.downloads,
                libraryStates = libraryStates,
                bulkProgress = libraryBulkProgress,
                onRunLibraryTasks = onRunLibraryTasks,
                lastResult = libraryLastResult,
                onCancel = onCancelLibraryTasks,
                modifier = Modifier.fillMaxWidth(),
            )
            if (singlePane) {
                SubjectDownloadsSummaryRow(
                    downloads = state.downloads,
                    totalEpisodeCount = state.totalEpisodes,
                    inSelection = selectionState.inSelection,
                    selectedEntries = state.downloads.filter { it.id in selectionState.selectedIds },
                    onPauseAll = actions.pauseAll,
                    onResumeAll = actions.resumeAll,
                )
            } else {
                SubjectDownloadsHeader(
                    title = state.title,
                    downloads = state.downloads,
                    totalEpisodeCount = state.totalEpisodes,
                    onPauseAll = actions.pauseAll,
                    onResumeAll = actions.resumeAll,
                )
            }
            }
        },
    )
}

/**
 * 这一条目下"下载后校验不通过"的提示条, 点击可在下载页批量重试或删除.
 */
@Composable
private fun LibraryIssuesStrip(count: Int, onClick: (() -> Unit)?) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        onClick = { onClick?.invoke() },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("有 $count 集下载后校验未通过", style = MaterialTheme.typography.titleSmall)
                Text(
                    "播放到损坏处会卡住或花屏, 点这里可以按原来源重试或删除后换源",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (onClick != null) {
                Text("处理", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/**
 * 条目下载页顶部的"校验 / 转移"任务条:
 *
 * - 校验按钮: 只要这一页还有"下完了但没校验" (或校验没过需要重来) 的集就出现
 * - 转移按钮: 只有在这一页所有集都完成了下载与校验、并且还有集没转移时才出现
 *   (关掉了自动转移也算"完成", 这里手动推一把)
 */
@Composable
private fun SubjectDownloadsLibraryTaskBar(
    downloads: List<DownloadItem>,
    libraryStates: Map<String, LibraryEpisodeState>,
    bulkProgress: LibraryBulkProgress?,
    onRunLibraryTasks: ((Set<String>, Boolean, Boolean, Boolean?) -> Unit)?,
    lastResult: LibraryBulkProgress?,
    onCancel: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val finished = downloads.filter { it.isFinished }
    // 进度只属于这次任务涉及的集, 不要把 A 番剧的进度显示到 B 番剧顶部
    val ownIds = downloads.map { it.id }
    val running = bulkProgress?.takeIf { it.matches(ownIds) }
    val result = lastResult?.takeIf { it.matches(ownIds) }
    if (finished.isEmpty() && running == null && result == null) return

    val stages = finished.associate { it.id to (libraryStates[it.id]?.stage ?: LibraryStage.NONE) }
    // 校验按钮: 只要这一页有下载完成的集就出现, 已校验过的也可以再校验一遍
    val pendingVerify = finished
    val pendingTransfer = finished.filter { stages[it.id] == LibraryStage.VERIFIED }
    val allVerified = finished.isNotEmpty() && finished.all {
        val stage = stages[it.id]
        stage == LibraryStage.VERIFIED || stage == LibraryStage.TRANSFERRED || stage == LibraryStage.SKIPPED
    }

    var dialog by remember { mutableStateOf<LibraryTaskDialogMode?>(null) }

    Column(modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        running?.let { progress ->
            LinearProgressIndicator(progress = { progress.percent }, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${progress.label} ${progress.done}/${progress.total}" +
                            if (progress.failed > 0) " · 失败 ${progress.failed}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(top = 4.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (onCancel != null) {
                    TextButton(onClick = onCancel) { Text("取消", style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
        // 跑完之后进度条会消失, 这里留一条结果, 否则用户不知道到底校验了没有、成功了没有
        if (running == null) {
            result?.let { result ->
                Text(
                    "${result.label}: ${result.done}/${result.total} 集" +
                            if (result.failed > 0) ", ${result.failed} 集有问题" else ", 全部通过",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (result.failed > 0) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
            }
        }
        // 按钮与统计分成两行, 避免和"9/14 已完成 · 1.9 GB"挤在一起互相压住
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (pendingVerify.isNotEmpty() && onRunLibraryTasks != null) {
                TextButton(onClick = { dialog = LibraryTaskDialogMode.Verify }) {
                    Text("校验 ${pendingVerify.size} 集")
                }
            }
            if (allVerified && pendingTransfer.isNotEmpty() && onRunLibraryTasks != null) {
                TextButton(onClick = { dialog = LibraryTaskDialogMode.Transfer }) {
                    Text("转移 ${pendingTransfer.size} 集")
                }
            }
        }
        val verifiedCount = finished.count { stages[it.id] == LibraryStage.VERIFIED || stages[it.id] == LibraryStage.TRANSFERRED }
        val transferredCount = finished.count { stages[it.id] == LibraryStage.TRANSFERRED }
        Text(
            "已校验 $verifiedCount · 已转移 $transferredCount · 共 ${finished.size}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }

    dialog?.let { mode ->
        val candidates = if (mode == LibraryTaskDialogMode.Verify) pendingVerify else pendingTransfer
        LibraryTaskSelectionDialog(
            mode = mode,
            candidates = candidates,
            libraryStates = libraryStates,
            onDismiss = { dialog = null },
            onConfirm = { ids, deepVerify ->
                onRunLibraryTasks?.invoke(
                    ids,
                    mode == LibraryTaskDialogMode.Transfer,
                    mode == LibraryTaskDialogMode.Verify,
                    deepVerify,
                )
                dialog = null
            },
        )
    }
}

private enum class LibraryTaskDialogMode { Verify, Transfer }

@Composable
private fun LibraryTaskSelectionDialog(
    mode: LibraryTaskDialogMode,
    candidates: List<DownloadItem>,
    libraryStates: Map<String, LibraryEpisodeState>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>, Boolean?) -> Unit,
) {
    val selected = remember(mode, candidates) { mutableStateListOf<String>().apply { addAll(candidates.map { it.id }) } }
    // 校验精度: 抽样 (快, 默认) 或整片解码 (慢, 但能把片尾的问题也查出来)
    var deepVerify by remember(mode) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (mode == LibraryTaskDialogMode.Verify) "选择要校验的集" else "选择要转移的集")
        },
        text = {
            Column {
                if (mode == LibraryTaskDialogMode.Verify) {
                    Text(
                        "校验精度",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = !deepVerify, onClick = { deepVerify = false })
                        Text("抽样校验 (快)", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.width(8.dp))
                        RadioButton(selected = deepVerify, onClick = { deepVerify = true })
                        Text("整片解码 (慢)", style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        "抽样会在整条时间轴上均匀取几个点; 整片解码会把整集都解一遍, 更彻底但慢很多.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = selected.size == candidates.size,
                        onCheckedChange = { checked ->
                            selected.clear()
                            if (checked) selected.addAll(candidates.map { it.id })
                        },
                    )
                    Text("全选 (${candidates.size} 集)", style = MaterialTheme.typography.bodyMedium)
                }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(candidates, key = { it.id }) { item ->
                        val stage = libraryStates[item.id]?.stage
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = item.id in selected,
                                onCheckedChange = { checked ->
                                    if (checked) selected.add(item.id) else selected.remove(item.id)
                                },
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${item.sort} ${item.displayName}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (stage != null) {
                                    Text(
                                        when (stage) {
                                            LibraryStage.NONE -> "未校验"
                                            LibraryStage.VERIFIED -> "已校验, 待转移"
                                            LibraryStage.TRANSFERRED -> "已转移"
                                            LibraryStage.VERIFY_FAILED -> "校验未通过"
                                            LibraryStage.SKIPPED -> "未校验 (已关闭校验)"
                                            else -> stage.name
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(selected.toSet(), if (mode == LibraryTaskDialogMode.Verify) deepVerify else null)
                },
                enabled = selected.isNotEmpty(),
            ) {
                Text(if (mode == LibraryTaskDialogMode.Verify) "开始校验" else "开始转移")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
