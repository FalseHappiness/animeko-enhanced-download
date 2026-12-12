/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license that can be found in the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.io.File

@Composable
actual fun rememberOpenPathOpener(): (String) -> Boolean {
    val context = LocalContext.current
    return remember(context) { { path -> openWithSystem(context, path) } }
}

private fun openWithSystem(context: Context, path: String): Boolean {
    val target = runCatching { File(path) }.getOrNull() ?: return false
    val dir = if (target.isDirectory) target else target.parentFile ?: target

    // 1) 系统外部存储目录 (Download 之类) 用 DocumentsContract, 系统文件管理器与 MT 管理器都能接住
    val externalRoot = Environment.getExternalStorageDirectory()?.absolutePath
    if (externalRoot != null && dir.absolutePath.startsWith(externalRoot)) {
        val relative = dir.absolutePath.removePrefix(externalRoot).trimStart('/')
        val documentId = if (relative.isEmpty()) "primary:" else "primary:$relative"
        val uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", documentId)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (intent.resolveActivity(context.packageManager) != null) {
            runCatching { context.startActivity(intent) }.onSuccess { return true }
        }
    }

    // 2) file:// + resource/folder: MT 管理器这类会接 (系统 7.0+ 可能抛 FileUriExposed, 所以放在 runCatching 里)
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.fromFile(dir), "resource/folder")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(context.packageManager) != null) {
            context.startActivity(intent)
            return true
        }
    }

    // 3) 兜底: 弹出"分享到"让用户自己挑文件管理器 (MT 管理器/系统文件都在里面)
    return runCatching {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, dir.absolutePath)
        context.startActivity(
            Intent.createChooser(send, "用其它应用打开路径")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    }.getOrDefault(false)
}
