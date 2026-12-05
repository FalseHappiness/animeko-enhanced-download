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
import androidx.compose.runtime.getValue
import me.him188.ani.app.ui.foundation.widgets.LocalToaster
import me.him188.ani.app.ui.lang.Lang
import me.him188.ani.app.ui.lang.settings_download_library_location
import me.him188.ani.app.ui.lang.settings_download_library_location_description
import me.him188.ani.app.ui.settings.framework.components.SettingsScope
import me.him188.ani.app.ui.settings.framework.components.TextFieldItem
import org.jetbrains.compose.resources.stringResource
import java.io.File

@Composable
actual fun SettingsScope.DownloadLibraryDirectoryItem(state: DownloadLibraryGroupState) {
    val settings by state.mediaCacheSettingsState
    val toaster = LocalToaster.current
    val currentDir = settings.downloadLibraryDir ?: state.defaultLibraryDir

    TextFieldItem(
        currentDir,
        title = { Text(stringResource(Lang.settings_download_library_location)) },
        onValueChangeCompleted = {
            val dir = File(it)
            val created = dir.isDirectory || dir.mkdirs()
            if (!created || !dir.canWrite()) {
                toaster.toast("无法写入该目录: $it")
                return@TextFieldItem
            }
            state.mediaCacheSettingsState.update(settings.copy(downloadLibraryDir = dir.absolutePath))
        },
        textFieldDescription = {
            Text(stringResource(Lang.settings_download_library_location_description))
        },
    )
}

actual fun openDownloadLibraryDirectory(path: String): Boolean = false
