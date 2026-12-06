/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.download

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.him188.ani.app.domain.media.library.DownloadLibraryManager
import org.koin.mp.KoinPlatform

/**
 * 删除下载前的确认: 让用户选择是否连下载库 (自己指定的目录) 里的视频一起删掉.
 *
 * 默认勾选, 与"不要存两份"的预期一致; 取消勾选则只删软件内的下载记录, 磁盘上的视频保留.
 *
 * @return 传入待删除的 id 集合, 弹出确认框; 用户确认后才真正执行 [onDelete].
 */
@Composable
fun rememberDeleteDownloadsHandler(
    onDelete: (ids: Set<String>) -> Unit,
): (Set<String>) -> Unit {
    var pending by remember { mutableStateOf<Set<String>?>(null) }
    var deleteLibraryFiles by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    val libraryManager = remember {
        runCatching { KoinPlatform.getKoin().getOrNull<DownloadLibraryManager>() }.getOrNull()
    }

    pending?.let { ids ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("删除下载") },
            text = {
                Column {
                    Text("将删除软件内的下载记录与缓存文件。")
                    if (libraryManager != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .clickable { deleteLibraryFiles = !deleteLibraryFiles },
                        ) {
                            Checkbox(checked = deleteLibraryFiles, onCheckedChange = { deleteLibraryFiles = it })
                            Text("同时删除下载目录里的视频文件")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val targets = ids
                    val alsoLibrary = deleteLibraryFiles
                    pending = null
                    scope.launch {
                        if (alsoLibrary && libraryManager != null) {
                            runCatching { libraryManager.deleteEpisodeFiles(targets) }
                        }
                        onDelete(targets)
                    }
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text("取消") }
            },
        )
    }

    return remember { { ids: Set<String> -> if (ids.isNotEmpty()) pending = ids } }
}
