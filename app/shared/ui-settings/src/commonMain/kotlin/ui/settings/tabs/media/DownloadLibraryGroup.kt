/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.settings.tabs.media

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowOutward
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import me.him188.ani.app.data.models.preference.DownloadLibraryLayoutMode
import me.him188.ani.app.data.models.preference.DownloadLibraryNamingMode
import me.him188.ani.app.data.models.preference.MediaCacheSettings
import me.him188.ani.app.domain.media.library.DownloadLibraryIssue
import me.him188.ani.app.domain.media.library.LibraryBulkProgress
import me.him188.ani.app.domain.media.library.VerifyMode
import me.him188.ani.app.domain.media.library.DownloadLibraryReport
import me.him188.ani.app.ui.foundation.rememberAsyncHandler
import me.him188.ani.app.ui.foundation.widgets.LocalToaster
import me.him188.ani.app.ui.lang.Lang
import me.him188.ani.app.ui.lang.settings_download_library_description
import me.him188.ani.app.ui.lang.settings_download_library_enable
import me.him188.ani.app.ui.lang.settings_download_library_hardlink
import me.him188.ani.app.ui.lang.settings_download_library_hardlink_description
import me.him188.ani.app.ui.lang.settings_download_library_layout
import me.him188.ani.app.ui.lang.settings_download_library_layout_description
import me.him188.ani.app.ui.lang.settings_download_library_metadata
import me.him188.ani.app.ui.lang.settings_download_library_metadata_description
import me.him188.ani.app.ui.lang.settings_download_library_naming
import me.him188.ani.app.ui.lang.settings_download_library_organize
import me.him188.ani.app.ui.lang.settings_download_library_organize_result
import me.him188.ani.app.ui.lang.settings_download_library_title
import me.him188.ani.app.ui.settings.framework.SettingsState
import me.him188.ani.app.ui.settings.framework.components.DropdownItem
import me.him188.ani.app.ui.settings.framework.components.RowButtonItem
import me.him188.ani.app.ui.settings.framework.components.SettingsScope
import me.him188.ani.app.ui.settings.framework.components.SwitchItem
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Stable
class DownloadLibraryGroupState(
    val mediaCacheSettingsState: SettingsState<MediaCacheSettings>,
    /** 平台默认下载库目录, 未设置时显示与使用. */
    val defaultLibraryDir: String,
    /** 手动整理全部已完成的下载, 返回统计结果; 平台不支持时返回 `null`. */
    val onOrganizeAll: suspend () -> DownloadLibraryReport?,
    /** 下载后校验不通过、无法播放的剧集. */
    val issues: StateFlow<List<DownloadLibraryIssue>>,
    /** 批量整理 (例如"立即整理全部") 的进度, `null` 表示没在跑. */
    val bulkProgress: StateFlow<LibraryBulkProgress?>,
    /** 批量按原来源重新下载, 返回成功数量. */
    val onRetryIssues: suspend (List<DownloadLibraryIssue>) -> Int,
    /** 批量删除缓存与损坏文件, 返回成功数量. */
    val onDeleteIssues: suspend (List<DownloadLibraryIssue>) -> Int,
    /** 忽略这些问题 (不再提示). */
    val onDismissIssues: (List<String>) -> Unit,
)

/**
 * 下载库设置: 目录、目录结构、命名方式、媒体中心元数据与硬链接策略.
 */
