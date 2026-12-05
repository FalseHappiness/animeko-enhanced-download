/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.settings.tabs.media

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import me.him188.ani.app.ui.settings.framework.components.SettingsScope

@Composable
actual fun SettingsScope.DownloadLibraryDirectoryItem(state: DownloadLibraryGroupState) {
    // iOS 沙盒不支持把文件导出到用户可见目录, 因此不提供下载库设置.
}

actual fun openDownloadLibraryDirectory(path: String): Boolean = false
