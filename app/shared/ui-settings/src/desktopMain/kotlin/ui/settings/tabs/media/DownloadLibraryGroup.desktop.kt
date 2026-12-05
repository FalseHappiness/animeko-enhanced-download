/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.settings.tabs.media

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowOutward
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.dialogs.FileKitDialogSettings
import io.github.vinceglb.filekit.dialogs.compose.rememberDirectoryPickerLauncher
import me.him188.ani.app.ui.foundation.widgets.LocalToaster
import me.him188.ani.app.ui.lang.Lang
import me.him188.ani.app.ui.lang.settings_download_library_choose_directory
import me.him188.ani.app.ui.lang.settings_download_library_location
import me.him188.ani.app.ui.lang.settings_download_library_location_description
import me.him188.ani.app.ui.lang.settings_download_library_open
import me.him188.ani.app.ui.settings.framework.components.RowButtonItem
import me.him188.ani.app.ui.settings.framework.components.SettingsScope
import me.him188.ani.app.ui.settings.framework.components.TextFieldItem
import me.him188.ani.utils.io.absolutePath
import org.jetbrains.compose.resources.stringResource
import java.awt.Desktop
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
            val dir = try {
                File(it).canonicalFile
            } catch (e: Exception) {
                toaster.toast(e.message ?: "Invalid path")
                return@TextFieldItem
            }
            if (!dir.exists() && !dir.mkdirs()) {
                toaster.toast("Cannot create directory: ${dir.path}")
                return@TextFieldItem
            }
            if (!dir.isDirectory || !dir.canWrite()) {
                toaster.toast("Directory is not writable: ${dir.path}")
                return@TextFieldItem
            }
            state.mediaCacheSettingsState.update(
                settings.copy(downloadLibraryDir = dir.path),
            )
        },
        textFieldDescription = {
            Text(stringResource(Lang.settings_download_library_location_description))
        },
        extra = { textFieldValue ->
            val directoryPicker = rememberDirectoryPickerLauncher(
                directory = PlatformFile(currentDir),
                dialogSettings = FileKitDialogSettings(
                    title = stringResource(Lang.settings_download_library_choose_directory),
                ),
            ) {
                it?.let { picked -> textFieldValue.value = picked.file.absolutePath }
            }
            OutlinedButton({ directoryPicker.launch() }) {
                Text(stringResource(Lang.settings_download_library_choose_directory))
            }
        },
    )

    RowButtonItem(
        title = { Text(stringResource(Lang.settings_download_library_open)) },
        icon = { Icon(Icons.Rounded.ArrowOutward, null) },
        onClick = { openDownloadLibraryDirectory(currentDir) },
    )
}

actual fun openDownloadLibraryDirectory(path: String): Boolean {
    return runCatching {
        val dir = File(path)
        if (!dir.isDirectory) return@runCatching false
        Desktop.getDesktop().open(dir)
        true
    }.getOrDefault(false)
}
