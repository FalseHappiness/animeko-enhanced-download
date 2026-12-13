/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.download.details

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import me.him188.ani.app.domain.media.cache.MediaCache
import me.him188.ani.app.domain.media.library.DownloadLibraryManager
import me.him188.ani.app.domain.media.library.LibraryEpisodeState
import me.him188.ani.app.domain.media.library.LibraryStage
import me.him188.ani.app.domain.media.download.MediaDownloadManager
import me.him188.ani.app.domain.media.fetch.MediaSourceManager
import me.him188.ani.app.ui.foundation.AbstractViewModel
import me.him188.ani.app.ui.foundation.animation.AniAnimatedVisibility
import me.him188.ani.app.ui.foundation.animation.LocalAniMotionScheme
import me.him188.ani.app.ui.foundation.interaction.WindowDragArea
import me.him188.ani.app.ui.download.rememberOpenPathOpener
import me.him188.ani.app.ui.foundation.setClipEntryText
import me.him188.ani.app.ui.foundation.theme.AniThemeDefaults
import me.him188.ani.app.ui.foundation.widgets.LocalToaster
import me.him188.ani.app.ui.lang.Lang
import me.him188.ani.app.ui.lang.cache_details_title
import me.him188.ani.datasources.api.source.MediaSourceInfo
import me.him188.ani.utils.coroutines.sampleWithInitial
import me.him188.ani.utils.logging.logger
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.mp.KoinPlatform
import org.koin.core.component.inject

@Stable
class MediaCacheDetailsPageViewModel(
    private val cacheId: String,
) : AbstractViewModel(), KoinComponent {
    private val downloadManager: MediaDownloadManager by inject()
    private val mediaSourceManager: MediaSourceManager by inject()
    private val libraryManager: DownloadLibraryManager? =
        runCatching { KoinPlatform.getKoin().getOrNull<DownloadLibraryManager>() }.getOrNull()

    private val mediaCacheFlow = downloadManager.downloads
        .map { list -> list.firstOrNull { it.id == cacheId }?.cache }
        .shareInBackground()

    private val sourceInfoFlow
        get() = mediaCacheFlow
            .map { it?.origin }
            .flatMapLatest { media ->
                media?.mediaSourceId?.let { mediaSourceManager.infoFlowByMediaSourceId(it) } ?: flowOf(null)
            }

    /**
     * 下载器区块每秒刷新一次, 与静态的资源详情分开计算.
     */
    private val downloaderFlow = mediaCacheFlow.flatMapLatest { cache ->
        if (cache == null) return@flatMapLatest flowOf(null)
        combine(cache.state, cache.sessionStats, cache.downloaderStatus) { state, stats, status ->
            DownloaderDetails(state, stats, status)
        }.sampleWithInitial(1.seconds)
    }

    private val libraryStateFlow = libraryManager?.episodeStates?.map { it[cacheId] } ?: flowOf(null)

    /**
     * 下载库里的实际文件路径. 校验/转移阶段变化时重算, 因为转移完成后才有目标文件.
     */
    private val libraryPathFlow = libraryStateFlow
        .map { it?.stage }
        .distinctUntilChanged()
        .map { libraryManager?.libraryPathOf(cacheId) }

    private var taskJob: Job? = null

    /** 重新校验这一集 (已校验过的也会重跑). */
    fun verifyNow() {
        val manager = libraryManager ?: return
        taskJob?.cancel()
        taskJob = backgroundScope.launch {
            manager.runTasks(listOf(cacheId), transferOnly = false, forceVerify = true)
        }
    }

    /** 不校验, 直接把缓存文件转移到下载库. */
    fun forceTransfer() {
        val manager = libraryManager ?: return
        taskJob?.cancel()
        taskJob = backgroundScope.launch {
            manager.runTasks(listOf(cacheId), transferOnly = true)
        }
    }

    /** 整片解码可能跑很久, 允许中途取消. */
    fun cancelTask() {
        taskJob?.cancel()
        taskJob = null
    }

    val screenStateFlow =
        combine(sourceInfoFlow, mediaCacheFlow) { sourceInfo, mediaCache ->
            createMediaCacheDetailsScreenState(mediaCache, sourceInfo)
        }.combine(downloaderFlow) { state, downloader -> state.copy(downloader = downloader) }
            .combine(libraryStateFlow) { state, library -> state.copy(library = library) }
            .combine(libraryPathFlow) { state, path -> state.copy(libraryPath = path) }
            .stateInBackground(MediaCacheDetailsScreenState(null))
}

internal suspend fun createMediaCacheDetailsScreenState(
    mediaCache: MediaCache?,
    sourceInfo: MediaSourceInfo?,
): MediaCacheDetailsScreenState {
    val originalMedia = mediaCache?.origin ?: return MediaCacheDetailsScreenState(details = null)
    val cachedMedia = runCatching { mediaCache.getCachedMedia() }.getOrNull()
    return MediaCacheDetailsScreenState(MediaDetails.from(originalMedia, sourceInfo, cachedMedia))
}

data class MediaCacheDetailsScreenState(
    val details: MediaDetails?, // null for placeholder
    val downloader: DownloaderDetails? = null,
    /** 这一集在下载库里的"校验 -> 转移"阶段. */
    val library: LibraryEpisodeState? = null,
    /** 下载库里的实际文件路径, 可能为空 (还没转移). */
    val libraryPath: String? = null,
)