@Composable
fun SettingsScope.DownloadLibrarySettings(state: DownloadLibraryGroupState) {
    val settings by state.mediaCacheSettingsState
    val tasker = rememberAsyncHandler()
    val toaster = LocalToaster.current

    Group(
        title = { Text(stringResource(Lang.settings_download_library_title)) },
        description = { Text(stringResource(Lang.settings_download_library_description)) },
    ) {
        SwitchItem(
            checked = settings.downloadLibraryEnabled,
            onCheckedChange = {
                state.mediaCacheSettingsState.update(settings.copy(downloadLibraryEnabled = it))
            },
            title = { Text(stringResource(Lang.settings_download_library_enable)) },
        )

        if (settings.downloadLibraryEnabled) {
            Column {
                HorizontalDividerItem()

                DownloadLibraryDirectoryItem(state)

                HorizontalDividerItem()

                DropdownItem(
                    title = { Text(stringResource(Lang.settings_download_library_layout)) },
                    selected = { settings.downloadLibraryLayout },
                    values = { DownloadLibraryLayoutMode.entries },
                    description = { Text(stringResource(Lang.settings_download_library_layout_description)) },
                    itemText = { mode ->
                        Text(
                            when (mode) {
                                DownloadLibraryLayoutMode.GROUP_BY_SOURCE -> "番剧 / 来源 / 集数"
                                DownloadLibraryLayoutMode.MEDIA_CENTER -> "番剧 / Season / SxxExx"
                            },
                        )
                    },
                    onSelect = { mode ->
                        state.mediaCacheSettingsState.update(settings.copy(downloadLibraryLayout = mode))
                    },
                )

                HorizontalDividerItem()

                DropdownItem(
                    title = { Text(stringResource(Lang.settings_download_library_naming)) },
                    selected = { settings.downloadLibraryNaming },
                    values = { DownloadLibraryNamingMode.entries },
                    itemText = { mode ->
                        Text(
                            when (mode) {
                                DownloadLibraryNamingMode.EPISODE_SORT_ONLY -> "01.mkv"
                                DownloadLibraryNamingMode.EPISODE_SORT_AND_NAME -> "01 第一话.mkv"
                            },
                        )
                    },
                    onSelect = { mode ->
                        state.mediaCacheSettingsState.update(settings.copy(downloadLibraryNaming = mode))
                    },
                )

                HorizontalDividerItem()

                SwitchItem(
                    checked = settings.downloadLibraryMediaMetadata,
                    onCheckedChange = {
                        state.mediaCacheSettingsState.update(
                            settings.copy(downloadLibraryMediaMetadata = it),
                        )
                    },
                    title = { Text(stringResource(Lang.settings_download_library_metadata)) },
                    description = { Text(stringResource(Lang.settings_download_library_metadata_description)) },
                )

                HorizontalDividerItem()

                SwitchItem(
                    checked = settings.downloadLibraryHardLink,
                    onCheckedChange = {
                        state.mediaCacheSettingsState.update(settings.copy(downloadLibraryHardLink = it))
                    },
                    title = { Text(stringResource(Lang.settings_download_library_hardlink)) },
                    description = { Text(stringResource(Lang.settings_download_library_hardlink_description)) },
                )

                HorizontalDividerItem()

                SwitchItem(
                    checked = settings.downloadLibraryVerify,
                    onCheckedChange = {
                        state.mediaCacheSettingsState.update(settings.copy(downloadLibraryVerify = it))
                    },
                    title = { Text("下载后校验视频") },
                    description = { Text("检查容器结构是否完整, 无法播放的会在下面列出并允许重试") },
                )

                HorizontalDividerItem()

                // 校验精度: 三档, 每档一行说明, 下拉框放右侧留出空白, 不再挤成一行
                var modeExpanded by remember { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("校验精度", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            when (settings.downloadLibraryVerifyMode) {
                                VerifyMode.SAMPLED -> "抽样解码: 沿时间轴取几段解码, 几秒出结果, 但只覆盖抽中的那几秒"
                                VerifyMode.KEYFRAME -> "关键帧扫描: 全片只解关键帧, 覆盖整个文件又不慢, 推荐"
                                VerifyMode.FAST_SCAN -> "结构扫描: 不解码, 顺序读一遍, 只能发现截断/丢包/坏索引"
                                VerifyMode.FULL_DECODE -> "整片解码: 逐帧解一遍, 唯一能百分百确认的方法, 一集要好几分钟"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box {
                        TextButton(onClick = { modeExpanded = true }) {
                            Text(
                                when (settings.downloadLibraryVerifyMode) {
                                    VerifyMode.SAMPLED -> "抽样解码 ▾"
                                    VerifyMode.KEYFRAME -> "关键帧扫描 ▾"
                                    VerifyMode.FAST_SCAN -> "结构扫描 ▾"
                                    VerifyMode.FULL_DECODE -> "整片解码 ▾"
                                },
                            )
                        }
                        DropdownMenu(expanded = modeExpanded, onDismissRequest = { modeExpanded = false }) {
                            listOf(
                                VerifyMode.SAMPLED to "抽样解码 (最快)",
                                VerifyMode.KEYFRAME to "关键帧扫描 (推荐)",
                                VerifyMode.FAST_SCAN to "结构扫描 (不解码)",
                                VerifyMode.FULL_DECODE to "整片解码 (最彻底)",
                            ).forEach { (mode, text) ->
                                DropdownMenuItem(
                                    text = { Text(text) },
                                    onClick = {
                                        state.mediaCacheSettingsState.update(
                                            settings.copy(downloadLibraryVerifyMode = mode),
                                        )
                                        modeExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }

                if (settings.downloadLibraryVerifyMode == VerifyMode.SAMPLED) {
                    HorizontalDividerItem()

                    var samplesExpanded by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("抽样点数", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "每段解码 3 秒, 抽得越多越容易抓到中后段的坏点",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box {
                            TextButton(onClick = { samplesExpanded = true }) {
                                Text("${settings.downloadLibraryVerifySamples} 段 ▾")
                            }
                            DropdownMenu(
                                expanded = samplesExpanded,
                                onDismissRequest = { samplesExpanded = false },
                            ) {
                                listOf(3, 5, 8, 10, 15, 20).forEach { count ->
                                    DropdownMenuItem(
                                        text = { Text("$count 段") },
                                        onClick = {
                                            state.mediaCacheSettingsState.update(
                                                settings.copy(downloadLibraryVerifySamples = count),
                                            )
                                            samplesExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDividerItem()

                // 后台自动巡检: 每隔一段时间自动抽几集校验
                SwitchItem(
                    checked = settings.downloadLibraryAutoVerifyEnabled,
                    onCheckedChange = {
                        state.mediaCacheSettingsState.update(
                            settings.copy(downloadLibraryAutoVerifyEnabled = it),
                        )
                    },
                    title = { Text("后台自动巡检") },
                    description = {
                        Text("每过一段时间自动挑几集已下载的做一次校验, 不用手动点; 关闭则完全不跑")
                    },
                )

                if (settings.downloadLibraryAutoVerifyEnabled) {
                    HorizontalDividerItem()

                    var intervalExpanded by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("巡检间隔", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "每隔多久跑一轮",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box {
                            TextButton(onClick = { intervalExpanded = true }) {
                                Text("${settings.downloadLibraryAutoVerifyIntervalMinutes} 分钟 ▾")
                            }
                            DropdownMenu(
                                expanded = intervalExpanded,
                                onDismissRequest = { intervalExpanded = false },
                            ) {
                                listOf(10, 30, 60, 120, 360).forEach { minutes ->
                                    DropdownMenuItem(
                                        text = { Text("$minutes 分钟") },
                                        onClick = {
                                            state.mediaCacheSettingsState.update(
                                                settings.copy(downloadLibraryAutoVerifyIntervalMinutes = minutes),
                                            )
                                            intervalExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDividerItem()

                    var batchExpanded by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("每轮校验几集", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "按下载完成时间挑, 已经转移的不重复校验",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box {
                            TextButton(onClick = { batchExpanded = true }) {
                                Text("${settings.downloadLibraryAutoVerifyBatch} 集 ▾")
                            }
                            DropdownMenu(
                                expanded = batchExpanded,
                                onDismissRequest = { batchExpanded = false },
                            ) {
                                listOf(1, 3, 5, 10, 20).forEach { count ->
                                    DropdownMenuItem(
                                        text = { Text("$count 集") },
                                        onClick = {
                                            state.mediaCacheSettingsState.update(
                                                settings.copy(downloadLibraryAutoVerifyBatch = count),
                                            )
                                            batchExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDividerItem()

                SwitchItem(
                    checked = settings.downloadLibraryDeleteSource,
                    onCheckedChange = {
                        state.mediaCacheSettingsState.update(settings.copy(downloadLibraryDeleteSource = it))
                    },
                    title = { Text("校验通过后删除缓存副本") },
                    description = {
                        Text("网页资源会直接移动到下载库, 缓存目录里不再有第二份; 播放也读下载库那份文件")
                    },
                )

                HorizontalDividerItem()

                DownloadLibraryIssuesItem(state)

                HorizontalDividerItem()

                val bulk by state.bulkProgress.collectAsState()
                bulk?.let { progress ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        LinearProgressIndicator(
                            progress = { progress.percent },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "${progress.label} ${progress.done}/${progress.total}" +
                                    if (progress.failed > 0) " · 失败 ${progress.failed}" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }

                RowButtonItem(
                    title = { Text(stringResource(Lang.settings_download_library_organize)) },
                    icon = { Icon(Icons.Rounded.ArrowOutward, null) },
                    onClick = {
                        tasker.launch {
                            val report = state.onOrganizeAll()
                            if (report == null) {
                                toaster.toast(getString(Lang.settings_download_library_organize_result, 0, 0, 0, 0))
                            } else {
                                toaster.toast(
                                    getString(
                                        Lang.settings_download_library_organize_result,
                                        report.linked + report.copied + report.moved,
                                        report.skipped,
                                        report.failed,
                                        report.metadataFiles,
                                    ),
                                )
                            }
                        }
                    },
                )
            }
        }
    }
}

/**
 * 下载库目录一行. 各平台的文件选择能力不同, 因此由平台实现.
 */
@Composable
expect fun SettingsScope.DownloadLibraryDirectoryItem(state: DownloadLibraryGroupState)

/**
 * 在系统文件管理器中打开下载库目录.
 */
expect fun openDownloadLibraryDirectory(path: String): Boolean


/**
 * 下载后校验失败 (无法播放) 的剧集列表, 支持单选/全选后批量按原来源重试或删除.
 */
@Composable
private fun DownloadLibraryIssuesItem(state: DownloadLibraryGroupState) {
    val issues by state.issues.collectAsState()
    if (issues.isEmpty()) return
    val tasker = rememberAsyncHandler()
    val toaster = LocalToaster.current
    val selected = remember { mutableStateListOf<String>() }
    var dialogIssue by remember { mutableStateOf<DownloadLibraryIssue?>(null) }

    // 已不存在的条目从选择集里剔除
    val selectedValid = selected.filter { id -> issues.any { it.cacheId == id } }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.width(8.dp))
            Text(
                "有 ${issues.size} 个视频下载后不完整, 无法播放",
                style = MaterialTheme.typography.titleSmall,
            )
        }
        Spacer(Modifier.width(4.dp))
        Text(
            "这些集已保留源缓存, 可以按原来源重试, 或删除后到剧集页换其他源重新下载。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        issues.forEach { issue ->
            Row(
                Modifier.fillMaxWidth().clickable { dialogIssue = issue },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = issue.cacheId in selected,
                    onCheckedChange = { checked ->
                        if (checked) selected.add(issue.cacheId) else selected.remove(issue.cacheId)
                    },
                )
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(issue.displayName, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        issue.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                TextButton(onClick = { dialogIssue = issue }) { Text("处理") }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = selectedValid.size == issues.size,
                onCheckedChange = { checked ->
                    selected.clear()
                    if (checked) selected.addAll(issues.map { it.cacheId })
                },
            )
            Text("全选", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.weight(1f))
            TextButton(
                enabled = selectedValid.isNotEmpty(),
                onClick = {
                    val targets = issues.filter { it.cacheId in selectedValid }
                    tasker.launch {
                        val ok = state.onRetryIssues(targets)
                        selected.clear()
                        toaster.toast("已按原来源重新开始下载 $ok 集")
                    }
                },
            ) { Text("重试所选") }
            TextButton(
                enabled = selectedValid.isNotEmpty(),
                onClick = {
                    val targets = issues.filter { it.cacheId in selectedValid }
                    tasker.launch {
                        val ok = state.onDeleteIssues(targets)
                        selected.clear()
                        toaster.toast("已删除 $ok 个损坏文件")
                    }
                },
            ) { Text("删除所选") }
        }
    }

    dialogIssue?.let { issue ->
        AlertDialog(
            onDismissRequest = { dialogIssue = null },
            title = { Text(issue.displayName) },
            text = {
                Column {
                    Text("文件已下载完成, 但结构校验没通过, 播放器会打不开。")
                    Spacer(Modifier.width(4.dp))
                    Text("原因: ${issue.reason}")
                    Text("来源: ${issue.sourceName}")
                    if (issue.sizeBytes > 0) {
                        Text("文件大小: ${issue.sizeBytes / 1024 / 1024} MB")
                    }
                    Text("路径: ${issue.path}", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    dialogIssue = null
                    tasker.launch {
                        val ok = state.onRetryIssues(listOf(issue))
                        toaster.toast(if (ok > 0) "已按原来源重新下载" else "重试失败, 请到剧集页换源")
                    }
                }) { Text("按原来源重试") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        dialogIssue = null
                        state.onDismissIssues(listOf(issue.cacheId))
                    }) { Text("忽略") }
                    TextButton(onClick = {
                        dialogIssue = null
                        tasker.launch {
                            val ok = state.onDeleteIssues(listOf(issue))
                            toaster.toast(if (ok > 0) "已删除损坏文件与缓存" else "已删除缓存")
                        }
                    }) { Text("删除") }
                }
            },
        )
    }
}
