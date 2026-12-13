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
import androidx.compose.foundation.clickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import me.him188.ani.app.domain.media.library.VerifyMode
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
    /** 正在跑/排队中的批量任务, 每批一条. */
    libraryTasks: List<LibraryBulkProgress> = emptyList(),
    /** 批量校验/转移: (ids, transferOnly, forceVerify, mode, sampleCount). */
    onRunLibraryTasks: ((Set<String>, Boolean, Boolean, VerifyMode?, Int?) -> Unit)? = null,
    /** 上一次批量校验/转移的结果, 跑完后仍显示, 让用户知道有没有成功. */
    libraryLastResult: LibraryBulkProgress? = null,
    /** 取消这一批批量校验/转移. */
    onCancelLibraryTasks: ((Set<String>) -> Unit)? = null,
) {
    if (issues.isNotEmpty()) {
        Column(modifier) {
            LibraryIssuesStrip(issues.size, onClickIssues)
            Box(Modifier.weight(1f)) {
                PaneBody(
                    presenter, loadingTitle, selectionState, onPlay, onViewDetail,
                    modifier = Modifier.fillMaxSize(), contentPadding = contentPadding, singlePane = singlePane,
                    libraryStates = libraryStates, libraryBulkProgress = libraryBulkProgress,
                    libraryTasks = libraryTasks,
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
        libraryTasks = libraryTasks,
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
    libraryTasks: List<LibraryBulkProgress>,
    onRunLibraryTasks: ((Set<String>, Boolean, Boolean, VerifyMode?, Int?) -> Unit)?,
    libraryLastResult: LibraryBulkProgress?,
    onCancelLibraryTasks: ((Set<String>) -> Unit)?,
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
            libraryTasks = libraryTasks,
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
                libraryTasks = libraryTasks,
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
    libraryTasks: List<LibraryBulkProgress>,
    onRunLibraryTasks: ((Set<String>, Boolean, Boolean, VerifyMode?, Int?) -> Unit)?,
    libraryLastResult: LibraryBulkProgress?,
    onCancelLibraryTasks: ((Set<String>) -> Unit)?,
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
                tasks = libraryTasks,
                onRunLibraryTasks = onRunLibraryTasks,
                lastResult = libraryLastResult,
                onCancel = onCancelLibraryTasks?.let { cancel -> { cancel(state.downloads.mapTo(HashSet()) { it.id }) } },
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
    tasks: List<LibraryBulkProgress>,
    onRunLibraryTasks: ((Set<String>, Boolean, Boolean, VerifyMode?, Int?) -> Unit)?,
    lastResult: LibraryBulkProgress?,
    onCancel: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val finished = downloads.filter { it.isFinished }
    // 进度只属于这次任务涉及的集, 不要把 A 番剧的进度显示到 B 番剧顶部
    val ownIds = downloads.map { it.id }
    val queued = tasks.firstOrNull { it.matches(ownIds) && it.label == "排队中" }
    val running = tasks.firstOrNull { it.matches(ownIds) && it.label != "排队中" }
        ?: bulkProgress?.takeIf { it.matches(ownIds) && it.label != "排队中" }
    val result = lastResult?.takeIf { it.matches(ownIds) }
    if (finished.isEmpty() && running == null && queued == null && result == null) return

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
        // 前面还有任务在跑: 明确告诉用户是在排队, 而不是进度条卡住不动; 排队也要能取消
        if (queued != null && running == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "排队中: ${queued.total} 集, 等前面那批跑完会自动开始",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (onCancel != null) {
                    TextButton(onClick = onCancel) { Text("取消", style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
        // 跑完之后进度条会消失, 这里留一条结果, 否则用户不知道到底校验了没有、成功了没有
        if (running == null && queued == null) {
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

    dialog?.let { dialogMode ->
        val candidates = if (dialogMode == LibraryTaskDialogMode.Verify) pendingVerify else pendingTransfer
        LibraryTaskSelectionDialog(
            mode = dialogMode,
            candidates = candidates,
            libraryStates = libraryStates,
            onDismiss = { dialog = null },
            onConfirm = { ids, mode, samples ->
                onRunLibraryTasks?.invoke(
                    ids,
                    dialogMode == LibraryTaskDialogMode.Transfer,
                    dialogMode == LibraryTaskDialogMode.Verify,
                    mode,
                    samples,
                )
                dialog = null
            },
        )
    }
}

private enum class LibraryTaskDialogMode { Verify, Transfer }

/** 一行单选的校验精度选项. */
@Composable
private fun VerifyModeOption(
    selected: Boolean,
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LibraryTaskSelectionDialog(
    mode: LibraryTaskDialogMode,
    candidates: List<DownloadItem>,
    libraryStates: Map<String, LibraryEpisodeState>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>, VerifyMode?, Int) -> Unit,
) {
    val selected = remember(mode, candidates) { mutableStateListOf<String>().apply { addAll(candidates.map { it.id }) } }
    // 校验精度: 抽样解码 / 不解码的全片扫描 / 分段整片解码
    var verifyMode by remember(mode) { mutableStateOf(VerifyMode.KEYFRAME) }
    var samples by remember(mode) { mutableStateOf(5) }
    var samplesExpanded by remember(mode) { mutableStateOf(false) }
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
                    )
                    VerifyModeOption(
                        selected = verifyMode == VerifyMode.SAMPLED,
                        title = "抽样解码 (最快)",
                        description = "沿整条时间轴均匀取几段解码, 几秒出结果, 但只覆盖抽中的那几秒",
                        onClick = { verifyMode = VerifyMode.SAMPLED },
                    )
                    VerifyModeOption(
                        selected = verifyMode == VerifyMode.KEYFRAME,
                        title = "关键帧扫描 (推荐)",
                        description = "全片只解关键帧, 覆盖整个文件, 速度约是全解码的 3 倍",
                        onClick = { verifyMode = VerifyMode.KEYFRAME },
                    )
                    VerifyModeOption(
                        selected = verifyMode == VerifyMode.FAST_SCAN,
                        title = "结构扫描 (不解码)",
                        description = "只把文件按包读一遍, 能发现截断/丢包/坏索引, 发现不了画面数据损坏",
                        onClick = { verifyMode = VerifyMode.FAST_SCAN },
                    )
                    VerifyModeOption(
                        selected = verifyMode == VerifyMode.FULL_DECODE,
                        title = "整片解码 (最彻底)",
                        description = "逐帧解一遍, 唯一能百分百确认每一帧都能解的方法, 一集要好几分钟",
                        onClick = { verifyMode = VerifyMode.FULL_DECODE },
                    )
                    if (verifyMode == VerifyMode.SAMPLED) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("抽样点数", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.weight(1f))
                            Box {
                                TextButton(onClick = { samplesExpanded = true }) {
                                    Text("$samples 段 ▾")
                                }
                                DropdownMenu(
                                    expanded = samplesExpanded,
                                    onDismissRequest = { samplesExpanded = false },
                                ) {
                                    listOf(3, 5, 8, 10, 15, 20).forEach { count ->
                                        DropdownMenuItem(
                                            text = { Text("$count 段") },
                                            onClick = {
                                                samples = count
                                                samplesExpanded = false
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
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
                    onConfirm(
                        selected.toSet(),
                        if (mode == LibraryTaskDialogMode.Verify) verifyMode else null,
                        samples,
                    )
                },
                enabled = selected.isNotEmpty(),
            ) {
                Text(if (mode == LibraryTaskDialogMode.Verify) "开始校验" else "开始转移")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
