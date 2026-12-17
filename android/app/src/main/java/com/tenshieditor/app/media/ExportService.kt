package com.tenshieditor.app.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.tenshieditor.core.ExportPlan
import java.io.File

/**
 * ForegroundService keeping 60 fps hardware exports alive when the screen turns off
 * or the user switches apps.
 */
class ExportService : Service() {

    private var exporter: Media3VideoExporter? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                exporter?.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val request = pendingRequest
                pendingRequest = null
                if (request == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                promoteToForeground(progressPercent = 0)
                val runner = Media3VideoExporter(applicationContext)
                exporter = runner
                runner.startExport(
                    plan = request.plan,
                    outputFile = request.outputFile,
                    onProgress = { progress ->
                        val pct = (progress * 100f).toInt().coerceIn(0, 100)
                        updateNotification(pct)
                        request.onProgress(progress)
                    },
                    onCompleted = { file ->
                        request.onCompleted(file)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    },
                    onFailed = { error ->
                        request.onFailed(error)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    },
                )
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        exporter?.cancel()
        exporter = null
        super.onDestroy()
    }

    private fun promoteToForeground(progressPercent: Int) {
        val notification = buildNotification(progressPercent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(progressPercent: Int) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, buildNotification(progressPercent))
    }

    private fun buildNotification(progressPercent: Int): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TenshiEditor • Exportando base MP4")
            .setContentText("Renderizando: $progressPercent%")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setProgress(100, progressPercent, false)
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Exportação de vídeo",
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    data class PendingExportRequest(
        val plan: ExportPlan,
        val outputFile: File,
        val onProgress: (Float) -> Unit,
        val onCompleted: (File) -> Unit,
        val onFailed: (String) -> Unit,
    )

    companion object {
        private const val CHANNEL_ID = "tenshi_export_channel"
        private const val NOTIFICATION_ID = 4101
        private const val ACTION_START = "com.tenshieditor.app.action.START_EXPORT"
        private const val ACTION_CANCEL = "com.tenshieditor.app.action.CANCEL_EXPORT"

        @Volatile
        private var pendingRequest: PendingExportRequest? = null

        fun start(context: Context, request: PendingExportRequest) {
            pendingRequest = request
            val intent = Intent(context, ExportService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun cancel(context: Context) {
            val intent = Intent(context, ExportService::class.java).apply {
                action = ACTION_CANCEL
            }
            context.startService(intent)
        }
    }
}
