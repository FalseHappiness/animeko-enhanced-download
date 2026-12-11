/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.download.subject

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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.RectangleShape
import kotlinx.coroutines.flow.flowOf
import me.him188.ani.app.domain.media.library.DownloadLibraryIssue
import me.him188.ani.app.ui.download.components.DownloadItem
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
) {
    if (issues.isNotEmpty()) {
        Column(modifier) {
            LibraryIssuesStrip(issues.size, onClickIssues)
            Box(Modifier.weight(1f)) {
                PaneBody(
                    presenter, loadingTitle, selectionState, onPlay, onViewDetail,
                    modifier = Modifier.fillMaxSize(), contentPadding = contentPadding, singlePane = singlePane,
                )
            }
        }
        return
    }
    PaneBody(
        presenter, loadingTitle, selectionState, onPlay, onViewDetail,
        modifier = modifier, contentPadding = contentPadding, singlePane = singlePane,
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
        header = {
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
