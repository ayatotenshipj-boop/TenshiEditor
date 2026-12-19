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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * ForegroundService keeping 60 fps hardware exports AND final MediaStore publishing alive
 * when the screen turns off or the user switches apps.
 *
 * - Uses `mediaProcessing` on Android 15+ and `dataSync` on Android 14 (API 34).
 * - Implements `onTimeout` for Android 15+ (`mediaProcessing`).
 * - Publishes the rendered MP4 to `MediaStore` (`Movies/TenshiEditor`) BEFORE stopping foreground,
 *   preventing App Freezer kills or orphaned `IS_PENDING=1` entries.
 */
class ExportService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var exporter: Media3VideoExporter? = null
    private var activeRequest: PendingExportRequest? = null
    private var activePublishJob: Job? = null
    private var lastNotifiedPercent: Int = -1
    private var lastNotifiedText: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always satisfy startForegroundService() contract immediately on Android 12+.
        promoteToForeground(progressPercent = 0)

        when (intent?.action) {
            ACTION_START -> {
                val requestId = intent.getStringExtra(EXTRA_REQUEST_ID)
                val request = requestId?.let { pendingRequests.remove(it) }
                if (request == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                // Cancel any prior active export before replacing so Transformer never leaks.
                activePublishJob?.cancel()
                activePublishJob = null
                exporter?.cancel()
                activeRequest?.onFailed?.invoke("Exportação substituída por uma nova solicitação.")
                activeRequest = request
                lastNotifiedPercent = 0
                lastNotifiedText = "Renderizando: 0%"
                val runner = Media3VideoExporter(applicationContext)
                exporter = runner
                runner.startExportWithStatus(
                    plan = request.plan,
                    outputFile = request.tempOutputFile,
                    hardwareCompatMode = request.hardwareCompatMode,
                    onProgress = { progress ->
                        val pct = (progress * 100f).toInt().coerceIn(0, 100)
                        updateNotification(pct)
                        request.onProgress(progress)
                    },
                    onStatusMessage = { msg ->
                        updateNotification(0, msg)
                        request.onStatusMessage(msg)
                    },
                    onCompleted = { renderedFile ->
                        if (exporter === runner) {
                            exporter = null
                        }
                        if (activeRequest !== request) {
                            if (renderedFile.exists()) renderedFile.delete()
                            return@startExportWithStatus
                        }
                        updateNotification(100, "Salvando na Galeria...")
                        activePublishJob = serviceScope.launch {
                            val publishResult = try {
                                Result.success(
                                    request.outputPublisher.publish(renderedFile, request.finalOutputFile)
                                )
                            } catch (ce: CancellationException) {
                                if (renderedFile.exists()) renderedFile.delete()
                                throw ce
                            } catch (err: Throwable) {
                                if (renderedFile.exists()) renderedFile.delete()
                                Result.failure(err)
                            }
                            withContext(Dispatchers.Main) {
                                activePublishJob = null
                                if (activeRequest !== request) return@withContext
                                activeRequest = null
                                publishResult
                                    .onSuccess { published ->
                                        request.onCompleted(published)
                                    }
                                    .onFailure { err ->
                                        request.onFailed("Falha ao salvar MP4 final: ${err.message}")
                                    }
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                            }
                        }
                    },
                    onFailed = { error ->
                        if (exporter === runner) {
                            exporter = null
                        }
                        activeRequest = null
                        request.onFailed(error)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    },
                )
            }
            else -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        handleServiceTimeout()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleServiceTimeout()
    }

    private fun handleServiceTimeout() {
        activePublishJob?.cancel()
        activePublishJob = null
        exporter?.cancel()
        exporter = null
        val req = activeRequest
        activeRequest = null
        req?.tempOutputFile?.takeIf(File::exists)?.delete()
        req?.onFailed("Tempo limite do serviço em segundo plano atingido. Tente novamente com a tela ativa.")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cancelActiveExport() {
        activePublishJob?.cancel()
        activePublishJob = null
        exporter?.cancel()
        exporter = null
        val req = activeRequest
        activeRequest = null
        req?.tempOutputFile?.takeIf(File::exists)?.delete()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        activePublishJob?.cancel()
        activePublishJob = null
        exporter?.cancel()
        exporter = null
        activeRequest?.tempOutputFile?.takeIf(File::exists)?.delete()
        activeRequest = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(progressPercent: Int) {
        val text = "Renderizando: $progressPercent%"
        lastNotifiedPercent = progressPercent
        lastNotifiedText = text
        val notification = buildNotification(progressPercent, text)
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING,
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            }
            else -> {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun updateNotification(progressPercent: Int, text: String = "Renderizando: $progressPercent%") {
        if (progressPercent == lastNotifiedPercent && text == lastNotifiedText) return
        lastNotifiedPercent = progressPercent
        lastNotifiedText = text
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, buildNotification(progressPercent, text))
    }

    private fun buildNotification(progressPercent: Int, contentText: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TenshiEditor • Exportando base MP4")
            .setContentText(contentText)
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
        val tempOutputFile: File,
        val finalOutputFile: File,
        val outputPublisher: ExportOutputPublisher,
        val hardwareCompatMode: Boolean,
        val onProgress: (Float) -> Unit,
        val onStatusMessage: (String) -> Unit = {},
        val onCompleted: (PublishedExport) -> Unit,
        val onFailed: (String) -> Unit,
    )

    companion object {
        private const val CHANNEL_ID = "tenshi_export_channel"
        private const val NOTIFICATION_ID = 4101
        private const val ACTION_START = "com.tenshieditor.app.action.START_EXPORT"
        private const val EXTRA_REQUEST_ID = "extra_export_request_id"

        private val pendingRequests = ConcurrentHashMap<String, PendingExportRequest>()

        @Volatile
        private var activeInstance: ExportService? = null

        fun start(context: Context, request: PendingExportRequest) {
            val requestId = UUID.randomUUID().toString()
            pendingRequests[requestId] = request
            val intent = Intent(context, ExportService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_REQUEST_ID, requestId)
            }
            context.startForegroundService(intent)
        }

        fun cancel(context: Context) {
            pendingRequests.clear()
            val instance = activeInstance
            if (instance != null) {
                instance.cancelActiveExport()
            } else {
                context.stopService(Intent(context, ExportService::class.java))
            }
        }
    }
}