@Composable
fun MediaCacheDetailsScreen(
    vm: MediaCacheDetailsPageViewModel,
    navigationIcon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
) {
    val screenState by vm.screenStateFlow.collectAsStateWithLifecycle()
    MediaCacheDetailsScreen(
        state = screenState,
        navigationIcon = navigationIcon,
        onVerify = vm::verifyNow,
        onForceTransfer = vm::forceTransfer,
        onCancelTask = vm::cancelTask,
        modifier = modifier,
        windowInsets = windowInsets,
    )
}

private val logger = logger<MediaCacheDetailsPageViewModel>()

@Composable
fun MediaCacheDetailsScreen(
    state: MediaCacheDetailsScreenState,
    navigationIcon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    windowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    onVerify: (() -> Unit)? = null,
    onForceTransfer: (() -> Unit)? = null,
    onCancelTask: (() -> Unit)? = null,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            WindowDragArea {
                TopAppBar(
                    title = { Text(stringResource(Lang.cache_details_title)) },
                    navigationIcon = navigationIcon,
                    colors = AniThemeDefaults.topAppBarColors(),
                    windowInsets = windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
                )
            }
        },
        contentWindowInsets = windowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
    ) { paddingValues ->
        Column(
            Modifier
                .fillMaxSize()
                .wrapContentWidth(align = Alignment.CenterHorizontally)
                .padding(paddingValues)
                .widthIn(max = 1200.dp),
        ) {
            AniAnimatedVisibility(
                visible = state.details != null,
                enter = LocalAniMotionScheme.current.animatedVisibility.screenEnter,
                exit = LocalAniMotionScheme.current.animatedVisibility.screenExit,
            ) {
                Surface(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .padding(vertical = 16.dp),
                    color = ListItemDefaults.containerColor, // fill gap between items
                ) {
                    // Surface 内部是 Box, 多个子项会互相盖住, 必须自己排成 Column
                    Column(Modifier.fillMaxSize()) {
                        LibraryTaskSection(
                            state = state.library,
                            path = state.libraryPath,
                            onVerify = onVerify,
                            onForceTransfer = onForceTransfer,
                            onCancelTask = onCancelTask,
                        )
                        state.details?.let {
                            MediaDetailsLazyGrid(
                                it,
                                Modifier.fillMaxWidth(),
                                downloader = state.downloader,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * "更多信息"页里的下载库区块: 阶段、本地文件路径 (可复制/用其它应用打开), 以及重新校验、强制转移.
 *
 * 这些操作原本直接挂在每集横幅上, 会挤在剧集标题里, 现在统一收进详情页.
 */
@Composable
private fun LibraryTaskSection(
    state: LibraryEpisodeState?,
    path: String?,
    onVerify: (() -> Unit)?,
    onForceTransfer: (() -> Unit)?,
    onCancelTask: (() -> Unit)?,
) {
    val toaster = LocalToaster.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val openPath = rememberOpenPathOpener()
    var showPathMenu by remember { mutableStateOf(false) }

    val stage = state?.stage ?: LibraryStage.NONE
    val busy = state?.isBusy == true
    val progress = state?.progress ?: 0f
    val label = when (stage) {
        LibraryStage.VERIFYING -> state?.message?.let { "校验中 ${(progress * 100).toInt()}% · $it" }
            ?: "校验中 ${(progress * 100).toInt()}%"
        LibraryStage.VERIFIED -> "已校验 ✓"
        LibraryStage.VERIFY_FAILED -> "校验未通过"
        LibraryStage.TRANSFERRING -> "转移中 ${(progress * 100).toInt()}%"
        LibraryStage.TRANSFERRED -> "已转移 ✓"
        LibraryStage.TRANSFER_FAILED -> "转移失败"
        LibraryStage.SKIPPED -> "未校验"
        LibraryStage.NONE -> "未校验"
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "下载库",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = when {
                    stage == LibraryStage.VERIFY_FAILED || stage == LibraryStage.TRANSFER_FAILED ->
                        MaterialTheme.colorScheme.error

                    stage == LibraryStage.VERIFIED || stage == LibraryStage.TRANSFERRED ->
                        MaterialTheme.colorScheme.primary

                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }

        state?.message?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = if (stage == LibraryStage.VERIFY_FAILED || stage == LibraryStage.TRANSFER_FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }

        if (!path.isNullOrBlank()) {
            Box {
                Text(
                    path,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showPathMenu = true }
                        .padding(vertical = 4.dp),
                )
                DropdownMenu(expanded = showPathMenu, onDismissRequest = { showPathMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("复制路径") },
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntryText(path)
                                toaster.toast("已复制路径")
                            }
                            showPathMenu = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("用其它应用打开所在文件夹") },
                        onClick = {
                            if (!openPath(path)) toaster.toast("没有找到可以打开该路径的应用")
                            showPathMenu = false
                        },
                    )
                }
            }
        } else if (stage == LibraryStage.NONE) {
            Text(
                "还没有转移, 校验通过后会搬到下载目录.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            onVerify?.let {
                TextButton(onClick = it, enabled = !busy) { Text("重新校验") }
            }
            onForceTransfer?.let {
                TextButton(onClick = it, enabled = !busy) { Text("强制转移") }
            }
            if (busy) {
                onCancelTask?.let {
                    TextButton(onClick = it) { Text("取消") }
                }
            }
        }
    }
}
