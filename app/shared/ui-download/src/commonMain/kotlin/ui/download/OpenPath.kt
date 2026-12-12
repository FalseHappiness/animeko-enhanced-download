/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license that can be found in the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.ui.download

import androidx.compose.runtime.Composable

/**
 * 用系统里其它 App 打开一个本地路径 (目录或文件).
 *
 * 手机端优先交给系统"文件"接口, 这样 MT 管理器、系统文件管理器等都能接住;
 * 桌面端用系统默认文件管理器. 返回是否成功唤起.
 */
@Composable
expect fun rememberOpenPathOpener(): (String) -> Boolean
