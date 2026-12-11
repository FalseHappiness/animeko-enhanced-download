/*
 * Copyright (C) 2024-2026 OpenAni and contributors.
 *
 * 此源代码的使用受 GNU AFFERO GENERAL PUBLIC LICENSE version 3 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the GNU AGPLv3 license, which can be found at the following link.
 *
 * https://github.com/open-ani/ani/blob/main/LICENSE
 */

package me.him188.ani.app.domain.media.library

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import me.him188.ani.app.domain.media.cache.MediaCacheState
import me.him188.ani.app.domain.media.download.MediaDownloadManager
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * 把下载进度同步到前台服务, 让系统不要在后台掐断下载.
 */
class AndroidDownloadKeepAlive(private val context: Context) : DownloadKeepAlive {
    override fun update(state: DownloadProgressState) {
        DownloadKeepAliveService.latest.value = state
        val intent = Intent(context, DownloadKeepAliveService::class.java)
        if (!state.isIdle) {
            // 应用在前台发起下载时允许启动前台服务; 后台恢复失败也只是没有通知, 不影响下载本身
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { android.util.Log.w("AnimekoDownload", "Cannot start keep-alive service", it) }
        } else {
            runCatching { context.stopService(intent) }
        }
    }
}

/**
 * 下载期间常驻的前台服务: 只负责让进程活下去, 并显示总进度与每一集的进度.
 */
class DownloadKeepAliveService : Service(), KoinComponent {
    private val downloads: MediaDownloadManager by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForegroundCompat(buildNotification(DownloadKeepAliveService.latest.value))
        scope.launch {
            downloads.snapshots().collect { snapshots ->
                val state = buildState(snapshots)
                latest.value = state
                if (state.isIdle) {
                    stopSelf()
                    return@collect
                }
                notify(buildNotification(state))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildState(snapshots: List<me.him188.ani.app.domain.media.download.DownloadSnapshot>): DownloadProgressState {
        val active = snapshots.filter {
            it.status == MediaCacheState.IN_PROGRESS || it.status == MediaCacheState.PAUSED
        }
        val completed = snapshots.count { it.status == MediaCacheState.COMPLETED }
        val percents = snapshots.map { snapshot ->
            if (snapshot.status == MediaCacheState.COMPLETED) 100
            else ((snapshot.progress.getOrNull() ?: 0f) * 100).toInt().coerceIn(0, 99)
        }
        val speed = snapshots.mapNotNull { it.downloadSpeed.takeIf { size -> !size.isUnspecified } }
            .sumOf { it.inBytes }
        return DownloadProgressState(
            activeCount = active.count { it.status == MediaCacheState.IN_PROGRESS },
            completedCount = completed,
            totalCount = snapshots.size,
            overallPercent = if (percents.isEmpty()) 0 else percents.sum() / percents.size,
            speedBytesPerSecond = speed.takeIf { it > 0 },
            items = active.sortedByDescending { it.progress.getOrNull() ?: 0f }.map { snapshot ->
                DownloadProgressItem(
                    title = buildString {
                        append(snapshot.metadata.episodeSort)
                        if (snapshot.metadata.episodeName.isNotBlank()) {
                            append(' ')
                            append(snapshot.metadata.episodeName)
                        }
                    },
                    percent = ((snapshot.progress.getOrNull() ?: 0f) * 100).toInt().coerceIn(0, 100),
                    paused = snapshot.status == MediaCacheState.PAUSED,
                )
            },
        )
    }

    private fun createChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "下载进度", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    setSound(null, null)
                },
            )
        }
    }

    private fun notify(notification: android.app.Notification) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun startForegroundCompat(notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /**
     * 收起时: 标题显示正在下载的集数与总进度条; 展开后逐集显示进度条, 已下载完的集不再列出.
     */
    private fun buildNotification(state: DownloadProgressState): android.app.Notification {
        val title = when {
            state.activeCount > 0 -> "正在下载 ${state.activeCount} 集 · ${state.overallPercent}%"
            else -> "下载已完成"
        }
        val speedText = state.speedBytesPerSecond?.let { formatSpeed(it) }
        val summary = buildString {
            append("总进度 ${state.completedCount}/${state.totalCount}")
            if (speedText != null) {
                append(" · ")
                append(speedText)
            }
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle(title)
            .setContentText(summary)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, state.overallPercent.coerceIn(0, 100), false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (state.items.size > 1) {
            builder.setSubText("展开查看每集进度")
        }
        if (state.items.isNotEmpty()) {
            val lines = state.items.map { item ->
                val bar = progressBar(item.percent)
                val suffix = if (item.paused) " (已暂停)" else " ${item.percent}%"
                "$bar$suffix ${item.title}"
            }
            builder.setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    (listOf("共 ${state.totalCount} 集, 已完成 ${state.completedCount} 集, 总进度 ${state.overallPercent}%") + lines)
                        .joinToString("\n"),
                ),
            )
        }
        return builder.build()
    }

    private fun progressBar(percent: Int): String {
        val filled = (percent.coerceIn(0, 100) * 10) / 100
        return "█".repeat(filled) + "░".repeat(10 - filled)
    }

    private fun formatSpeed(bytesPerSecond: Long): String {
        val mb = bytesPerSecond / 1024.0 / 1024.0
        return if (mb >= 1) {
            String.format("%.1f MB/s", mb)
        } else {
            String.format("%.0f KB/s", bytesPerSecond / 1024.0)
        }
    }

    companion object {
        const val CHANNEL_ID = "animeko_download_progress"
        const val NOTIFICATION_ID = 0x1A1E

        val latest = MutableStateFlow(DownloadProgressState(0, 0, 0, 0, null, emptyList()))
    }
}
