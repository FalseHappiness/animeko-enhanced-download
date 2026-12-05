/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.settings.tabs.media

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowOutward
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import me.him188.ani.app.data.models.preference.DownloadLibraryLayoutMode
import me.him188.ani.app.data.models.preference.DownloadLibraryNamingMode
import me.him188.ani.app.data.models.preference.MediaCacheSettings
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
import me.him188.ani.app.ui.settings.framework.components.HorizontalDividerItem
import me.him188.ani.app.ui.settings.framework.components.RowButtonItem
import me.him188.ani.app.ui.settings.framework.components.SettingsScope
import me.him188.ani.app.ui.settings.framework.components.SwitchItem
import org.jetbrains.compose.resources.stringResource

@Stable
class DownloadLibraryGroupState(
    val mediaCacheSettingsState: SettingsState<MediaCacheSettings>,
    /** 平台默认下载库目录, 未设置时显示与使用. */
    val defaultLibraryDir: String,
    /** 手动整理全部已完成的下载, 返回统计结果; 平台不支持时返回 `null`. */
    val onOrganizeAll: suspend () -> DownloadLibraryReport?,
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

                RowButtonItem(
                    title = { Text(stringResource(Lang.settings_download_library_organize)) },
                    icon = { Icon(Icons.Rounded.ArrowOutward, null) },
                    onClick = {
                        tasker.launch {
                            val report = state.onOrganizeAll()
                            if (report == null) {
                                toaster.toast(
                                    stringResource(Lang.settings_download_library_organize_result, 0, 0, 0, 0),
                                )
                            } else {
                                toaster.toast(
                                    stringResource(
                                        Lang.settings_download_library_organize_result,
                                        report.linked + report.copied,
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
