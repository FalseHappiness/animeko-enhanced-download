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
import me.him188.ani.utils.logging.logger
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * 把下载进度同步到前台服务, 让系统不要在后台掐断下载.
 */
class AndroidDownloadKeepAlive(private val context: Context) : DownloadKeepAlive {
    override fun update(activeCount: Int, completedCount: Int, totalCount: Int) {
        DownloadKeepAliveService.latest.value = activeCount to (completedCount to totalCount)
        val intent = Intent(context, DownloadKeepAliveService::class.java)
        if (activeCount > 0) {
            // 应用在前台发起下载时允许启动前台服务; 后台恢复失败也只是没有通知, 不影响下载本身
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { logger.warn { "Cannot start download keep-alive service: ${it.message}" } }
        } else {
            runCatching { context.stopService(intent) }
        }
    }

    private companion object {
        val logger = logger<AndroidDownloadKeepAlive>()
    }
}

/**
 * 下载期间常驻的前台服务: 只负责让进程活下去, 并显示"正在下载 X 集".
 */
class DownloadKeepAliveService : Service(), KoinComponent {
    private val downloads: MediaDownloadManager by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForegroundCompat(buildText(0 to (0 to 0)))
        scope.launch {
            downloads.snapshots().collect { snapshots ->
                val total = snapshots.size
                val completed = snapshots.count { it.status == MediaCacheState.COMPLETED }
                // 暂停的集不算"正在下载", 否则通知会一直挂着
                val active = snapshots.count { it.status == MediaCacheState.IN_PROGRESS }
                latest.value = active to (completed to total)
                if (active == 0) {
                    stopSelf()
                    return@collect
                }
                notify(buildText(active to (completed to total)))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "下载进度", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
        }
    }

    private fun buildText(state: Pair<Int, Pair<Int, Int>>): String {
        val (active, counts) = state
        val (completed, total) = counts
        return if (active > 0) {
            "正在下载 $active 集 (已完成 $completed / $total)"
        } else {
            "下载已全部完成"
        }
    }

    private fun notify(text: String) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun startForegroundCompat(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(text: String) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle("Animeko 下载")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    companion object {
        const val CHANNEL_ID = "animeko_download_progress"
        const val NOTIFICATION_ID = 0x1A1E

        val latest = MutableStateFlow(0 to (0 to 0))
    }
}
